package org.thoughtcrime.securesms.keys;

import android.util.Base64;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Minimal OpenPGP packet inspection, just enough to tell whether some text is an ASCII-armored
 * private key and whether its secret material is usable without a passphrase.
 *
 * <p>The core stores an imported key as-is and always uses it with an empty passphrase. As the key
 * of a profile cannot be replaced afterwards, importing a passphrase-protected key would leave the
 * profile with a key that can never sign or decrypt. Therefore, this is checked before the import.
 */
public final class OpenPgpKeyInspector {

  public enum Result {
    /** A private key whose secret material is not protected: can be imported. */
    UNPROTECTED_SECRET_KEY,
    /** A private key protected by a passphrase (or with secret material stripped). */
    PROTECTED_SECRET_KEY,
    /** A public key only. */
    PUBLIC_KEY,
    /** Not an ASCII-armored OpenPGP key at all. */
    NOT_A_KEY,
    /** A private key block we could not fully parse; the core has to decide. */
    UNKNOWN
  }

  private static final String BEGIN_PRIVATE = "-----BEGIN PGP PRIVATE KEY BLOCK-----";
  private static final String BEGIN_PUBLIC = "-----BEGIN PGP PUBLIC KEY BLOCK-----";

  private static final int TAG_SECRET_KEY = 5;
  private static final int TAG_PUBLIC_KEY = 6;
  private static final int TAG_SECRET_SUBKEY = 7;

  private OpenPgpKeyInspector() {}

  public static @NonNull Result inspect(@Nullable String armored) {
    if (armored == null) {
      return Result.NOT_A_KEY;
    }
    int begin = armored.indexOf(BEGIN_PRIVATE);
    if (begin < 0) {
      return armored.contains(BEGIN_PUBLIC) ? Result.PUBLIC_KEY : Result.NOT_A_KEY;
    }
    byte[] data = dearmor(armored.substring(begin + BEGIN_PRIVATE.length()));
    if (data == null) {
      return Result.NOT_A_KEY;
    }
    try {
      return inspectPackets(data);
    } catch (RuntimeException e) {
      // truncated or otherwise unexpected data
      return Result.UNKNOWN;
    }
  }

