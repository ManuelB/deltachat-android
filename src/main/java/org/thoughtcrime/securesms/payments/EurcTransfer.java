package org.thoughtcrime.securesms.payments;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;
import org.thoughtcrime.securesms.payments.solana.SolanaRpc;
import org.thoughtcrime.securesms.payments.solana.SolanaTransaction;

/** Transfers EURC between wallets. */
public final class EurcTransfer {
  /** Size of a token account, for calculating the rent the creator has to deposit. */
  public static final int TOKEN_ACCOUNT_SIZE = 165;

  /** Network fee per signature in lamports. */
  public static final long FEE_PER_SIGNATURE = 5000;

  private EurcTransfer() {}

  /**
   * Builds the transaction that transfers EURC from the wallet of {@code from} to the wallet of
   * {@code to}. If the recipient never had EURC, the transaction also creates their token account,
   * for which the fee payer deposits the rent.
   *
   * @param feePayer the wallet paying the network fee; may be the sender
   */
  public static SolanaTransaction build(
      SolanaPublicKey feePayer,
      SolanaPublicKey from,
      SolanaPublicKey to,
      long units,
      byte[] recentBlockhash) {
    if (from.equals(to)) {
      throw new IllegalArgumentException("sender and recipient are the same");
    }
    if (!to.isOnCurve()) {
      throw new IllegalArgumentException("the recipient is not a wallet address");
    }
    List<SolanaTransaction.Instruction> instructions = new ArrayList<>();
    instructions.add(
        SolanaTransaction.createAssociatedTokenAccountIdempotent(feePayer, to, Eurc.MINT));
    instructions.add(
        SolanaTransaction.transferTokensChecked(from, to, Eurc.MINT, units, Eurc.DECIMALS));
    return SolanaTransaction.create(feePayer, recentBlockhash, instructions);
  }

  /**
   * Builds, signs and sends a transfer.
   *
   * @param feePayer the wallet paying the network fee; may be the same as {@code from}
   * @return the ID of the transaction
   * @throws IOException if the network cannot be reached or rejects the transaction, e.g. because
   *     of insufficient funds
   */
  public static String send(
      SolanaRpc rpc, SolanaKeypair feePayer, SolanaKeypair from, SolanaPublicKey to, long units)
      throws IOException {
    SolanaTransaction transaction =
        build(feePayer.getPublicKey(), from.getPublicKey(), to, units, rpc.getLatestBlockhash());
    transaction.sign(feePayer);
    if (!feePayer.getPublicKey().equals(from.getPublicKey())) {
      transaction.sign(from);
    }
    return rpc.sendTransaction(transaction);
  }
}
