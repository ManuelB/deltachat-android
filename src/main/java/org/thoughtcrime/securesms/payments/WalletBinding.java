package org.thoughtcrime.securesms.payments;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.thoughtcrime.securesms.payments.solana.Base58;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;

/**
 * The statement of a wallet that it belongs to an OpenPGP key, see section 4.3 of
 * docs/payment-identity-exchange.md.
 *
 * <p>The wallet key signs the fingerprint of the OpenPGP key and its own address. Together with the
 * OpenPGP signature of the message carrying the statement, wallet and OpenPGP key are bound in both
 * directions: the owner of the OpenPGP key says "this wallet is mine", and the statement proves
 * that they really have the key of the wallet.
 */
public final class WalletBinding {
  /**
   * The first byte makes sure the signed bytes are never a valid Solana transaction, so that a
   * statement cannot be misused to move money.
   */
  private static final byte DOMAIN_PREFIX = (byte) 0xFF;

  private static final String DOMAIN = "deltachat-wallet-binding-v1";

  private WalletBinding() {}

  /** The bytes that are signed by the wallet key. */
  static @NonNull byte[] statement(@NonNull String fingerprint, @NonNull SolanaPublicKey wallet) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(DOMAIN_PREFIX);
    byte[] text =
        (DOMAIN + "\n" + normalizeFingerprint(fingerprint) + "\n" + wallet.toBase58())
            .getBytes(StandardCharsets.US_ASCII);
    out.write(text, 0, text.length);
    return out.toByteArray();
  }

  /**
   * Signs the statement that the wallet belongs to the OpenPGP key with the given fingerprint.
   *
   * @return the signature as Base58
   */
  public static @NonNull String sign(@NonNull SolanaKeypair wallet, @NonNull String fingerprint) {
    return Base58.encode(wallet.sign(statement(fingerprint, wallet.getPublicKey())));
  }

  /** Whether the signature proves that the wallet belongs to the OpenPGP key. */
  public static boolean verify(
      @NonNull String fingerprint, @NonNull SolanaPublicKey wallet, @Nullable String signature) {
    if (signature == null || !isFingerprint(fingerprint)) {
      return false;
    }
    byte[] bytes;
    try {
      bytes = Base58.decode(signature);
    } catch (IllegalArgumentException e) {
      return false;
    }
    return wallet.verify(statement(fingerprint, wallet), bytes);
  }

  /** Whether the text is the fingerprint of an OpenPGP key: 40 (v4) or 64 (v6) hex digits. */
  public static boolean isFingerprint(@Nullable String text) {
    return text != null && text.matches("([0-9A-Fa-f]{40}|[0-9A-Fa-f]{64})");
  }

  static @NonNull String normalizeFingerprint(@NonNull String fingerprint) {
    return fingerprint.replace(" ", "").toUpperCase(java.util.Locale.ROOT);
  }
}
