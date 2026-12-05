package org.thoughtcrime.securesms.payments;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;

/**
 * What is known about a contact money shall be exchanged with: who they are (OpenPGP key, certified
 * by Governikus or not) and whether the wallet the money goes to is theirs.
 *
 * <p>This implements the table of all combinations in section 3.1 of
 * docs/payment-identity-exchange.md; {@link #row()} is the number of the row there.
 */
public final class PartnerStatus {
  /** What is known about the OpenPGP key of the contact. */
  public enum KeyState {
    /** No key: the chat is not end-to-end encrypted, messages are not signed. */
    NONE,
    /** There is a key, but nobody confirmed whom it belongs to. */
    PRESENT,
    /** The key is certified by Governikus: the name was confirmed with the ID card. */
    CERTIFIED
  }

  /** What is known about the wallet the money goes to. */
  public enum WalletState {
    /** No wallet is known. */
    NONE,
    /** The wallet uses the key of the OpenPGP key: it is the same key, the owner is sure. */
    OPENPGP_KEY,
    /** A wallet with a key of its own that the contact proved to own, see {@link WalletBinding}. */
    CONFIRMED,
    /** A wallet that was only mentioned, e.g. in a payment link: the owner is not sure. */
    UNCONFIRMED
  }

  /** What follows for a payment. */
  public enum Level {
    /** Everything is fine. */
    OK,
    /** Payment is possible, there is something the user should know. */
    HINT,
    /** Payment is possible after the user confirmed a warning. */
    WARNING,
    /** No payment. */
    BLOCKED
  }

  public final @NonNull KeyState keyState;
  public final @NonNull WalletState walletState;

  /** The wallet the money goes to, null if none is known. */
  public final @Nullable SolanaPublicKey target;

  /**
   * Whether the contact told the wallet. If not, the wallet of their OpenPGP key is used as a
   * fallback and the contact has to claim the money with their key.
   */
  public final boolean announced;

  private PartnerStatus(
      @NonNull KeyState keyState,
      @NonNull WalletState walletState,
      @Nullable SolanaPublicKey target,
      boolean announced) {
    this.keyState = keyState;
    this.walletState = walletState;
    this.target = target;
    this.announced = announced;
  }

  /**
   * @param keyContact whether the contact is identified by an OpenPGP key
   * @param certified whether that key is certified by Governikus
   * @param keyWallet the wallet using the key of the OpenPGP key, null if the contact has no key or
   *     it is not an Ed25519 key
   * @param storedWallet the wallet stored for the contact, null if there is none
   * @param storedConfirmed whether the contact proved to own the stored wallet
   * @param requestedTarget the wallet from a payment link to judge, null to judge the wallet a
   *     payment to the contact would go to
   */
  public static @NonNull PartnerStatus evaluate(
      boolean keyContact,
      boolean certified,
      @Nullable SolanaPublicKey keyWallet,
      @Nullable SolanaPublicKey storedWallet,
      boolean storedConfirmed,
      @Nullable SolanaPublicKey requestedTarget) {
    KeyState keyState =
        !keyContact ? KeyState.NONE : certified ? KeyState.CERTIFIED : KeyState.PRESENT;
    if (!keyContact) {
      // nothing can be proven without a key
      keyWallet = null;
      storedConfirmed = false;
    }

    SolanaPublicKey target;
    boolean announced;
    if (requestedTarget != null) {
      target = requestedTarget;
      announced = true;
    } else if (storedWallet != null) {
      target = storedWallet;
      announced = true;
    } else {
      target = keyWallet;
      announced = false;
    }

    WalletState walletState;
    if (target == null) {
      walletState = WalletState.NONE;
    } else if (target.equals(keyWallet)) {
      walletState = WalletState.OPENPGP_KEY;
    } else if (storedConfirmed && target.equals(storedWallet)) {
      walletState = WalletState.CONFIRMED;
    } else {
      walletState = WalletState.UNCONFIRMED;
    }
    return new PartnerStatus(keyState, walletState, target, announced);
  }

  /** Whether it is sure that the wallet belongs to the OpenPGP key of the contact. */
  public boolean isOwnerSure() {
    return walletState == WalletState.OPENPGP_KEY || walletState == WalletState.CONFIRMED;
  }

  /** The number of the row in the table of all combinations, 1 to 10. */
  public int row() {
    switch (keyState) {
      case NONE:
        return walletState == WalletState.NONE ? 1 : 2;
      case PRESENT:
        switch (walletState) {
          case NONE:
            return 3;
          case OPENPGP_KEY:
            return 4;
          case CONFIRMED:
            return 5;
          default:
            return 6;
        }
      default:
        switch (walletState) {
          case NONE:
            return 7;
          case OPENPGP_KEY:
            return 8;
          case CONFIRMED:
            return 9;
          default:
            return 10;
        }
    }
  }

  public @NonNull Level level() {
    switch (row()) {
      case 4:
      case 5:
      case 6:
      case 10:
        return Level.WARNING;
      case 8:
        return announced ? Level.OK : Level.HINT;
      case 9:
        return Level.OK;
      default:
        return Level.BLOCKED;
    }
  }

  /** The best case: the person is identified and told a wallet that is surely theirs. */
  public boolean isOptimal() {
    return keyState == KeyState.CERTIFIED && isOwnerSure() && announced;
  }

  /**
   * Whether the payment data of the contact should be requested: something is missing and the
   * contact has a key, so that the answer can be verified.
   */
  public boolean needsExchange() {
    return keyState != KeyState.NONE && !isOptimal();
  }

  @Override
  public @NonNull String toString() {
    return keyState + "/" + walletState + (announced ? "" : "/fallback");
  }
}
