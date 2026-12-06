package org.thoughtcrime.securesms.keys;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Locale;

/**
 * The data printed on a passport that is needed to read its chip: document number, date of birth
 * and date of expiry. The chip derives the access key from them, so that only who has seen the data
 * page can read it (Basic Access Control and PACE of ICAO Doc 9303).
 */
public final class PassportAccessKey {
  /** Document number as in the machine readable zone: upper-case letters and digits. */
  public final @NonNull String documentNumber;

  /** Date of birth as in the machine readable zone: YYMMDD. */
  public final @NonNull String dateOfBirth;

  /** Date of expiry as in the machine readable zone: YYMMDD. */
  public final @NonNull String dateOfExpiry;

  private PassportAccessKey(
      @NonNull String documentNumber, @NonNull String dateOfBirth, @NonNull String dateOfExpiry) {
    this.documentNumber = documentNumber;
    this.dateOfBirth = dateOfBirth;
    this.dateOfExpiry = dateOfExpiry;
  }

  /**
   * Creates the key from what the user entered.
   *
   * @param documentNumber the number as printed; spaces are ignored, lower-case letters accepted
   * @param dateOfBirth YYMMDD
   * @param dateOfExpiry YYMMDD
   * @return null if the data cannot be those of a passport
   */
  public static @Nullable PassportAccessKey create(
      @Nullable String documentNumber,
      @Nullable String dateOfBirth,
      @Nullable String dateOfExpiry) {
    String number = normalizeDocumentNumber(documentNumber);
    if (number == null || !isDate(dateOfBirth) || !isDate(dateOfExpiry)) {
      return null;
    }
    return new PassportAccessKey(number, dateOfBirth, dateOfExpiry);
  }

  /**
   * Returns the document number as it is written in the machine readable zone, null if it is not
   * valid. Passport numbers have up to 9 characters; the letter O does not occur in German ones,
   * but in those of other states, so nothing is corrected.
   */
  public static @Nullable String normalizeDocumentNumber(@Nullable String input) {
    if (input == null) {
      return null;
    }
    String number = input.replaceAll("[\\s<-]", "").toUpperCase(Locale.ROOT);
    if (number.isEmpty() || number.length() > 9 || !number.matches("[A-Z0-9]+")) {
      return null;
    }
    return number;
  }

  /** Formats a date as it is written in the machine readable zone. */
  public static @NonNull String formatDate(int year, int month, int day) {
    return String.format(Locale.ROOT, "%02d%02d%02d", year % 100, month, day);
  }

  private static boolean isDate(@Nullable String date) {
    if (date == null || !date.matches("[0-9]{6}")) {
      return false;
    }
    int month = Integer.parseInt(date.substring(2, 4));
    int day = Integer.parseInt(date.substring(4, 6));
    return month >= 1 && month <= 12 && day >= 1 && day <= 31;
  }
}