  /** Extracts the binary data from the text following the BEGIN line. */
  private static @Nullable byte[] dearmor(@NonNull String afterBeginLine) {
    String[] lines = afterBeginLine.split("\r?\n|\r", -1);
    StringBuilder base64 = new StringBuilder();
    boolean inHeaders = true;
    // lines[0] is the remainder of the BEGIN line
    for (int i = 1; i < lines.length; i++) {
      String line = lines[i].trim();
      if (inHeaders) {
        // armor headers ("Comment: ...") end with an empty line
        if (line.isEmpty()) {
          inHeaders = false;
          continue;
        }
        if (line.contains(": ") || line.endsWith(":")) {
          continue;
        }
        // no empty line after the headers (lost e.g. by sloppy copy and paste): data starts here
        inHeaders = false;
      }
      if (line.startsWith("-----")) {
        break;
      }
      if (line.startsWith("=")) {
        break; // CRC24 checksum
      }
      base64.append(line);
    }
    if (base64.length() == 0) {
      return null;
    }
    try {
      return Base64.decode(base64.toString(), Base64.DEFAULT);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static @NonNull Result inspectPackets(@NonNull byte[] data) {
    Reader reader = new Reader(data);
    boolean seenSecretKey = false;

    while (reader.hasRemaining()) {
      int header = reader.u8();
      if ((header & 0x80) == 0) {
        return seenSecretKey ? Result.UNKNOWN : Result.NOT_A_KEY;
      }
      int tag;
      long length;
      if ((header & 0x40) != 0) {
        // new packet format
        tag = header & 0x3f;
        int first = reader.u8();
        if (first < 192) {
          length = first;
        } else if (first < 224) {
          length = ((first - 192) << 8) + reader.u8() + 192;
        } else if (first == 255) {
          length = reader.u32();
        } else {
          return Result.UNKNOWN; // partial body lengths are not used for key packets
        }
      } else {
        // old packet format
        tag = (header >> 2) & 0x0f;
        switch (header & 0x03) {
          case 0:
            length = reader.u8();
            break;
          case 1:
            length = reader.u16();
            break;
          case 2:
            length = reader.u32();
            break;
          default:
            return Result.UNKNOWN; // indeterminate length
        }
      }

      int bodyStart = reader.position();
      if (length > reader.remaining()) {
        return Result.UNKNOWN;
      }

      if (tag == TAG_PUBLIC_KEY && !seenSecretKey) {
        return Result.PUBLIC_KEY;
      } else if (tag == TAG_SECRET_KEY || tag == TAG_SECRET_SUBKEY) {
        seenSecretKey = true;
        Boolean isProtected = isSecretKeyPacketProtected(reader);
        if (isProtected == null) {
          return Result.UNKNOWN;
        } else if (isProtected) {
          return Result.PROTECTED_SECRET_KEY;
        }
      }

      reader.seek(bodyStart + (int) length);
    }

    return seenSecretKey ? Result.UNPROTECTED_SECRET_KEY : Result.NOT_A_KEY;
  }

  /**
   * Reads the public part of a secret (sub)key packet up to the "string-to-key usage" octet.
   *
   * @return whether the secret material is protected, or null if the packet format is not known
   */
  private static @Nullable Boolean isSecretKeyPacketProtected(@NonNull Reader reader) {
    int version = reader.u8();
    reader.skip(4); // creation time
    int algorithm = reader.u8();

    if (version == 6) {
      long publicLength = reader.u32();
      reader.skip((int) publicLength);
    } else if (version == 4) {
      switch (algorithm) {
        case 1: // RSA
        case 2:
        case 3:
          reader.skipMpis(2);
          break;
        case 16: // Elgamal
          reader.skipMpis(3);
          break;
        case 17: // DSA
          reader.skipMpis(4);
          break;
        case 18: // ECDH: curve OID, point, KDF parameters
          reader.skipLengthPrefixed();
          reader.skipMpis(1);
          reader.skipLengthPrefixed();
          break;
        case 19: // ECDSA: curve OID, point
        case 22: // EdDSA (legacy): curve OID, point
          reader.skipLengthPrefixed();
          reader.skipMpis(1);
          break;
        case 25: // X25519
        case 27: // Ed25519
          reader.skip(32);
          break;
        case 26: // X448
          reader.skip(56);
          break;
        case 28: // Ed448
          reader.skip(57);
          break;
        default:
          return null;
      }
    } else {
      return null;
    }

    // 0 means the secret material follows unencrypted;
    // everything else is some kind of protection (including GnuPG's stripped "dummy" keys).
    int s2kUsage = reader.u8();
    return s2kUsage != 0;
  }

  /** Bounds-checked cursor; throws IndexOutOfBoundsException on truncated data. */
  private static final class Reader {
    private final byte[] data;
    private int pos = 0;

    Reader(byte[] data) {
      this.data = data;
    }

    boolean hasRemaining() {
      return pos < data.length;
    }

    int remaining() {
      return data.length - pos;
    }

    int position() {
      return pos;
    }

    void seek(int newPos) {
      if (newPos < pos || newPos > data.length) {
        throw new IndexOutOfBoundsException();
      }
      pos = newPos;
    }

    void skip(int count) {
      if (count < 0) {
        throw new IndexOutOfBoundsException();
      }
      seek(pos + count);
    }

    int u8() {
      if (pos >= data.length) {
        throw new IndexOutOfBoundsException();
      }
      return data[pos++] & 0xff;
    }

    int u16() {
      return (u8() << 8) | u8();
    }

    long u32() {
      long value = ((long) u16() << 16) | u16();
      if (value > Integer.MAX_VALUE) {
        throw new IndexOutOfBoundsException();
      }
      return value;
    }

    void skipMpis(int count) {
      for (int i = 0; i < count; i++) {
        int bits = u16();
        skip((bits + 7) / 8);
      }
    }

    void skipLengthPrefixed() {
      skip(u8());
    }
  }
}
