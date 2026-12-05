package org.thoughtcrime.securesms.payments;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;

/**
 * EURC, the euro stablecoin of Circle, as a token on Solana. It is the only currency supported for
 * payments.
 */
public final class Eurc {
  /**
   * The mint of EURC, the same on Solana Mainnet and Devnet, see
   * https://developers.circle.com/stablecoins/eurc-contract-addresses.
   */
  public static final SolanaPublicKey MINT =
      SolanaPublicKey.fromBase58("HzwqbKZw8HxMN6bF2yFZNrht3c2iXXzpKcFu7uBEDKtr");

  /** 1 EURC = 1,000,000 units. */
  public static final int DECIMALS = 6;

  public static final String SYMBOL = "EURC";

  /** Upper bound for amounts entered by the user, as a protection against typos. */
  public static final long MAX_UNITS = 1_000_000L * 1_000_000L;

  private Eurc() {}

  /**
   * Parses an amount as entered by a person or written in a payment link, e.g. "12,50" or "12.5".
   *
   * @return the amount in units
   * @throws IllegalArgumentException if the text is not a positive amount with at most 6 decimals
   */
  public static long parse(String text) {
    String normalized = text == null ? "" : text.trim().replace(',', '.');
    if (!normalized.matches("[0-9]{1,12}(\\.[0-9]{0,6})?|\\.[0-9]{1,6}")) {
      throw new IllegalArgumentException("not an amount");
    }
    BigDecimal units = new BigDecimal(normalized).movePointRight(DECIMALS);
    long result = units.setScale(0, RoundingMode.UNNECESSARY).longValueExact();
    if (result <= 0 || result > MAX_UNITS) {
      throw new IllegalArgumentException("amount out of range");
    }
    return result;
  }

  /** The amount with a dot as decimal separator and without trailing zeros, e.g. "12.5". */
  public static String toPlainString(long units) {
    BigDecimal amount = BigDecimal.valueOf(units, DECIMALS).stripTrailingZeros();
    return amount.scale() < 0 ? amount.setScale(0).toPlainString() : amount.toPlainString();
  }

  /** The amount for showing it to the user, e.g. "12,50 EURC". */
  public static String format(long units, Locale locale) {
    DecimalFormat format =
        new DecimalFormat("#,##0.00####", DecimalFormatSymbols.getInstance(locale));
    return format.format(BigDecimal.valueOf(units, DECIMALS)) + " " + SYMBOL;
  }
}
