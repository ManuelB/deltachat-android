package org.thoughtcrime.securesms.payments;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.thoughtcrime.securesms.payments.solana.Base58;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;

/**
 * Reads the secret key of an existing Solana wallet in the formats other wallets export it:
 *
 * <ul>
 *   <li>Base58 of the secret key (64 bytes), e.g. from Phantom,
 *   <li>a JSON array of bytes as written by solana-keygen,
 *   <li>a recovery phrase (BIP39) of 12 to 24 words. As wallets derive their keys differently from
 *       the phrase, this results in several candidates.
 * </ul>
 */
public final class WalletImport {
  /** A wallet that the input may stand for. */
  public static final class Candidate {
    /** How the key was derived, e.g. "m/44'/501'/0'/0'"; empty if the key was given directly. */
    public final String derivation;

    public final SolanaKeypair keypair;

    Candidate(String derivation, SolanaKeypair keypair) {
      this.derivation = derivation;
      this.keypair = keypair;
    }
  }

  /** Scheme of QR codes for importing a wallet, see {@link #textOfQr(String)}. */
  public static final String QR_SCHEME = "dcwallet";

  private static final String QR_PREFIX = QR_SCHEME + ":1?s=";
  private static final int HARDENED = 0x80000000;
  private static final int PHRASE_ACCOUNTS = 3;

  private WalletImport() {}

  /**
   * @return the wallets the input may stand for, never empty
   * @throws IllegalArgumentException if the input is not a secret key in a known format
   */
  public static List<Candidate> parse(String input) {
    String text = input == null ? "" : input.trim();
    if (text.isEmpty()) {
      throw new IllegalArgumentException("empty");
    }
    List<Candidate> candidates = new ArrayList<>();
    if (text.startsWith("[")) {
      candidates.add(new Candidate("", fromBytes(parseByteArray(text))));
    } else if (text.split("\\s+").length > 1) {
      addPhraseCandidates(candidates, text);
    } else {
      candidates.add(new Candidate("", fromBytes(Base58.decode(text))));
    }
    return candidates;
  }

  /**
   * The secret key or recovery phrase contained in a scanned QR code, to be passed to {@link
   * #parse(String)}.
   *
   * <p>QR codes created by {@code scripts/make-wallet-qr.py} have the form {@code
   * dcwallet:1?s=SECRET} with the percent-encoded secret key or recovery phrase. Other QR codes are
   * expected to contain the secret key or the recovery phrase directly, as some wallets show them.
   */
  public static String textOfQr(String qr) {
    String text = qr == null ? "" : qr.trim();
    if (!text.regionMatches(true, 0, QR_SCHEME + ":", 0, QR_SCHEME.length() + 1)) {
      return text;
    }
    if (!text.regionMatches(true, 0, QR_PREFIX, 0, QR_PREFIX.length())) {
      throw new IllegalArgumentException("unknown version of the QR code");
    }
    String value = text.substring(QR_PREFIX.length());
    int end = value.indexOf('&');
    if (end >= 0) {
      value = value.substring(0, end);
    }
    try {
      return java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8");
    } catch (java.io.UnsupportedEncodingException | IllegalArgumentException e) {
      throw new IllegalArgumentException("invalid QR code");
    }
  }

  private static SolanaKeypair fromBytes(byte[] bytes) {
    // 32 bytes are not accepted: they are most likely an address, not a seed
    if (bytes.length != 2 * SolanaKeypair.SEED_LENGTH) {
      throw new IllegalArgumentException("a secret key has 64 bytes");
    }
    SolanaKeypair keypair =
        SolanaKeypair.fromSeed(Arrays.copyOfRange(bytes, 0, SolanaKeypair.SEED_LENGTH));
    byte[] publicKey = Arrays.copyOfRange(bytes, SolanaKeypair.SEED_LENGTH, bytes.length);
    if (!Arrays.equals(publicKey, keypair.getPublicKey().toBytes())) {
      throw new IllegalArgumentException("the public key does not belong to the secret key");
    }
    return keypair;
  }

