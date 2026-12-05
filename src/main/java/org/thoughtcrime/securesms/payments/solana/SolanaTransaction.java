package org.thoughtcrime.securesms.payments.solana;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds and signs transactions in the "legacy" format, see
 * https://solana.com/docs/core/transactions.
 */
public final class SolanaTransaction {

  /** An account used by an instruction. */
  public static final class AccountMeta {
    final SolanaPublicKey key;
    final boolean signer;
    final boolean writable;

    public AccountMeta(SolanaPublicKey key, boolean signer, boolean writable) {
      this.key = key;
      this.signer = signer;
      this.writable = writable;
    }
  }

  /** A call of a program. */
  public static final class Instruction {
    final SolanaPublicKey program;
    final List<AccountMeta> accounts;
    final byte[] data;

    public Instruction(SolanaPublicKey program, List<AccountMeta> accounts, byte[] data) {
      this.program = program;
      this.accounts = accounts;
      this.data = data;
    }
  }

  private final byte[] message;
  private final List<SolanaPublicKey> signers;
  private final byte[][] signatures;

  private SolanaTransaction(byte[] message, List<SolanaPublicKey> signers) {
    this.message = message;
    this.signers = signers;
    this.signatures = new byte[signers.size()][];
  }

  /**
   * Creates the transaction; it has to be signed by the fee payer and by all signers of the
   * instructions before it can be sent.
   *
   * @param recentBlockhash a recent blockhash, the transaction can only be sent shortly after it
   */
  public static SolanaTransaction create(
      SolanaPublicKey feePayer, byte[] recentBlockhash, List<Instruction> instructions) {
    if (recentBlockhash == null || recentBlockhash.length != 32) {
      throw new IllegalArgumentException("a blockhash has 32 bytes");
    }

    // Collect the accounts with the strongest rights requested for them, fee payer first.
    Map<SolanaPublicKey, boolean[]> rights = new LinkedHashMap<>(); // {signer, writable}
    rights.put(feePayer, new boolean[] {true, true});
    for (Instruction instruction : instructions) {
      for (AccountMeta meta : instruction.accounts) {
        boolean[] r = rights.get(meta.key);
        if (r == null) {
          rights.put(meta.key, new boolean[] {meta.signer, meta.writable});
        } else {
          r[0] |= meta.signer;
          r[1] |= meta.writable;
        }
      }
    }
    for (Instruction instruction : instructions) {
      if (!rights.containsKey(instruction.program)) {
        rights.put(instruction.program, new boolean[] {false, false});
      }
    }

    // Order: writable signers, readonly signers, writable non-signers, readonly non-signers.
    List<SolanaPublicKey> keys = new ArrayList<>();
    int[] counts = new int[4];
    for (int group = 0; group < 4; group++) {
      boolean signer = group < 2;
      boolean writable = group % 2 == 0;
      for (Map.Entry<SolanaPublicKey, boolean[]> entry : rights.entrySet()) {
        if (entry.getValue()[0] == signer && entry.getValue()[1] == writable) {
          keys.add(entry.getKey());
          counts[group]++;
        }
      }
    }
    if (keys.size() > 255) {
      throw new IllegalArgumentException("too many accounts");
    }
    int numSigners = counts[0] + counts[1];

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(numSigners);
    out.write(counts[1]); // readonly signers
    out.write(counts[3]); // readonly non-signers
    writeCompactLength(out, keys.size());
    for (SolanaPublicKey key : keys) {
      out.write(key.toBytes(), 0, SolanaPublicKey.LENGTH);
    }
    out.write(recentBlockhash, 0, recentBlockhash.length);
    writeCompactLength(out, instructions.size());
    for (Instruction instruction : instructions) {
      out.write(keys.indexOf(instruction.program));
      writeCompactLength(out, instruction.accounts.size());
      for (AccountMeta meta : instruction.accounts) {
        out.write(keys.indexOf(meta.key));
      }
      writeCompactLength(out, instruction.data.length);
      out.write(instruction.data, 0, instruction.data.length);
    }
    return new SolanaTransaction(out.toByteArray(), new ArrayList<>(keys.subList(0, numSigners)));
  }

  /** "Compact-u16": 7 bits per byte, least significant first, high bit set if more follow. */
  static void writeCompactLength(ByteArrayOutputStream out, int length) {
    if (length < 0 || length > 0xffff) {
      throw new IllegalArgumentException("length out of range");
    }
    int rest = length;
    while (true) {
      int bits = rest & 0x7f;
      rest >>= 7;
      if (rest == 0) {
        out.write(bits);
        return;
      }
      out.write(bits | 0x80);
    }
  }

