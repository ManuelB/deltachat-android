package org.thoughtcrime.securesms.keys;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds the data needed to read the chip of a passport in text that was recognised on a photo of
 * its data page: the second line of the machine readable zone (ICAO Doc 9303 part 4) starts with
 *
 * <pre>
 * L898902C3 6 UTO 740812 2 F 120415 9 ...
 * number    c nat birth  c s expiry c
 * </pre>
 *
 * where each {@code c} is a check digit of the field in front of it. Text recognition confuses
 * similar characters; a result is only returned if all three check digits fit, so that a wrong
 * reading is practically never accepted.
 */
public final class PassportMrz {
  /** Characters that text recognition returns for digits. */
  private static final String DIGIT = "[0-9OQDILZSBG]";

  private static final Pattern LINE2_START =
      Pattern.compile(
          "([A-Z0-9<]{9})("
              + DIGIT
              + ")([A-Z0-9<]{3})("
              + DIGIT
              + "{6})("
              + DIGIT
              + ")([A-Z0-9<])("
              + DIGIT
              + "{6})("
              + DIGIT
              + ")");

  private PassportMrz() {}

  /**
   * Returns the access key from the recognised text, null if the text does not contain the second
   * line of the machine readable zone of a passport or it was not recognised without errors.
   */
  public static @Nullable PassportAccessKey findAccessKey(@Nullable String text) {
    if (text == null) {
      return null;
    }
    for (String line : text.split("[\\r\\n]+")) {
      // the fillers are sometimes recognised as guillemets, and gaps as spaces
      String cleaned =
          line.toUpperCase(Locale.ROOT)
              .replace("«", "<<")
              .replace("‹", "<")
              .replaceAll("[^A-Z0-9<]", "");
      Matcher matcher = LINE2_START.matcher(cleaned);
      int from = 0;
      // the line may start with wrongly recognised characters: try every position
      while (matcher.find(from)) {
        PassportAccessKey key = fromMatch(matcher);
        if (key != null) {
          return key;
        }
        from = matcher.start() + 1;
      }
    }
    return null;
  }

  private static @Nullable PassportAccessKey fromMatch(@NonNull Matcher matcher) {
    String dateOfBirth = digits(matcher.group(4));
    String dateOfExpiry = digits(matcher.group(7));
    if (!checks(dateOfBirth, matcher.group(5)) || !checks(dateOfExpiry, matcher.group(8))) {
      return null;
    }
    String number = matcher.group(1);
    if (!checks(number, matcher.group(2))) {
      // numbers consist of letters and digits; the most frequent confusion is the letter O,
      // which e.g. German passports do not use at all
      number = number.replace('O', '0');
      if (!checks(number, matcher.group(2))) {
        return null;
      }
    }
    return PassportAccessKey.create(number, dateOfBirth, dateOfExpiry);
  }

  /** Replaces letters that were recognised instead of digits. */
  private static @NonNull String digits(@NonNull String text) {
    return text.replace('O', '0')
        .replace('Q', '0')
        .replace('D', '0')
        .replace('I', '1')
        .replace('L', '1')
        .replace('Z', '2')
        .replace('S', '5')
        .replace('B', '8')
        .replace('G', '6');
  }

  private static boolean checks(@NonNull String field, @NonNull String checkDigit) {
    return String.valueOf(checkDigit(field)).equals(digits(checkDigit));
  }

  /**
   * Computes the check digit of a field of the machine readable zone: the weighted sum of the
   * values of its characters modulo 10; weights 7, 3, 1 repeating; digits count as their value,
   * letters as 10 to 35 and the filler as 0.
   */
  public static int checkDigit(@NonNull String field) {
    int[] weights = {7, 3, 1};
    int sum = 0;
    for (int i = 0; i < field.length(); i++) {
      char c = field.charAt(i);
      int value;
      if (c >= '0' && c <= '9') {
        value = c - '0';
      } else if (c >= 'A' && c <= 'Z') {
        value = c - 'A' + 10;
      } else {
        value = 0;
      }
      sum += value * weights[i % 3];
    }
    return sum % 10;
  }
}
