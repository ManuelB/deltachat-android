package org.thoughtcrime.securesms.keys;

import android.content.Context;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

/**
 * Builds without Google libraries cannot recognise text in the picture of the camera: the data
 * needed to read the chip of a passport are entered by hand. See the variant of this class for
 * builds with Google libraries.
 */
public final class PassportMrzScanner {
  public interface Listener {
    void onMrzFound(@NonNull PassportAccessKey key);

    void onScannerError(@NonNull Exception e);
  }

  /** Whether this build can scan and the device has a camera. */
  public static boolean isAvailable(@NonNull Context context) {
    return false;
  }

  public PassportMrzScanner(
      @NonNull AppCompatActivity activity,
      @NonNull ViewGroup container,
      @NonNull Listener listener) {}

  public void start() {}

  public void stop() {}

  public void close() {}
}
