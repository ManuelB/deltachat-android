package org.thoughtcrime.securesms.payments;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;

/**
 * A request for a payment in EURC, written as a "Solana Pay" transfer request that other wallets
 * understand as well:
 *
 * <pre>
 * solana:RECIPIENT?amount=AMOUNT&amp;spl-token=MINT&amp;message=TEXT
 * </pre>
 *
 * See https://docs.solanapay.com/spec. Without amount, the link only tells the wallet address.
 */
public final class PaymentRequestLink {
  public static final String SCHEME = "solana";

  /** Finds payment links in the text of messages. */
  public static final Pattern PATTERN =
      Pattern.compile("(?<![A-Za-z0-9])solana:[1-9A-HJ-NP-Za-km-z]{32,44}(\\?[^\\s]*)?");

  public final SolanaPublicKey recipient;

  /** Requested amount in units of EURC, 0 if no amount is requested. */
  public final long amount;

  /** What the payment is for, empty if not given. */
  public final String message;

  public PaymentRequestLink(SolanaPublicKey recipient, long amount, String message) {
    this.recipient = recipient;
    this.amount = amount;
    this.message = message == null ? "" : message;
  }

  public String toUrl() {
    StringBuilder url = new StringBuilder(SCHEME + ":" + recipient.toBase58());
    url.append("?spl-token=").append(Eurc.MINT.toBase58());
    if (amount > 0) {
      url.append("&amount=").append(Eurc.toPlainString(amount));
    }
    if (!message.isEmpty()) {
      url.append("&message=").append(encode(message));
    }
    return url.toString();
  }

  /** Returns the first payment link in the text or null if there is no valid one. */
  public static PaymentRequestLink findIn(String text) {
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
   * @throws IllegalArgumentException if the URL is not a request for EURC; requests for other
   *     tokens or for SOL are refused so that amounts cannot be mistaken
   */
  public static PaymentRequestLink parse(String url) {
    String trimmed = url == null ? "" : url.trim();
    if (!trimmed.regionMatches(true, 0, SCHEME + ":", 0, SCHEME.length() + 1)) {
      throw new IllegalArgumentException("not a payment link");
    }
    String rest = trimmed.substring(SCHEME.length() + 1);
    int queryStart = rest.indexOf('?');
    SolanaPublicKey recipient =
        SolanaPublicKey.fromBase58(queryStart < 0 ? rest : rest.substring(0, queryStart));
    if (!recipient.isOnCurve()) {
      // a wallet is a public key; tokens sent to other addresses could be lost
      throw new IllegalArgumentException("not a wallet address");
    }

    String token = null;
    long amount = 0;
    String message = "";
    if (queryStart >= 0) {
      for (String pair : rest.substring(queryStart + 1).split("&")) {
        int eq = pair.indexOf('=');
        if (eq <= 0) {
          continue;
        }
        String name = pair.substring(0, eq);
        String value = decode(pair.substring(eq + 1));
        switch (name) {
          case "spl-token":
            token = value;
            break;
          case "amount":
            amount = Eurc.parse(value);
            break;
          case "message":
            message = value;
            break;
          default:
            // "label", "memo", "reference" are not used
            break;
        }
      }
    }
    if (!Eurc.MINT.toBase58().equals(token)) {
      throw new IllegalArgumentException("only EURC is supported");
    }
    return new PaymentRequestLink(recipient, amount, message);
  }

  private static String encode(String value) {
    try {
      return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
    } catch (UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String decode(String value) {
    try {
      return URLDecoder.decode(value.replace("+", "%2B"), "UTF-8");
    } catch (UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }
}
