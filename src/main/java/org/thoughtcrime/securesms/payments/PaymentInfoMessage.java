package org.thoughtcrime.securesms.payments;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.security.SecureRandom;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;

/**
 * A message of the protocol that exchanges the payment data of two contacts: whether the OpenPGP
 * key is certified and which wallet belongs to it. See section 4 of
 * docs/payment-identity-exchange.md.
 *
 * <pre>
 * dcpay:request?v=1&amp;id=ID&amp;key=FINGERPRINT&amp;cert=1&amp;wallet=ADDRESS&amp;sig=SIGNATURE
 * dcpay:info?v=1&amp;re=ID&amp;key=FINGERPRINT&amp;cert=1&amp;wallet=ADDRESS&amp;sig=SIGNATURE
 * </pre>
 *
 * Instances are always valid: a wallet is only accepted together with a correct {@link
 * WalletBinding}.
 */
public final class PaymentInfoMessage {
  public static final String SCHEME = "dcpay";
  public static final int VERSION = 1;

  /** Finds protocol messages in the text of messages. */
  static final Pattern PATTERN =
      Pattern.compile("(?<![A-Za-z0-9])dcpay:(request|info)\\?[A-Za-z0-9=&_.%-]{1,1024}");

  private static final Pattern ID_PATTERN = Pattern.compile("[0-9A-Za-z]{8,32}");

  public enum Type {
    /** "These are my data, please send me yours." */
    REQUEST("request"),
    /** "These are my data." Never answered. */
    INFO("info");

    final String name;

    Type(String name) {
      this.name = name;
    }
  }

  public final @NonNull Type type;

  /** ID of the request; for {@link Type#INFO}, the ID of the answered request or empty. */
  public final @NonNull String id;

  /** Upper-case fingerprint of the OpenPGP key of the sender. */
  public final @NonNull String fingerprint;

  /** Whether the sender says their key is certified. Informative only, never trust it. */
  public final boolean certified;

  /** The wallet of the sender, null if they have none. */
  public final @Nullable SolanaPublicKey wallet;

  /** The {@link WalletBinding} of the wallet, null if there is no wallet. */
  public final @Nullable String signature;

  private PaymentInfoMessage(
      @NonNull Type type,
      @NonNull String id,
      @NonNull String fingerprint,
      boolean certified,
      @Nullable SolanaPublicKey wallet,
      @Nullable String signature) {
    this.type = type;
    this.id = id;
    this.fingerprint = fingerprint;
    this.certified = certified;
    this.wallet = wallet;
    this.signature = signature;
  }

  /**
   * Creates a message with the own data.
   *
   * @param id ID of the request, see {@link #newId()}; for {@link Type#INFO} the ID of the answered
   *     request or empty
   * @param fingerprint fingerprint of the own OpenPGP key
   * @param wallet the own wallet or null
   */
  public static @NonNull PaymentInfoMessage create(
      @NonNull Type type,
      @NonNull String id,
      @NonNull String fingerprint,
      boolean certified,
      @Nullable SolanaKeypair wallet) {
    if (!WalletBinding.isFingerprint(fingerprint)) {
      throw new IllegalArgumentException("not a fingerprint");
    }
    if (type == Type.REQUEST ? !isId(id) : !(id.isEmpty() || isId(id))) {
      throw new IllegalArgumentException("invalid ID");
    }
    String normalized = WalletBinding.normalizeFingerprint(fingerprint);
    return new PaymentInfoMessage(
        type,
        id,
        normalized,
        certified,
        wallet == null ? null : wallet.getPublicKey(),
        wallet == null ? null : WalletBinding.sign(wallet, normalized));
  }

  /** A new random ID for a request. */
  public static @NonNull String newId() {
    byte[] bytes = new byte[8];
    new SecureRandom().nextBytes(bytes);
    StringBuilder id = new StringBuilder();
    for (byte b : bytes) {
      id.append(String.format("%02x", b & 0xff));
    }
    return id.toString();
  }

