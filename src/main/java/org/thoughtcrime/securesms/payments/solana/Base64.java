package org.thoughtcrime.securesms.payments.solana;

import java.io.ByteArrayOutputStream;

/**
 * Base64 without dependencies on Android or newer Java versions, so that the payment code can be
 * tested on the JVM and runs on all supported Android versions.
 */
public final class Base64 {
  private static final String ALPHABET =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

  private Base64() {}

  public static String encode(byte[] data) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < data.length; i += 3) {
      int b0 = data[i] & 0xff;
      int b1 = i + 1 < data.length ? data[i + 1] & 0xff : 0;
      int b2 = i + 2 < data.length ? data[i + 2] & 0xff : 0;
      sb.append(ALPHABET.charAt(b0 >> 2));
      sb.append(ALPHABET.charAt(((b0 & 0x03) << 4) | (b1 >> 4)));
      sb.append(i + 1 < data.length ? ALPHABET.charAt(((b1 & 0x0f) << 2) | (b2 >> 6)) : '=');
      sb.append(i + 2 < data.length ? ALPHABET.charAt(b2 & 0x3f) : '=');
    }
    return sb.toString();
  }

  /**
   * Decodes standard and URL-safe Base64; whitespace and padding are ignored.
   *
   * @throws IllegalArgumentException if the text contains other characters
   */
  public static byte[] decode(String text) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int buffer = 0;
    int bits = 0;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '=' || Character.isWhitespace(c)) {
        continue;
      }
      if (c == '-') {
        c = '+';
      } else if (c == '_') {
        c = '/';
      }
      int value = ALPHABET.indexOf(c);
      if (value < 0) {
        throw new IllegalArgumentException("not Base64");
      }
      buffer = (buffer << 6) | value;
      bits += 6;
      if (bits >= 8) {
        bits -= 8;
        out.write((buffer >> bits) & 0xff);
      }
    }
    return out.toByteArray();
  }
}
