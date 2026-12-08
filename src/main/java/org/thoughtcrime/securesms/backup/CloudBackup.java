package org.thoughtcrime.securesms.backup;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * Helpers for backups that are stored outside of the device, e.g. on Google Drive.
 *
 * <p>The backup is written to the cache of the app first and then handed to the storage provider
 * the user picks in the file dialog of the system. So every provider installed on the device can be
 * used without the app needing an account or access to the storage. As the backup contains the
 * private key and the wallet of the profile, it is always encrypted with a passphrase.
 */
public final class CloudBackup {
  /** Shorter passphrases are rejected: the backup leaves the device. */
  public static final int MIN_PASSPHRASE_LENGTH = 8;

  public static final String MIME_TYPE = "application/x-tar";

  private static final String DIR = "cloud-backup";
  private static final String DATABASE_SUFFIX = ".sqlite";
  private static final byte[] SQLITE_MAGIC =
      "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
  private static final int TAR_BLOCK = 512;
  private static final int TAR_NAME_LENGTH = 100;

  private CloudBackup() {}

  /** Why a passphrase is not accepted. */
  public enum PassphraseProblem {
    TOO_SHORT,
    MISMATCH
  }

  /** Checks the passphrase typed in twice; returns null if it is fine. */
  public static @Nullable PassphraseProblem checkPassphrase(
      @NonNull String passphrase, @NonNull String repeated) {
    if (passphrase.length() < MIN_PASSPHRASE_LENGTH) {
      return PassphraseProblem.TOO_SHORT;
    }
    if (!passphrase.equals(repeated)) {
      return PassphraseProblem.MISMATCH;
    }
    return null;
  }

  /** The empty directory the backup is exported to before it is handed to the provider. */
  public static @NonNull File prepareDir(@NonNull Context context) throws IOException {
    File dir = getDir(context);
    clear(context);
    if (!dir.isDirectory() && !dir.mkdirs()) {
      throw new IOException("Cannot create " + dir);
    }
    return dir;
  }

  private static @NonNull File getDir(@NonNull Context context) {
    return new File(context.getCacheDir(), DIR);
  }

  /** Returns the exported backup waiting to be handed to the provider, or null. */
  public static @Nullable File findExported(@NonNull Context context) {
    File[] files = getDir(context).listFiles((dir, name) -> name.endsWith(".tar"));
    return files == null || files.length == 0 ? null : files[0];
  }

  /** Removes exported backups from the cache; they must not stay there. */
  public static void clear(@NonNull Context context) {
    File[] files = getDir(context).listFiles();
    if (files != null) {
      for (File file : files) {
        //noinspection ResultOfMethodCallIgnored
        file.delete();
      }
    }
  }

  /**
   * Whether the backup file is encrypted with a passphrase. A backup is a tar archive starting with
   * the database; an encrypted database does not start with the magic bytes of SQLite.
   *
   * @return false also if the file does not look like a backup at all, importing tells that
   */
  public static boolean isEncrypted(@NonNull File backup) {
    try (InputStream in = new FileInputStream(backup)) {
      return isEncrypted(in);
    } catch (IOException e) {
      return false;
    }
  }

  static boolean isEncrypted(@NonNull InputStream in) throws IOException {
    DataInputStream data = new DataInputStream(in);
    byte[] header = new byte[TAR_BLOCK];
    byte[] start = new byte[SQLITE_MAGIC.length];
    try {
      data.readFully(header);
      data.readFully(start);
    } catch (IOException e) {
      return false;
    }
    int nameLength = 0;
    while (nameLength < TAR_NAME_LENGTH && header[nameLength] != 0) {
      nameLength++;
    }
    String name = new String(header, 0, nameLength, StandardCharsets.US_ASCII);
    if (!name.endsWith(DATABASE_SUFFIX)) {
      return false;
    }
    return !java.util.Arrays.equals(start, SQLITE_MAGIC);
  }
}
