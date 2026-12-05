package org.thoughtcrime.securesms.qr;

import android.util.Base64;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import chat.delta.rpc.types.Socket;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A QR code that sets up a complete profile on a classic email server in one step: name, address,
 * password, servers and the private OpenPGP key to use.
 *
 * <p>Format (one line, values percent-encoded as UTF-8):
 *
 * <pre>
 * dcprofile:1?a=ADDR&amp;p=PASSWORD&amp;fn=FIRST&amp;ln=LAST&amp;ih=HOST&amp;ip=PORT&amp;is=SEC&amp;sh=HOST&amp;sp=PORT&amp;ss=SEC&amp;k=KEY
 * </pre>
 *
 * <ul>
 *   <li>{@code 1}: version of the format
 *   <li>{@code a}: email address (required)
 *   <li>{@code p}: password for the IMAP and SMTP server (required)
 *   <li>{@code fn}, {@code ln}: first and last name, together used as display name
 *   <li>{@code ih}, {@code ip}, {@code is}: IMAP server, port and security
 *   <li>{@code sh}, {@code sp}, {@code ss}: SMTP server, port and security
 *   <li>{@code k}: private OpenPGP key (which includes the public key), the binary "transferable
 *       secret key" encoded as base64url; must not be protected by a passphrase
 *   <li>{@code w}: secret key (Base58) or recovery phrase of the Solana wallet of the profile
 *       (optional); of a recovery phrase, the wallet with the derivation path m/44'/501'/0'/0' is
 *       used
 *   <li>{@code wn}: network of the wallet, {@code devnet} (default) or {@code mainnet}
 * </ul>
 *
 * Security is one of {@code ssl}, {@code starttls} or {@code plain}; if omitted, it is derived from
 * the port. Omitted servers are detected automatically, without key a new one is generated.
 *
 * <p>Such QR codes contain the password and the private key in plain. They can be created by {@code
 * scripts/make-profile-qr.py}.
 */
public final class ProfileSetupQr {
  public static final String SCHEME = "dcprofile";
  private static final String VERSION = "1";

  private static final int CRC24_INIT = 0xB704CE;
  private static final int CRC24_POLY = 0x1864CFB;

  /** Thrown with a reason meant to be shown to the user if a QR code cannot be used. */
  public static class InvalidQrException extends Exception {
    InvalidQrException(String reason) {
      super(reason);
    }
  }

  public final @NonNull String addr;
  public final @NonNull String password;
  public final @NonNull String firstName;
  public final @NonNull String lastName;
  public final @Nullable String imapServer;
  public final @Nullable Integer imapPort;
  public final @Nullable Socket imapSecurity;
  public final @Nullable String smtpServer;
  public final @Nullable Integer smtpPort;
  public final @Nullable Socket smtpSecurity;

  /** The private key, ASCII-armored as needed for importing; null if there is none. */
  public final @Nullable String armoredKey;

  /**
   * Secret key or recovery phrase of the Solana wallet of the profile as understood by {@link
   * org.thoughtcrime.securesms.payments.WalletImport}; null if there is none.
   */
  public final @Nullable String walletSecret;

  /** Whether the wallet is to be used on Mainnet (real money) instead of Devnet. */
  public final boolean walletOnMainnet;

  private ProfileSetupQr(Map<String, String> params) throws InvalidQrException {
    addr = required(params, "a").trim();
    password = required(params, "p");
    if (addr.indexOf('@') <= 0 || addr.indexOf('@') == addr.length() - 1) {
      throw new InvalidQrException("invalid e-mail address");
    }
    firstName = optional(params, "fn", "").trim();
    lastName = optional(params, "ln", "").trim();
    imapServer = emptyToNull(optional(params, "ih", "").trim());
    imapPort = port(params, "ip");
    imapSecurity = security(params, "is");
    smtpServer = emptyToNull(optional(params, "sh", "").trim());
    smtpPort = port(params, "sp");
    smtpSecurity = security(params, "ss");

    String key = optional(params, "k", "");
    armoredKey = key.isEmpty() ? null : armorPrivateKey(key);

    walletSecret = emptyToNull(optional(params, "w", "").trim());
    String network = optional(params, "wn", "mainnet").trim().toLowerCase(Locale.ROOT);
    if (!network.equals("devnet") && !network.equals("mainnet")) {
      throw new InvalidQrException("unknown wallet network");
    }
    walletOnMainnet = network.equals("mainnet");
  }

