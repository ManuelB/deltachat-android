package org.thoughtcrime.securesms.backup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class CloudBackupTest {
  /** The start of a tar archive: the header of the first file and the start of its content. */
  private static ByteArrayInputStream tar(String name, byte[] content) {
    byte[] bytes = new byte[1024];
    byte[] nameBytes = name.getBytes(StandardCharsets.US_ASCII);
    System.arraycopy(nameBytes, 0, bytes, 0, nameBytes.length);
    System.arraycopy(content, 0, bytes, 512, content.length);
    return new ByteArrayInputStream(bytes);
  }

  @Test
  public void passphrase() {
    assertNull(CloudBackup.checkPassphrase("correct horse", "correct horse"));
    assertEquals(
        CloudBackup.PassphraseProblem.TOO_SHORT, CloudBackup.checkPassphrase("short", "short"));
    assertEquals(
        CloudBackup.PassphraseProblem.MISMATCH,
        CloudBackup.checkPassphrase("correct horse", "correct house"));
  }

  @Test
  public void encryptedBackupsAreRecognized() throws IOException {
    byte[] plain = "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
    byte[] encrypted = new byte[] {7, 99, -3, 44, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
    assertFalse(CloudBackup.isEncrypted(tar("dc_database_backup.sqlite", plain)));
    assertTrue(CloudBackup.isEncrypted(tar("dc_database_backup.sqlite", encrypted)));
    // not a backup: importing tells what is wrong
    assertFalse(CloudBackup.isEncrypted(tar("holiday.jpg", encrypted)));
    assertFalse(CloudBackup.isEncrypted(new ByteArrayInputStream(new byte[100])));
  }
}
