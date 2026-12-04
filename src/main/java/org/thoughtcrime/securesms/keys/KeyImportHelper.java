package org.thoughtcrime.securesms.keys;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;
import android.widget.Toast;
import androidx.activity.result.ActivityResultCaller;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import chat.delta.rpc.Rpc;
import com.b44t.messenger.DcContext;
import com.google.zxing.client.android.Intents;
import com.google.zxing.integration.android.IntentIntegrator;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.qr.RegistrationQrActivity;
import org.thoughtcrime.securesms.util.Util;

/**
 * Lets the user import an existing private OpenPGP key, e.g. one created by GnuPG, as the key of
 * the selected profile; either by scanning a QR code containing the ASCII-armored key or by picking
 * a file.
 *
 * <p>The core accepts a key only as long as the profile does not have one. Normally, a key is
 * generated when it is first needed (e.g. for sending a message or showing the invite code), so the
 * import has to happen before.
 *
 * <p>Instances must be created while the host is being created, see {@link
 * ActivityResultCaller#registerForActivityResult}.
 */
public class KeyImportHelper {
  private static final String TAG = KeyImportHelper.class.getSimpleName();

  /** Upper bound for key files; real keys are a few kB. */
  private static final int MAX_KEY_SIZE = 1024 * 1024;

  /** Name of the core config holding the ID of the profile's key; unset if there is no key. */
  private static final String CONFIG_KEY_ID = "key_id";

  public interface ActivityProvider {
    @Nullable
    Activity get();
  }

  private final ActivityProvider activityProvider;
  private final ActivityResultLauncher<Intent> scanLauncher;
  private final ActivityResultLauncher<String[]> fileLauncher;

