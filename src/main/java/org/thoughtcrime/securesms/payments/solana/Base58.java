package org.thoughtcrime.securesms.payments.solana;

import java.math.BigInteger;
import java.util.Arrays;

/** Base58 with the Bitcoin alphabet as used for Solana addresses and signatures. */
public final class Base58 {
  private static final String ALPHABET =
      "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz";
  private static final BigInteger BASE = BigInteger.valueOf(58);

  private Base58() {}

  public static String encode(byte[] data) {
    int zeros = 0;
    while (zeros < data.length && data[zeros] == 0) {
      zeros++;
    }
    StringBuilder sb = new StringBuilder();
    BigInteger value = new BigInteger(1, data);
    while (value.signum() > 0) {
      BigInteger[] divRem = value.divideAndRemainder(BASE);
      sb.append(ALPHABET.charAt(divRem[1].intValue()));
      value = divRem[0];
    }
    for (int i = 0; i < zeros; i++) {
      sb.append(ALPHABET.charAt(0));
    }
    return sb.reverse().toString();
  }

  /**
   * @throws IllegalArgumentException if the text contains characters that are not Base58
   */
  public static byte[] decode(String text) {
    int zeros = 0;
    while (zeros < text.length() && text.charAt(zeros) == ALPHABET.charAt(0)) {
      zeros++;
    }
    BigInteger value = BigInteger.ZERO;
    for (int i = 0; i < text.length(); i++) {
      int digit = ALPHABET.indexOf(text.charAt(i));
      if (digit < 0) {
        throw new IllegalArgumentException("not Base58");
      }
      value = value.multiply(BASE).add(BigInteger.valueOf(digit));
    }
    byte[] bytes = value.toByteArray();
    // strip the sign byte and leading zeros of the number
    int start = 0;
    while (start < bytes.length && bytes[start] == 0) {
      start++;
    }
    byte[] result = new byte[zeros + bytes.length - start];
    System.arraycopy(bytes, start, result, zeros, bytes.length - start);
    Arrays.fill(result, 0, zeros, (byte) 0);
    return result;
  }
}