  /** The accounts that have to sign, the fee payer first. */
  public List<SolanaPublicKey> getSigners() {
    return new ArrayList<>(signers);
  }

  /** The bytes that are signed. */
  public byte[] getMessage() {
    return message.clone();
  }

  /**
   * @throws IllegalArgumentException if the transaction does not need a signature of this key
   */
  public void sign(SolanaKeypair keypair) {
    int index = signers.indexOf(keypair.getPublicKey());
    if (index < 0) {
      throw new IllegalArgumentException("not a signer of this transaction");
    }
    signatures[index] = keypair.sign(message);
  }

  public boolean isFullySigned() {
    for (byte[] signature : signatures) {
      if (signature == null) {
        return false;
      }
    }
    return true;
  }

  /** The ID of the transaction: the signature of the fee payer, Base58 encoded. */
  public String getId() {
    if (signatures[0] == null) {
      throw new IllegalStateException("not signed by the fee payer");
    }
    return Base58.encode(signatures[0]);
  }

  /**
   * The transaction as it is sent to the network.
   *
   * @param allowMissingSignatures use zeros for missing signatures, for simulating only
   */
  public byte[] serialize(boolean allowMissingSignatures) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    writeCompactLength(out, signatures.length);
    for (byte[] signature : signatures) {
      if (signature == null) {
        if (!allowMissingSignatures) {
          throw new IllegalStateException("signatures are missing");
        }
        signature = new byte[SolanaKeypair.SIGNATURE_LENGTH];
      }
      out.write(signature, 0, signature.length);
    }
    out.write(message, 0, message.length);
    return out.toByteArray();
  }

  // Instructions

  /**
   * Transfers SOL between two wallets.
   *
   * @param lamports the amount; a wallet that did not exist before must get at least the minimum
   *     balance for rent exemption, otherwise the network rejects the transaction
   */
  public static Instruction transferLamports(
      SolanaPublicKey from, SolanaPublicKey to, long lamports) {
    if (lamports <= 0) {
      throw new IllegalArgumentException("the amount must be positive");
    }
    byte[] data = new byte[12];
    data[0] = 2; // SystemInstruction::Transfer, a 32 bit little-endian index
    for (int i = 0; i < 8; i++) {
      data[4 + i] = (byte) (lamports >>> (8 * i));
    }
    return new Instruction(
        SolanaPublicKey.SYSTEM_PROGRAM,
        Arrays.asList(new AccountMeta(from, true, true), new AccountMeta(to, false, true)),
        data);
  }

  /**
   * Creates the token account of the owner for the mint unless it exists. The payer pays the rent
   * for the new account.
   */
  public static Instruction createAssociatedTokenAccountIdempotent(
      SolanaPublicKey payer, SolanaPublicKey owner, SolanaPublicKey mint) {
    return new Instruction(
        SolanaPublicKey.ASSOCIATED_TOKEN_PROGRAM,
        Arrays.asList(
            new AccountMeta(payer, true, true),
            new AccountMeta(SolanaPublicKey.associatedTokenAddress(owner, mint), false, true),
            new AccountMeta(owner, false, false),
            new AccountMeta(mint, false, false),
            new AccountMeta(SolanaPublicKey.SYSTEM_PROGRAM, false, false),
            new AccountMeta(SolanaPublicKey.TOKEN_PROGRAM, false, false)),
        new byte[] {1}); // CreateIdempotent
  }

  /**
   * Transfers tokens between the token accounts of two owners. The network checks mint and decimals
   * so that a wrong amount cannot be sent by mistake.
   *
   * @param amount in the smallest unit of the token
   */
  public static Instruction transferTokensChecked(
      SolanaPublicKey fromOwner,
      SolanaPublicKey toOwner,
      SolanaPublicKey mint,
      long amount,
      int decimals) {
    if (amount <= 0) {
      throw new IllegalArgumentException("the amount must be positive");
    }
    byte[] data = new byte[10];
    data[0] = 12; // TransferChecked
    for (int i = 0; i < 8; i++) {
      data[1 + i] = (byte) (amount >>> (8 * i));
    }
    data[9] = (byte) decimals;
    return new Instruction(
        SolanaPublicKey.TOKEN_PROGRAM,
        Arrays.asList(
            new AccountMeta(SolanaPublicKey.associatedTokenAddress(fromOwner, mint), false, true),
            new AccountMeta(mint, false, false),
            new AccountMeta(SolanaPublicKey.associatedTokenAddress(toOwner, mint), false, true),
            new AccountMeta(fromOwner, true, false)),
        data);
  }
}