  public KeyImportHelper(
      @NonNull ActivityResultCaller caller, @NonNull ActivityProvider activityProvider) {
    this.activityProvider = activityProvider;

    scanLauncher =
        caller.registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
              Intent data = result.getData();
              if (result.getResultCode() != Activity.RESULT_OK || data == null) {
                return;
              }
              // pasted from the clipboard ...
              String text = data.getStringExtra(RegistrationQrActivity.QRDATA_EXTRA);
              if (text == null) {
                // ... or scanned
                text = data.getStringExtra(Intents.Scan.RESULT);
              }
              importArmoredKey(text);
            });

    fileLauncher =
        caller.registerForActivityResult(
            new ActivityResultContracts.OpenDocument(),
            uri -> {
              if (uri != null) {
                importFromUri(uri);
              }
            });
  }

  /** Entry point: explains the import and asks for the source of the key. */
  public void showImportDialog() {
    Activity activity = activityProvider.get();
    if (activity == null) {
      return;
    }

    if (hasKey(activity)) {
      showMessage(activity, activity.getString(R.string.key_import_already_has_key));
      return;
    }

    new AlertDialog.Builder(activity)
        .setTitle(R.string.key_import_title)
        .setMessage(R.string.key_import_explain)
        .setPositiveButton(R.string.qrscan_title, (dialog, which) -> scanQrCode())
        .setNeutralButton(R.string.choose_from_files, (dialog, which) -> chooseFile())
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private void scanQrCode() {
    Activity activity = activityProvider.get();
    if (activity == null) {
      return;
    }
    Intent intent =
        new IntentIntegrator(activity)
            .setCaptureActivity(RegistrationQrActivity.class)
            .setBeepEnabled(false)
            .createScanIntent();
    intent.putExtra(RegistrationQrActivity.RAW_SCAN_EXTRA, true);
    intent.putExtra(
        RegistrationQrActivity.TITLE_EXTRA, activity.getString(R.string.key_import_title));
    scanLauncher.launch(intent);
  }

  private void chooseFile() {
    Activity activity = activityProvider.get();
    if (activity == null) {
      return;
    }
    try {
      // key files have no reliable MIME type (*.asc, *.gpg, *.key, *.txt)
      fileLauncher.launch(new String[] {"*/*"});
    } catch (ActivityNotFoundException e) {
      Toast.makeText(activity, R.string.no_app_to_handle_data, Toast.LENGTH_LONG).show();
    }
  }

  private void importFromUri(@NonNull Uri uri) {
    Activity activity = activityProvider.get();
    if (activity == null) {
      return;
    }
    Context appContext = activity.getApplicationContext();
    Util.runOnAnyBackgroundThread(
        () -> {
          String text = null;
          try (InputStream in = appContext.getContentResolver().openInputStream(uri)) {
            if (in != null) {
              ByteArrayOutputStream out = new ByteArrayOutputStream();
              byte[] buffer = new byte[8192];
              int read;
              while ((read = in.read(buffer)) != -1 && out.size() <= MAX_KEY_SIZE) {
                out.write(buffer, 0, read);
              }
              if (out.size() <= MAX_KEY_SIZE) {
                // armored keys are ASCII; Latin-1 keeps all other bytes distinguishable
                text = new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
              }
            }
          } catch (IOException | SecurityException e) {
            Log.w(TAG, "Cannot read key file", e);
          }
          final String finalText = text;
          Util.runOnMain(() -> importArmoredKey(finalText));
        });
  }

  private void importArmoredKey(@Nullable String armored) {
    Activity activity = activityProvider.get();
    if (activity == null) {
      return;
    }

    String problem = getKeyProblem(activity, armored);
    if (problem != null) {
      showMessage(activity, problem);
      return;
    }

    // check again, the key may have been generated while the user picked the key
    if (hasKey(activity)) {
      showMessage(activity, activity.getString(R.string.key_import_already_has_key));
      return;
    }

    Context appContext = activity.getApplicationContext();
    Rpc rpc = DcHelper.getRpc(activity);
    int accountId = DcHelper.getContext(activity).getAccountId();
    Util.runOnAnyBackgroundThread(
        () -> {
          String error = null;
          try {
            importKey(appContext, rpc, accountId, armored);
          } catch (Exception e) {
            Log.w(TAG, "Key import failed", e);
            error = TextUtils.isEmpty(e.getMessage()) ? e.toString() : e.getMessage();
          }

          final String finalError = error;
          Util.runOnMain(() -> onImportDone(finalError));
        });
  }

  private void onImportDone(@Nullable String error) {
    Activity activity = activityProvider.get();
    if (activity == null) {
      return;
    }
    if (error == null) {
      showMessage(activity, activity.getString(R.string.key_import_done));
    } else if (hasKey(activity)) {
      // the core refuses a second key
      showMessage(activity, activity.getString(R.string.key_import_already_has_key));
    } else {
      showMessage(activity, activity.getString(R.string.error_x, error));
    }
  }

  /**
   * Checks whether the given text is a private key that can be used for a profile.
   *
   * @return a message for the user explaining why the key cannot be used, or null if it can
   */
  public static @Nullable String getKeyProblem(@NonNull Context context, @Nullable String armored) {
    switch (OpenPgpKeyInspector.inspect(armored)) {
      case NOT_A_KEY:
        return context.getString(R.string.key_import_not_a_key);
      case PUBLIC_KEY:
        return context.getString(R.string.key_import_public_key);
      case PROTECTED_SECRET_KEY:
        return context.getString(R.string.key_import_protected);
      case UNPROTECTED_SECRET_KEY:
      case UNKNOWN:
      default:
        return null;
    }
  }

  /**
   * Imports the given ASCII-armored private key as the key of the profile. Blocking, to be called
   * from a background thread; throws if the import fails, e.g. because the profile has a key.
   */
  public static void importKey(
      @NonNull Context context, @NonNull Rpc rpc, int accountId, @NonNull String armored)
      throws Exception {
    // the core imports keys from files only; use a private directory and remove it at once
    File dir = new File(context.getCacheDir(), "key-import-" + System.nanoTime());
    File file = new File(dir, "private-key.asc");
    try {
      if (!dir.mkdirs()) {
        throw new IOException("Cannot create " + dir);
      }
      try (FileOutputStream out = new FileOutputStream(file)) {
        out.write(armored.getBytes(StandardCharsets.ISO_8859_1));
      }
      rpc.importSelfKeys(accountId, file.getAbsolutePath(), null);
    } finally {
      if (file.exists() && !file.delete()) {
        Log.e(TAG, "Cannot delete temporary key file");
      }
      dir.delete();
    }
  }

  /**
   * Whether the selected profile already has a key. Other than most key-related calls, this does
   * not generate one.
   */
  public static boolean hasKey(@NonNull Context context) {
    DcContext dcContext = DcHelper.getContext(context);
    return !TextUtils.isEmpty(dcContext.getConfig(CONFIG_KEY_ID));
  }

  private static void showMessage(@NonNull Activity activity, @NonNull String message) {
    if (activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setMessage(message)
        .setPositiveButton(R.string.ok, null)
        .show();
  }
}
