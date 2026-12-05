package org.thoughtcrime.securesms.payments.solana;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import net.i2p.crypto.eddsa.EdDSAEngine;
import net.i2p.crypto.eddsa.EdDSAPublicKey;
import net.i2p.crypto.eddsa.math.GroupElement;
import net.i2p.crypto.eddsa.spec.EdDSANamedCurveTable;
import net.i2p.crypto.eddsa.spec.EdDSAParameterSpec;
import net.i2p.crypto.eddsa.spec.EdDSAPublicKeySpec;

/** A Solana address: an Ed25519 public key or an address derived by a program. */
public final class SolanaPublicKey {
  public static final int LENGTH = 32;

  public static final SolanaPublicKey SYSTEM_PROGRAM =
      fromBase58("11111111111111111111111111111111");
  public static final SolanaPublicKey TOKEN_PROGRAM =
      fromBase58("TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA");
  public static final SolanaPublicKey ASSOCIATED_TOKEN_PROGRAM =
      fromBase58("ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL");

  private final byte[] bytes;

  public SolanaPublicKey(byte[] bytes) {
    if (bytes == null || bytes.length != LENGTH) {
      throw new IllegalArgumentException("a Solana address has 32 bytes");
    }
    this.bytes = bytes.clone();
  }

  /**
   * @throws IllegalArgumentException if the text is not a Solana address
   */
  public static SolanaPublicKey fromBase58(String text) {
    if (text == null || text.length() < 32 || text.length() > 44) {
      throw new IllegalArgumentException("not a Solana address");
    }
    return new SolanaPublicKey(Base58.decode(text));
  }

  public byte[] toBytes() {
    return bytes.clone();
  }

  public String toBase58() {
    return Base58.encode(bytes);
  }

  /**
   * Whether the signature is an Ed25519 signature of the message made with the key of this address.
   */
  public boolean verify(byte[] message, byte[] signature) {
    if (message == null || signature == null || signature.length != 64 || !isOnCurve()) {
      return false;
    }
    try {
      EdDSAParameterSpec spec = EdDSANamedCurveTable.getByName("Ed25519");
      EdDSAEngine engine = new EdDSAEngine(MessageDigest.getInstance(spec.getHashAlgorithm()));
      engine.initVerify(new EdDSAPublicKey(new EdDSAPublicKeySpec(bytes, spec)));
      return engine.verifyOneShot(message, signature);
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      return false;
    }
  }

  /** Whether the bytes are a point on the Ed25519 curve, i.e. may be a public key. */
  public boolean isOnCurve() {
    try {
      new GroupElement(EdDSANamedCurveTable.getByName("Ed25519").getCurve(), bytes);
      return true;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  /**
   * Derives the address of the token account that holds the tokens of the given mint for the given
   * owner ("associated token account").
   */
  public static SolanaPublicKey associatedTokenAddress(
      SolanaPublicKey owner, SolanaPublicKey mint) {
    return findProgramAddress(
        new byte[][] {owner.bytes, TOKEN_PROGRAM.bytes, mint.bytes}, ASSOCIATED_TOKEN_PROGRAM);
  }

  /** Finds the program derived address for the seeds, trying the bumps from 255 downwards. */
  static SolanaPublicKey findProgramAddress(byte[][] seeds, SolanaPublicKey program) {
    for (int bump = 255; bump >= 0; bump--) {
      ByteArrayOutputStream data = new ByteArrayOutputStream();
      for (byte[] seed : seeds) {
        data.write(seed, 0, seed.length);
      }
      data.write(bump);
      data.write(program.bytes, 0, LENGTH);
      byte[] marker = "ProgramDerivedAddress".getBytes(StandardCharsets.US_ASCII);
      data.write(marker, 0, marker.length);
      SolanaPublicKey candidate = new SolanaPublicKey(sha256(data.toByteArray()));
      // program derived addresses must not be usable as public keys
      if (!candidate.isOnCurve()) {
        return candidate;
      }
    }
    throw new IllegalStateException("no program derived address found");
  }

  static byte[] sha256(byte[] data) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(data);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof SolanaPublicKey
        && Arrays.equals(bytes, ((SolanaPublicKey) other).bytes);
  }

  @Override
  public int hashCode() {
    return Arrays.hashCode(bytes);
  }

  @Override
  public String toString() {
    return toBase58();
  }
}
