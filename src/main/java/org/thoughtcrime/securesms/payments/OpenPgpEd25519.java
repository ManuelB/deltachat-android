package org.thoughtcrime.securesms.payments;

import java.util.Arrays;
import org.thoughtcrime.securesms.payments.solana.Base64;

/**
 * Reads the Ed25519 primary key of an OpenPGP key.
 *
 * <p>Solana wallets are Ed25519 key pairs as well, so the primary key of an OpenPGP key is also the
 * key of a Solana wallet: the public key is the address, the secret key signs transactions. This
 * allows sending money to people who do not have a wallet yet: they can claim it later with their
 * OpenPGP key.
 */
public final class OpenPgpEd25519 {
  private static final int TAG_SECRET_KEY = 5;
  private static final int TAG_PUBLIC_KEY = 6;

  private static final int ALGO_EDDSA_LEGACY = 22;
  private static final int ALGO_ED25519 = 27;

  /** OID 1.3.6.1.4.1.11591.15.1 of the curve Ed25519. */
  private static final byte[] OID_ED25519 = {
    0x2B, 0x06, 0x01, 0x04, 0x01, (byte) 0xDA, 0x47, 0x0F, 0x01
  };

  /** Thrown if the key cannot be used, e.g. because it is an RSA key. */
  public static class UnsupportedKeyException extends Exception {
    public UnsupportedKeyException(String message) {
      super(message);
    }
  }

  private OpenPgpEd25519() {}

  /** Removes the ASCII armor from a key: returns the binary packets. */
  public static byte[] dearmor(String armored) throws UnsupportedKeyException {
    StringBuilder base64 = new StringBuilder();
    boolean inBlock = false;
    boolean inHeaders = false;
    for (String rawLine : armored.split("\n")) {
      String line = rawLine.trim();
      if (line.startsWith("-----BEGIN PGP")) {
        inBlock = true;
        inHeaders = true;
      } else if (line.startsWith("-----END PGP")) {
        break;
      } else if (inBlock && inHeaders) {
        // armor headers end with an empty line
        if (line.isEmpty()) {
          inHeaders = false;
        } else if (!line.contains(": ")) {
          inHeaders = false;
          base64.append(line);
        }
      } else if (inBlock && !line.startsWith("=")) { // "=" starts the checksum
        base64.append(line);
      }
    }
    if (base64.length() == 0) {
      throw new UnsupportedKeyException("not an armored OpenPGP key");
    }
    try {
      return Base64.decode(base64.toString());
    } catch (IllegalArgumentException e) {
      throw new UnsupportedKeyException("not an armored OpenPGP key");
    }
  }

  /**
   * Returns the 32 bytes Ed25519 public key of the primary key.
   *
   * @param key binary public or secret OpenPGP key
   */
  public static byte[] publicKey(byte[] key) throws UnsupportedKeyException {
    return parse(key, false);
  }

  /**
   * Returns the 32 bytes seed of the Ed25519 primary key.
   *
   * @param key binary secret OpenPGP key that is not protected by a passphrase
   */
  public static byte[] secretSeed(byte[] key) throws UnsupportedKeyException {
    return parse(key, true);
  }

  private static byte[] parse(byte[] key, boolean secret) throws UnsupportedKeyException {
    try {
      // The primary key is the first packet.
      int pos = 0;
      int header = key[pos++] & 0xff;
      if ((header & 0x80) == 0) {
        throw new UnsupportedKeyException("not an OpenPGP key");
      }
      int tag;
      int length;
      if ((header & 0x40) != 0) { // new packet format
        tag = header & 0x3f;
        int first = key[pos++] & 0xff;
        if (first < 192) {
          length = first;
        } else if (first < 224) {
          length = ((first - 192) << 8) + (key[pos++] & 0xff) + 192;
        } else if (first == 255) {
          length = readInt(key, pos, 4);
          pos += 4;
        } else {
          throw new UnsupportedKeyException("unsupported packet length");
        }
      } else { // old packet format
        tag = (header >> 2) & 0x0f;
        int lengthType = header & 0x03;
        if (lengthType == 3) {
          throw new UnsupportedKeyException("unsupported packet length");
        }
        int lengthBytes = 1 << lengthType;
        length = readInt(key, pos, lengthBytes);
        pos += lengthBytes;
      }
      if (tag != TAG_SECRET_KEY && tag != TAG_PUBLIC_KEY) {
        throw new UnsupportedKeyException("not an OpenPGP key");
      }
      if (secret && tag != TAG_SECRET_KEY) {
        throw new UnsupportedKeyException("not a secret key");
      }
      int end = pos + length;
      if (length < 0 || end > key.length) {
        throw new UnsupportedKeyException("truncated key");
      }

      int version = key[pos++] & 0xff;
      if (version != 4 && version != 6) {
        throw new UnsupportedKeyException("unsupported key version " + version);
      }
      pos += 4; // creation time
      int algorithm = key[pos++] & 0xff;
      if (version == 6) {
        pos += 4; // length of the public key material
      }

      byte[] publicKey;
      if (algorithm == ALGO_EDDSA_LEGACY) {
        int oidLength = key[pos++] & 0xff;
        byte[] oid = Arrays.copyOfRange(key, pos, pos + oidLength);
        pos += oidLength;
        if (!Arrays.equals(oid, OID_ED25519)) {
          throw new UnsupportedKeyException("the key is not an Ed25519 key");
        }
        int bits = readInt(key, pos, 2);
        pos += 2;
        int bytes = (bits + 7) / 8;
        // the point is prefixed with 0x40 ("native" format)
        if (bytes != 33 || key[pos] != 0x40) {
          throw new UnsupportedKeyException("unexpected public key format");
        }
        publicKey = Arrays.copyOfRange(key, pos + 1, pos + 33);
        pos += bytes;
      } else if (algorithm == ALGO_ED25519) {
        publicKey = Arrays.copyOfRange(key, pos, pos + 32);
        pos += 32;
      } else {
        throw new UnsupportedKeyException("the key is not an Ed25519 key");
      }
      if (pos > end) {
        throw new UnsupportedKeyException("truncated key");
      }
      if (!secret) {
        return publicKey;
      }

      int s2kUsage = key[pos++] & 0xff;
      if (s2kUsage != 0) {
        throw new UnsupportedKeyException("the key is protected by a passphrase");
      }
      byte[] seed = new byte[32];
      if (algorithm == ALGO_EDDSA_LEGACY) {
        int bits = readInt(key, pos, 2);
        pos += 2;
        int bytes = (bits + 7) / 8;
        if (bytes > 32 || pos + bytes > end) {
          throw new UnsupportedKeyException("unexpected secret key format");
        }
        // leading zero bytes are not stored
        System.arraycopy(key, pos, seed, 32 - bytes, bytes);
      } else {
        if (pos + 32 > end) {
          throw new UnsupportedKeyException("truncated key");
        }
        System.arraycopy(key, pos, seed, 0, 32);
      }
      return seed;
    } catch (ArrayIndexOutOfBoundsException | IllegalArgumentException e) {
      throw new UnsupportedKeyException("truncated key");
    }
  }

  private static int readInt(byte[] data, int pos, int bytes) {
    int value = 0;
    for (int i = 0; i < bytes; i++) {
      value = (value << 8) | (data[pos + i] & 0xff);
    }
    return value;
  }
}
