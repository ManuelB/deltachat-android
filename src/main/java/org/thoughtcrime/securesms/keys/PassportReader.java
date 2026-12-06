package org.thoughtcrime.securesms.keys;

import android.nfc.tech.IsoDep;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.WorkerThread;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import net.sf.scuba.smartcards.CardService;
import net.sf.scuba.smartcards.CardServiceException;
import org.jmrtd.BACKey;
import org.jmrtd.BACKeySpec;
import org.jmrtd.PassportService;
import org.jmrtd.lds.CardAccessFile;
import org.jmrtd.lds.PACEInfo;
import org.jmrtd.lds.SecurityInfo;

/**
 * Reads the files of the chip of an electronic passport (ICAO Doc 9303) that are needed to certify
 * a key: the machine readable zone (EF.DG1) and the document security object (EF.SOD) with the
 * signature of the issuing state. The photo and the other data groups are not read.
 */
public final class PassportReader {
  private static final String TAG = PassportReader.class.getSimpleName();

  /** Passports answer slowly while they compute. */
  private static final int TIMEOUT_MS = 10000;

  /** Files are much smaller; guards against chips that never end a file. */
  private static final int MAX_FILE_SIZE = 64 * 1024;

  /** The files read from a passport, as they are stored on the chip. */
  public static final class Files {
    public final @NonNull byte[] dg1;
    public final @NonNull byte[] sod;

    Files(@NonNull byte[] dg1, @NonNull byte[] sod) {
      this.dg1 = dg1;
      this.sod = sod;
    }
  }

  /** The chip refused the access key: the entered data do not match the passport. */
  public static final class AccessDeniedException extends IOException {
    AccessDeniedException(Throwable cause) {
      super("Access denied", cause);
    }
  }

  private PassportReader() {}

  /**
   * Reads the passport that is in the field.
   *
   * @throws AccessDeniedException if the access key is wrong
   * @throws IOException if the connection is lost or the document is not a passport
   */
  @WorkerThread
  public static @NonNull Files read(@NonNull IsoDep isoDep, @NonNull PassportAccessKey key)
      throws IOException {
    isoDep.setTimeout(TIMEOUT_MS);
    CardService cardService = CardService.getInstance(isoDep);
    PassportService service = null;
    try {
      cardService.open();
      service =
          new PassportService(
              cardService,
              PassportService.NORMAL_MAX_TRANCEIVE_LENGTH,
              PassportService.DEFAULT_MAX_BLOCKSIZE,
              false,
              false);
      service.open();

      BACKeySpec bacKey = new BACKey(key.documentNumber, key.dateOfBirth, key.dateOfExpiry);
      boolean paceSucceeded = tryPace(service, bacKey);
      service.sendSelectApplet(paceSucceeded);
      if (!paceSucceeded) {
        // older passports only support Basic Access Control
        try {
          service.doBAC(bacKey);
        } catch (CardServiceException e) {
          throw new AccessDeniedException(e);
        }
      }

      byte[] dg1 = readFile(service, PassportService.EF_DG1);
      byte[] sod = readFile(service, PassportService.EF_SOD);
      return new Files(dg1, sod);
    } catch (CardServiceException e) {
      throw new IOException(e.getMessage(), e);
    } finally {
      if (service != null) {
        service.close();
      } else {
        cardService.close();
      }
    }
  }

  /**
   * Opens the secure channel by PACE if the passport supports it.
   *
   * @return whether the channel is open
   */
  private static boolean tryPace(@NonNull PassportService service, @NonNull BACKeySpec bacKey) {
    PACEInfo paceInfo = null;
    try (InputStream in = service.getInputStream(PassportService.EF_CARD_ACCESS)) {
      CardAccessFile cardAccessFile = new CardAccessFile(in);
      for (SecurityInfo securityInfo : cardAccessFile.getSecurityInfos()) {
        if (securityInfo instanceof PACEInfo) {
          paceInfo = (PACEInfo) securityInfo;
          break;
        }
      }
    } catch (Exception e) {
      // passports without PACE do not have the file
      Log.i(TAG, "No PACE: " + e);
      return false;
    }
    if (paceInfo == null) {
      return false;
    }
    try {
      service.doPACE(
          bacKey,
          paceInfo.getObjectIdentifier(),
          PACEInfo.toParameterSpec(paceInfo.getParameterId()),
          null);
      return true;
    } catch (CardServiceException e) {
      // Basic Access Control may still work, e.g. if the phone lacks the needed cryptography;
      // a wrong key is refused there as well.
      Log.w(TAG, "PACE failed", e);
      return false;
    }
  }

  private static @NonNull byte[] readFile(@NonNull PassportService service, short fileId)
      throws IOException, CardServiceException {
    try (InputStream in = service.getInputStream(fileId)) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[1024];
      int read;
      while ((read = in.read(buffer)) != -1) {
        out.write(buffer, 0, read);
        if (out.size() > MAX_FILE_SIZE) {
          throw new IOException("File of the passport is too large");
        }
      }
      return out.toByteArray();
    }
  }
}