  private static boolean isId(@Nullable String id) {
    return id != null && ID_PATTERN.matcher(id).matches();
  }

  public @NonNull String toUrl() {
    StringBuilder url = new StringBuilder(SCHEME + ":" + type.name + "?v=" + VERSION);
    if (!id.isEmpty()) {
      url.append(type == Type.REQUEST ? "&id=" : "&re=").append(id);
    }
    url.append("&key=").append(fingerprint);
    url.append("&cert=").append(certified ? "1" : "0");
    if (wallet != null) {
      url.append("&wallet=").append(wallet.toBase58());
      url.append("&sig=").append(signature);
    }
    return url.toString();
  }

  /** Returns the first valid protocol message in the text or null if there is none. */
  public static @Nullable PaymentInfoMessage findIn(@Nullable String text) {
    if (text == null) {
      return null;
    }
    Matcher matcher = PATTERN.matcher(text);
    while (matcher.find()) {
      try {
        return parse(matcher.group());
      } catch (IllegalArgumentException e) {
        // try the next one
      }
    }
    return null;
  }

  /**
   * @throws IllegalArgumentException if the URL is not a valid protocol message of a known version;
   *     in particular if a wallet is given without a correct {@link WalletBinding}
   */
  public static @NonNull PaymentInfoMessage parse(@Nullable String url) {
    String trimmed = url == null ? "" : url.trim();
    String prefix = SCHEME + ":";
    int queryStart = trimmed.indexOf('?');
    if (!trimmed.startsWith(prefix) || queryStart < 0) {
      throw new IllegalArgumentException("not a payment info");
    }
    String typeName = trimmed.substring(prefix.length(), queryStart);
    Type type;
    if (Type.REQUEST.name.equals(typeName)) {
      type = Type.REQUEST;
    } else if (Type.INFO.name.equals(typeName)) {
      type = Type.INFO;
    } else {
      throw new IllegalArgumentException("unknown type");
    }

    String version = null;
    String id = "";
    String key = null;
    String cert = "0";
    String walletText = null;
    String signature = null;
    for (String pair : trimmed.substring(queryStart + 1).split("&")) {
      int eq = pair.indexOf('=');
      if (eq <= 0) {
        continue;
      }
      String name = pair.substring(0, eq);
      String value = pair.substring(eq + 1);
      switch (name) {
        case "v":
          version = value;
          break;
        case "id":
          if (type == Type.REQUEST) {
            id = value;
          }
          break;
        case "re":
          if (type == Type.INFO) {
            id = value;
          }
          break;
        case "key":
          key = value;
          break;
        case "cert":
          cert = value;
          break;
        case "wallet":
          walletText = value;
          break;
        case "sig":
          signature = value;
          break;
        default:
          // parameters added by later versions
          break;
      }
    }

    if (!String.valueOf(VERSION).equals(version)) {
      throw new IllegalArgumentException("unknown version");
    }
    if (type == Type.REQUEST ? !isId(id) : !(id.isEmpty() || isId(id))) {
      throw new IllegalArgumentException("invalid ID");
    }
    if (!WalletBinding.isFingerprint(key)) {
      throw new IllegalArgumentException("invalid fingerprint");
    }
    String fingerprint = WalletBinding.normalizeFingerprint(key);

    SolanaPublicKey wallet = null;
    if (walletText != null) {
      wallet = SolanaPublicKey.fromBase58(walletText);
      if (!wallet.isOnCurve()) {
        throw new IllegalArgumentException("not a wallet address");
      }
      if (!WalletBinding.verify(fingerprint, wallet, signature)) {
        throw new IllegalArgumentException("the wallet is not proven");
      }
    } else {
      signature = null;
    }
    return new PaymentInfoMessage(type, id, fingerprint, "1".equals(cert), wallet, signature);
  }
}
