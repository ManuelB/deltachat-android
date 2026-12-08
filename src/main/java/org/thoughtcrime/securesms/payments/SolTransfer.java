package org.thoughtcrime.securesms.payments;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collections;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;
import org.thoughtcrime.securesms.payments.solana.SolanaRpc;
import org.thoughtcrime.securesms.payments.solana.SolanaTransaction;

/** Transfers SOL, the currency of the Solana network, between wallets. */
public final class SolTransfer {
  /** 1 SOL = 1,000,000,000 lamports. */
  public static final int DECIMALS = 9;

  /** Upper bound for amounts entered by the user, as a protection against typos. */
  public static final long MAX_LAMPORTS = 1_000_000L * 1_000_000_000L;

  private SolTransfer() {}

  /**
   * Parses an amount of SOL as entered by a person, e.g. "0,05" or "1.5".
   *
   * @return the amount in lamports
   * @throws IllegalArgumentException if the text is not a positive amount with at most 9 decimals
   */
  public static long parse(String text) {
    String normalized = text == null ? "" : text.trim().replace(',', '.');
    if (!normalized.matches("[0-9]{1,7}(\\.[0-9]{0,9})?|\\.[0-9]{1,9}")) {
      throw new IllegalArgumentException("not an amount");
    }
    BigDecimal lamports = new BigDecimal(normalized).movePointRight(DECIMALS);
    long result = lamports.setScale(0, RoundingMode.UNNECESSARY).longValueExact();
    if (result <= 0 || result > MAX_LAMPORTS) {
      throw new IllegalArgumentException("amount out of range");
    }
    return result;
  }

  /** Why a transfer is not possible. */
  public enum Problem {
    /** The recipient is the sender. */
    SAME_WALLET,
    /** The address is not the address of a wallet, e.g. the one of a token account. */
    NOT_A_WALLET,
    /** The sender does not have the amount and the fee. */
    INSUFFICIENT,
    /** Too little would stay in the wallet of the sender for it to continue to exist. */
    BELOW_RESERVE,
    /** The wallet of the recipient is new and would get less than a wallet needs to exist. */
    BELOW_MINIMUM
  }

  /** What is known about a transfer before it is sent. All amounts are in lamports. */
  public static final class Check {
    /** Null if the transfer is possible. */
    public final Problem problem;

    /** The network fee of the transaction. */
    public final long fee;

    /** The minimum balance of a wallet. */
    public final long walletRent;

    public final long senderBalance;

    Check(Problem problem, long fee, long walletRent, long senderBalance) {
      this.problem = problem;
      this.fee = fee;
      this.walletRent = walletRent;
      this.senderBalance = senderBalance;
    }

    /** The most the sender can send so that their wallet continues to exist. */
    public long maxAmount() {
      return Math.max(0, senderBalance - fee - walletRent);
    }
  }

  /**
   * Checks whether the transfer is possible.
   *
   * @param walletRent the minimum balance of a wallet
   * @param senderBalance the SOL the sender has
   * @param recipientBalance the SOL the recipient has, 0 for a wallet that does not exist yet
   */
  static Check check(
      SolanaPublicKey sender,
      SolanaPublicKey recipient,
      long lamports,
      long walletRent,
      long senderBalance,
      long recipientBalance) {
    long fee = EurcTransfer.FEE_PER_SIGNATURE;
    Problem problem = null;
    if (sender.equals(recipient)) {
      problem = Problem.SAME_WALLET;
    } else if (!recipient.isOnCurve()) {
      problem = Problem.NOT_A_WALLET;
    } else if (lamports > senderBalance - fee) {
      problem = Problem.INSUFFICIENT;
    } else if (senderBalance - fee - lamports < walletRent) {
      problem = Problem.BELOW_RESERVE;
    } else if (recipientBalance + lamports < walletRent) {
      problem = Problem.BELOW_MINIMUM;
    }
    return new Check(problem, fee, walletRent, senderBalance);
  }

  /** Asks the network whether the transfer is possible. */
  public static Check check(
      SolanaRpc rpc, SolanaPublicKey sender, SolanaPublicKey recipient, long lamports)
      throws IOException {
    return check(
        sender,
        recipient,
        lamports,
        rpc.getMinimumBalanceForRentExemption(0),
        rpc.getBalance(sender),
        sender.equals(recipient) ? 0 : rpc.getBalance(recipient));
  }

  /** Builds the transaction that transfers SOL; the sender pays the network fee. */
  public static SolanaTransaction build(
      SolanaPublicKey from, SolanaPublicKey to, long lamports, byte[] recentBlockhash) {
    if (from.equals(to)) {
      throw new IllegalArgumentException("sender and recipient are the same");
    }
    if (!to.isOnCurve()) {
      throw new IllegalArgumentException("the recipient is not a wallet address");
    }
    return SolanaTransaction.create(
        from,
        recentBlockhash,
        Collections.singletonList(SolanaTransaction.transferLamports(from, to, lamports)));
  }

  /**
   * Builds, signs and sends a transfer.
   *
   * @return the ID of the transaction
   * @throws IOException if the network cannot be reached or rejects the transaction
   */
  public static String send(SolanaRpc rpc, SolanaKeypair from, SolanaPublicKey to, long lamports)
      throws IOException {
    SolanaTransaction transaction =
        build(from.getPublicKey(), to, lamports, rpc.getLatestBlockhash());
    transaction.sign(from);
    return rpc.sendTransaction(transaction);
  }
}