  private static byte[] parseByteArray(String text) {
    if (!text.endsWith("]")) {
      throw new IllegalArgumentException("not a list of bytes");
    }
    String[] parts = text.substring(1, text.length() - 1).split(",");
    byte[] bytes = new byte[parts.length];
    for (int i = 0; i < parts.length; i++) {
      int value;
      try {
        value = Integer.parseInt(parts[i].trim());
      } catch (NumberFormatException e) {
        throw new IllegalArgumentException("not a list of bytes");
      }
      if (value < 0 || value > 255) {
        throw new IllegalArgumentException("not a list of bytes");
      }
      bytes[i] = (byte) value;
    }
    return bytes;
  }

  // Recovery phrases

  private static void addPhraseCandidates(List<Candidate> candidates, String text) {
    String[] words = text.toLowerCase(Locale.ROOT).split("\\s+");
    if (words.length < 12 || words.length > 24 || words.length % 3 != 0) {
      throw new IllegalArgumentException("a recovery phrase has 12, 15, 18, 21 or 24 words");
    }
    for (String word : words) {
      if (!word.matches("\\p{L}+")) {
        throw new IllegalArgumentException("a recovery phrase consists of words only");
      }
    }
    StringBuilder phrase = new StringBuilder();
    for (String word : words) {
      if (phrase.length() > 0) {
        phrase.append(' ');
      }
      phrase.append(word);
    }
    byte[] seed = bip39Seed(phrase.toString(), "");
    // Phantom, Solflare and most other wallets: one wallet per account number
    for (int account = 0; account < PHRASE_ACCOUNTS; account++) {
      candidates.add(
          new Candidate(
              "m/44'/501'/" + account + "'/0'", derive(seed, new int[] {44, 501, account, 0})));
    }
    candidates.add(new Candidate("m/44'/501'/0'", derive(seed, new int[] {44, 501, 0})));
    candidates.add(new Candidate("m/44'/501'", derive(seed, new int[] {44, 501})));
    // solana-keygen without a derivation path: the first half of the BIP39 seed
    candidates.add(
        new Candidate(
            "solana-keygen",
            SolanaKeypair.fromSeed(Arrays.copyOfRange(seed, 0, SolanaKeypair.SEED_LENGTH))));
  }

  /** The seed of a recovery phrase according to BIP39: PBKDF2 with HMAC-SHA512. */
  static byte[] bip39Seed(String phrase, String passphrase) {
    byte[] password =
        Normalizer.normalize(phrase, Normalizer.Form.NFKD).getBytes(StandardCharsets.UTF_8);
    byte[] salt =
        Normalizer.normalize("mnemonic" + passphrase, Normalizer.Form.NFKD)
            .getBytes(StandardCharsets.UTF_8);
    // one block of PBKDF2 is sufficient as the seed is as long as the output of the hash
    byte[] block = Arrays.copyOf(salt, salt.length + 4);
    block[block.length - 1] = 1;
    byte[] u = hmacSha512(password, block);
    byte[] result = u.clone();
    for (int i = 1; i < 2048; i++) {
      u = hmacSha512(password, u);
      for (int j = 0; j < result.length; j++) {
        result[j] ^= u[j];
      }
    }
    return result;
  }

  /** Derives an Ed25519 key according to SLIP-0010; all levels of the path are hardened. */
  static SolanaKeypair derive(byte[] seed, int[] path) {
    byte[] state = hmacSha512("ed25519 seed".getBytes(StandardCharsets.US_ASCII), seed);
    for (int level : path) {
      int index = level | HARDENED;
      byte[] data = new byte[1 + 32 + 4];
      System.arraycopy(state, 0, data, 1, 32);
      data[33] = (byte) (index >>> 24);
      data[34] = (byte) (index >>> 16);
      data[35] = (byte) (index >>> 8);
      data[36] = (byte) index;
      state = hmacSha512(Arrays.copyOfRange(state, 32, 64), data);
    }
    return SolanaKeypair.fromSeed(Arrays.copyOfRange(state, 0, 32));
  }

  private static byte[] hmacSha512(byte[] key, byte[] data) {
    try {
      Mac mac = Mac.getInstance("HmacSHA512");
      mac.init(new SecretKeySpec(key, "HmacSHA512"));
      return mac.doFinal(data);
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