  public static boolean isProfileSetupQr(@Nullable String qr) {
    return qr != null
        && qr.length() > SCHEME.length()
        && qr.substring(0, SCHEME.length() + 1).toLowerCase(Locale.ROOT).equals(SCHEME + ":");
  }

  public static @NonNull ProfileSetupQr parse(@NonNull String qr) throws InvalidQrException {
    if (!isProfileSetupQr(qr)) {
      throw new InvalidQrException("not a profile QR code");
    }
    String rest = qr.trim().substring(SCHEME.length() + 1);
    int queryStart = rest.indexOf('?');
    String version = queryStart < 0 ? rest : rest.substring(0, queryStart);
    if (!VERSION.equals(version)) {
      throw new InvalidQrException("unsupported version \"" + version + "\"");
    }

    Map<String, String> params = new HashMap<>();
    if (queryStart >= 0) {
      for (String pair : rest.substring(queryStart + 1).split("&")) {
        if (pair.isEmpty()) {
          continue;
        }
        int eq = pair.indexOf('=');
        String name = eq < 0 ? pair : pair.substring(0, eq);
        String value = eq < 0 ? "" : pair.substring(eq + 1);
        params.put(percentDecode(name), percentDecode(value));
      }
    }
    return new ProfileSetupQr(params);
  }

  /** First and last name as one string, empty if both are missing. */
  public @NonNull String getDisplayName() {
    return (firstName + " " + lastName).trim();
  }

  private static String percentDecode(String value) throws InvalidQrException {
    try {
      // URLDecoder is made for forms where "+" means space; here, "+" is just "+"
      return URLDecoder.decode(value.replace("+", "%2B"), "UTF-8");
    } catch (UnsupportedEncodingException | IllegalArgumentException e) {
      throw new InvalidQrException("malformed encoding");
    }
  }

  private static String required(Map<String, String> params, String name)
      throws InvalidQrException {
    String value = params.get(name);
    if (value == null || value.isEmpty()) {
      throw new InvalidQrException("\"" + name + "\" is missing");
    }
    return value;
  }

  private static String optional(Map<String, String> params, String name, String fallback) {
    String value = params.get(name);
    return value == null ? fallback : value;
  }

  private static @Nullable String emptyToNull(String value) {
    return value.isEmpty() ? null : value;
  }

  private static @Nullable Integer port(Map<String, String> params, String name)
      throws InvalidQrException {
    String value = optional(params, name, "").trim();
    if (value.isEmpty()) {
      return null;
    }
    try {
      int port = Integer.parseInt(value);
      if (port >= 1 && port <= 65535) {
        return port;
      }
    } catch (NumberFormatException e) {
      // handled below
    }
    throw new InvalidQrException("invalid port \"" + value + "\"");
  }

  private static @Nullable Socket security(Map<String, String> params, String name)
      throws InvalidQrException {
    String value = optional(params, name, "").trim().toLowerCase(Locale.ROOT);
    switch (value) {
      case "":
        return null;
      case "ssl":
        return Socket.ssl;
      case "starttls":
        return Socket.starttls;
      case "plain":
        return Socket.plain;
      default:
        throw new InvalidQrException("invalid security \"" + value + "\"");
    }
  }

  /** Converts the base64url-encoded binary key to the ASCII-armored form with checksum. */
  private static String armorPrivateKey(String base64url) throws InvalidQrException {
    byte[] key;
    try {
      key = Base64.decode(base64url, Base64.URL_SAFE);
    } catch (IllegalArgumentException e) {
      throw new InvalidQrException("malformed key");
    }
    if (key.length == 0) {
      throw new InvalidQrException("malformed key");
    }

    int crc = CRC24_INIT;
    for (byte b : key) {
      crc ^= (b & 0xff) << 16;
      for (int i = 0; i < 8; i++) {
        crc <<= 1;
        if ((crc & 0x1000000) != 0) {
          crc ^= CRC24_POLY;
        }
      }
    }
    byte[] checksum = {(byte) (crc >> 16), (byte) (crc >> 8), (byte) crc};

    // Base64.DEFAULT wraps lines and ends with a line break
    return "-----BEGIN PGP PRIVATE KEY BLOCK-----\n\n"
        + Base64.encodeToString(key, Base64.DEFAULT)
        + "="
        + Base64.encodeToString(checksum, Base64.NO_WRAP)
        + "\n-----END PGP PRIVATE KEY BLOCK-----\n";
  }
}
