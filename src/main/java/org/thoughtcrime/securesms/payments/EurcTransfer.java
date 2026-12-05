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

  /**
   * SOL for network fees that a wallet gets with its first payment, in addition to the minimum
   * balance it needs to exist: enough for 20 transactions.
   */
  public static final long STARTER_FEES = 20 * FEE_PER_SIGNATURE;

  private EurcTransfer() {}

  /**
   * What a transfer costs the sender in SOL, besides the EURC. All amounts are in lamports.
   *
   * <p>A wallet receiving its first payment needs more than the EURC: a token account holding the
   * EURC, and some SOL of its own. Without SOL, the wallet does not exist for the network and
   * cannot pay the fee for sending the received money on; and the network only accepts SOL for a
   * new wallet if it is at least the minimum balance of an account. The sender therefore pays for
   * the token account and sends {@link #starterSol} along.
   */
  public static final class Costs {
    /** The network fee of the transaction. */
    public final long fee;

    /** Deposit for the new token account of the recipient; 0 if the recipient has one. */
    public final long tokenAccountRent;

    /** SOL sent to the recipient so that their wallet exists and can pay fees; 0 if not needed. */
    public final long starterSol;

    /** What has to stay in the wallet of the sender so that it continues to exist. */
    public final long reserve;

    /** The SOL the sender has. */
    public final long senderBalance;

    Costs(long fee, long tokenAccountRent, long starterSol, long reserve, long senderBalance) {
      this.fee = fee;
      this.tokenAccountRent = tokenAccountRent;
      this.starterSol = starterSol;
      this.reserve = reserve;
      this.senderBalance = senderBalance;
    }

    /** The SOL leaving the wallet of the sender. */
    public long total() {
      return fee + tokenAccountRent + starterSol;
    }

    /** The SOL the sender needs to have for the transfer. */
    public long required() {
      return total() + reserve;
    }

    public boolean isAffordable() {
      return senderBalance >= required();
    }

    /** Whether the transfer sets up the wallet of the recipient, i.e. costs more than the fee. */
    public boolean isSetup() {
      return tokenAccountRent > 0 || starterSol > 0;
    }
  }

  /**
   * Calculates the costs of a transfer.
   *
   * @param walletRent the minimum balance of a wallet
   * @param tokenRent the minimum balance of a token account
   * @param tokenAccountExists whether the recipient has a token account for EURC
   * @param recipientBalance the SOL the recipient has
   * @param senderBalance the SOL the sender has
   */
  static Costs costs(
      long walletRent,
      long tokenRent,
      boolean tokenAccountExists,
      long recipientBalance,
      long senderBalance) {
    // The first payment, or a wallet that got EURC but never SOL: make sure it can be used.
    long starterTarget = walletRent + STARTER_FEES;
    long starterSol = 0;
    if ((!tokenAccountExists || recipientBalance == 0) && recipientBalance < starterTarget) {
      starterSol = starterTarget - recipientBalance;
    }
    return new Costs(
        FEE_PER_SIGNATURE,
        tokenAccountExists ? 0 : tokenRent,
        starterSol,
        walletRent,
        senderBalance);
  }

  /** Asks the network what a transfer from the sender to the recipient costs. */
  public static Costs getCosts(SolanaRpc rpc, SolanaPublicKey sender, SolanaPublicKey recipient)
      throws IOException {
    boolean tokenAccountExists =
        rpc.accountExists(SolanaPublicKey.associatedTokenAddress(recipient, Eurc.MINT));
    return costs(
        rpc.getMinimumBalanceForRentExemption(0),
        tokenAccountExists ? 0 : rpc.getMinimumBalanceForRentExemption(TOKEN_ACCOUNT_SIZE),
        tokenAccountExists,
        rpc.getBalance(recipient),
        rpc.getBalance(sender));
  }

  /** Builds a transfer that does not send SOL along, see the other {@code build()}. */
  public static SolanaTransaction build(
      SolanaPublicKey feePayer,
      SolanaPublicKey from,
      SolanaPublicKey to,
      long units,
      byte[] recentBlockhash) {
    return build(feePayer, from, to, units, 0, recentBlockhash);
  }

  /**
   * Builds the transaction that transfers EURC from the wallet of {@code from} to the wallet of
   * {@code to}. If the recipient never had EURC, the transaction also creates their token account,
   * for which the fee payer deposits the rent.
   *
   * @param feePayer the wallet paying the network fee; may be the sender
   * @param starterSol lamports the fee payer sends to the recipient in the same transaction, see
   *     {@link Costs#starterSol}; 0 for none
   */
  public static SolanaTransaction build(
      SolanaPublicKey feePayer,
      SolanaPublicKey from,
      SolanaPublicKey to,
      long units,
      long starterSol,
      byte[] recentBlockhash) {
    if (from.equals(to)) {
      throw new IllegalArgumentException("sender and recipient are the same");
    }
    if (!to.isOnCurve()) {
      throw new IllegalArgumentException("the recipient is not a wallet address");
    }
    if (starterSol < 0) {
      throw new IllegalArgumentException("the amount of SOL must not be negative");
    }
    List<SolanaTransaction.Instruction> instructions = new ArrayList<>();
    instructions.add(
        SolanaTransaction.createAssociatedTokenAccountIdempotent(feePayer, to, Eurc.MINT));
    if (starterSol > 0) {
      instructions.add(SolanaTransaction.transferLamports(feePayer, to, starterSol));
    }
    instructions.add(
        SolanaTransaction.transferTokensChecked(from, to, Eurc.MINT, units, Eurc.DECIMALS));
    return SolanaTransaction.create(feePayer, recentBlockhash, instructions);
  }

  /** Sends a transfer that does not send SOL along, see the other {@code send()}. */
  public static String send(
      SolanaRpc rpc, SolanaKeypair feePayer, SolanaKeypair from, SolanaPublicKey to, long units)
      throws IOException {
    return send(rpc, feePayer, from, to, units, 0);
  }

  /**
   * Builds, signs and sends a transfer.
   *
   * @param feePayer the wallet paying the network fee; may be the same as {@code from}
   * @param starterSol lamports the fee payer sends to the recipient, 0 for none
   * @return the ID of the transaction
   * @throws IOException if the network cannot be reached or rejects the transaction, e.g. because
   *     of insufficient funds
   */
  public static String send(
      SolanaRpc rpc,
      SolanaKeypair feePayer,
      SolanaKeypair from,
      SolanaPublicKey to,
      long units,
      long starterSol)
      throws IOException {
    SolanaTransaction transaction =
        build(
            feePayer.getPublicKey(),
            from.getPublicKey(),
            to,
            units,
            starterSol,
            rpc.getLatestBlockhash());
    transaction.sign(feePayer);
    if (!feePayer.getPublicKey().equals(from.getPublicKey())) {
      transaction.sign(from);
    }
    return rpc.sendTransaction(transaction);
  }
}
