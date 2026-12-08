package org.thoughtcrime.securesms.preferences;

import static android.app.Activity.RESULT_OK;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.util.Log;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.CheckBoxPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import chat.delta.rpc.Rpc;
import com.b44t.messenger.DcContext;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import org.thoughtcrime.securesms.ApplicationPreferencesActivity;
import org.thoughtcrime.securesms.BlockedContactsActivity;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.backup.CloudBackup;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.permissions.Permissions;
import org.thoughtcrime.securesms.util.ScreenLockUtil;
import org.thoughtcrime.securesms.util.Util;
import org.thoughtcrime.securesms.util.ViewUtil;
import org.thoughtcrime.securesms.util.views.ProgressDialog;

public class ChatsPreferenceFragment extends ListSummaryPreferenceFragment {
  private static final String TAG = ChatsPreferenceFragment.class.getSimpleName();

  private ActivityResultLauncher<Intent> screenLockLauncher;
  private ActivityResultLauncher<Intent> cloudScreenLockLauncher;
  private ActivityResultLauncher<Intent> cloudSaveLauncher;

  private ListPreference mediaQuality;
  private ListPreference autoDownload;
  private CheckBoxPreference readReceiptsCheckbox;

  private ListPreference autoDelDevice;

  @Override
  public void onCreate(Bundle paramBundle) {
    super.onCreate(paramBundle);

    screenLockLauncher =
        registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
              if (result.getResultCode() == RESULT_OK) {
                performBackup();
              }
            });

    cloudScreenLockLauncher =
        registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result -> {
              if (result.getResultCode() == RESULT_OK) {
                askCloudBackupPassphrase();
              }
            });
    cloudSaveLauncher =
        registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(),
            result ->
                onCloudBackupDestination(
                    result.getResultCode() == RESULT_OK && result.getData() != null
                        ? result.getData().getData()
                        : null));

    mediaQuality = (ListPreference) this.findPreference("pref_compression");
    if (mediaQuality != null) {
      mediaQuality.setOnPreferenceChangeListener(
          (preference, newValue) -> {
            updateListSummary(preference, newValue);
            dcContext.setConfigInt(DcHelper.CONFIG_MEDIA_QUALITY, Util.objectToInt(newValue));
            return true;
          });
    }

    autoDownload = findPreference("auto_download");
    if (autoDownload != null) {
      autoDownload.setOnPreferenceChangeListener(
          (preference, newValue) -> {
            updateListSummary(preference, newValue);
            dcContext.setConfigInt("download_limit", Util.objectToInt(newValue));
            return true;
          });
    }
    nicerAutoDownloadNames();

    readReceiptsCheckbox = (CheckBoxPreference) this.findPreference("pref_read_receipts");
    if (readReceiptsCheckbox != null) {
      readReceiptsCheckbox.setOnPreferenceChangeListener(new ReadReceiptToggleListener());
    }

    this.findPreference("preference_category_blocked")
        .setOnPreferenceClickListener(new BlockedContactsClickListener());

    Preference backup = this.findPreference("pref_backup");
    if (backup != null) {
      backup.setOnPreferenceClickListener(new BackupListener());
    }

    Preference cloudBackup = this.findPreference("pref_cloud_backup");
    if (cloudBackup != null) {
      cloudBackup.setOnPreferenceClickListener(
          preference -> {
            boolean result =
                ScreenLockUtil.applyScreenLock(
                    requireActivity(),
                    getString(R.string.pref_cloud_backup),
                    getString(R.string.enter_system_secret_to_continue),
                    cloudScreenLockLauncher);
            if (!result) {
              askCloudBackupPassphrase();
            }
            return true;
          });
    }

    autoDelDevice = findPreference("autodel_device");
    if (autoDelDevice != null) {
      autoDelDevice.setOnPreferenceChangeListener(new AutodelChangeListener());
    }
  }

  @Override
  public void onCreatePreferences(@Nullable Bundle savedInstanceState, String rootKey) {
    addPreferencesFromResource(R.xml.preferences_chats);
  }

  @Override
  public void onResume() {
    super.onResume();
    ((ApplicationPreferencesActivity) getActivity())
        .getSupportActionBar()
        .setTitle(R.string.pref_chats);

    String value = Integer.toString(dcContext.getConfigInt(DcHelper.CONFIG_MEDIA_QUALITY));
    mediaQuality.setValue(value);
    updateListSummary(mediaQuality, value);

    value = Integer.toString(dcContext.getConfigInt("download_limit"));
    value = alignToMaxEntry(value, autoDownload.getEntryValues());
    autoDownload.setValue(value);
    updateListSummary(autoDownload, value);

    readReceiptsCheckbox.setChecked(0 != dcContext.getConfigInt("mdns_enabled"));

    initAutodelFromCore();
  }

  private void initAutodelFromCore() {
    String value = Integer.toString(dcContext.getConfigInt("delete_device_after"));
    autoDelDevice.setValue(value);
    updateListSummary(autoDelDevice, value);
  }

  // prefixes "Up to ..." to all entry names but the first one.
  private void nicerAutoDownloadNames() {
    CharSequence[] entries = autoDownload.getEntries();
    for (int i = 1 /*skip first*/; i < entries.length; i++) {
      if (entries[i].equals("160 KiB")) {
        entries[i] = getString(R.string.up_to_x_most_worse_quality_images, entries[i]);
      } else if (entries[i].equals("640 KiB")) {
        entries[i] = getString(R.string.up_to_x_most_balanced_quality_images, entries[i]);
      } else {
        entries[i] = getString(R.string.up_to_x, entries[i]);
      }
    }
    autoDownload.setEntries(entries);
  }

  // Assumes `entryValues` are sorted smallest (index 0) to largest (last index)
  // and returns the an item close to `selectedValue`.
  private String alignToMaxEntry(
      @NonNull String selectedValue, @NonNull CharSequence[] entryValues) {
    try {
      int selectedValueInt = Integer.parseInt(selectedValue);
      for (int i = entryValues.length - 1; i >= 1 /*first is returned below*/; i--) {
        int entryValueMin =
            i == 1
                ? (Integer.parseInt(entryValues[i - 1].toString()) + 1)
                : Integer.parseInt(entryValues[i].toString());
        if (selectedValueInt >= entryValueMin) {
          return entryValues[i].toString();
        }
      }
      return entryValues[0].toString();
    } catch (Exception e) {
      return selectedValue;
    }
  }

  public static CharSequence getSummary(Context context) {
    DcContext dcContext = DcHelper.getContext(context);
    final String onRes = context.getString(R.string.on);
    final String offRes = context.getString(R.string.off);
    String readReceiptState = dcContext.getConfigInt("mdns_enabled") != 0 ? onRes : offRes;
    return context.getString(R.string.pref_read_receipts) + " " + readReceiptState;
  }

  private class BlockedContactsClickListener implements Preference.OnPreferenceClickListener {
    @Override
    public boolean onPreferenceClick(@NonNull Preference preference) {
      Intent intent = new Intent(getActivity(), BlockedContactsActivity.class);
      startActivity(intent);
      return true;
    }
  }

  private class ReadReceiptToggleListener implements Preference.OnPreferenceChangeListener {
    @Override
    public boolean onPreferenceChange(@NonNull Preference preference, Object newValue) {
      boolean enabled = (boolean) newValue;
      dcContext.setConfigInt("mdns_enabled", enabled ? 1 : 0);
      return true;
    }
  }

  private class AutodelChangeListener implements Preference.OnPreferenceChangeListener {
    private final String coreKey = "delete_device_after";

    @Override
    public boolean onPreferenceChange(Preference preference, Object newValue) {
      int timeout = Util.objectToInt(newValue);
      Context context = preference.getContext();
      if (timeout > 0) {
        int delCount = DcHelper.getContext(context).estimateDeletionCount(false, timeout);

        View gl = View.inflate(getActivity(), R.layout.dialog_with_checkbox, null);
        CheckBox confirmCheckbox = gl.findViewById(R.id.dialog_checkbox);
        TextView msg = gl.findViewById(R.id.dialog_message);

        // If we'd use both `setMessage()` and `setView()` on the same AlertDialog, on small screens
        // the
        // "OK" and "Cancel" buttons would not be show. So, put the message into our custom view:
        msg.setText(
            String.format(
                context.getString(R.string.autodel_device_ask),
                delCount,
                getSelectedSummary(preference, newValue)));
        confirmCheckbox.setText(R.string.autodel_confirm);

        new AlertDialog.Builder(context)
            .setTitle(preference.getTitle())
            .setView(gl)
            .setPositiveButton(
                android.R.string.ok,
                (dialog, whichButton) -> {
                  if (confirmCheckbox.isChecked()) {
                    dcContext.setConfigInt(coreKey, timeout);
                    initAutodelFromCore();
                  } else {
                    onPreferenceChange(preference, newValue);
                  }
                })
            .setNegativeButton(
                android.R.string.cancel, (dialog, whichButton) -> initAutodelFromCore())
            .setCancelable(
                true) // Enable the user to quickly cancel if they are intimidated by the warnings
            // :)
            .setOnCancelListener(dialog -> initAutodelFromCore())
            .show();
      } else {
        updateListSummary(preference, newValue);
        dcContext.setConfigInt(coreKey, timeout);
      }
      return true;
    }
  }

  /***********************************************************************************************
   * Backup
   **********************************************************************************************/

  private class BackupListener implements Preference.OnPreferenceClickListener {
    @Override
    public boolean onPreferenceClick(@NonNull Preference preference) {
      boolean result =
          ScreenLockUtil.applyScreenLock(
              requireActivity(),
              getString(R.string.pref_backup),
              getString(R.string.enter_system_secret_to_continue),
              screenLockLauncher);
      if (!result) {
        performBackup();
      }
      return true;
    }
  }

  private void performBackup() {
    Permissions.with(requireActivity())
        .request(
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
            Manifest.permission
                .READ_EXTERNAL_STORAGE) // READ_EXTERNAL_STORAGE required to read folder contents
        // and to generate backup names
        .alwaysGrantOnSdk30()
        .ifNecessary()
        .withPermanentDenialDialog(getString(R.string.perm_explain_access_to_storage_denied))
        .onAllGranted(
            () -> {
              AlertDialog.Builder builder =
                  new AlertDialog.Builder(requireActivity())
                      .setTitle(R.string.pref_backup)
                      .setMessage(R.string.pref_backup_export_explain)
                      .setNeutralButton(android.R.string.cancel, null)
                      .setPositiveButton(
                          R.string.pref_backup_export_this,
                          (dialogInterface, i) -> startImexOne(DcContext.DC_IMEX_EXPORT_BACKUP));
              int[] allAccounts = DcHelper.getAccounts(requireActivity()).getAll();
              if (allAccounts.length > 1) {
                String exportAllString =
                    requireActivity()
                        .getString(R.string.pref_backup_export_all, allAccounts.length);
                builder.setNegativeButton(
                    exportAllString,
                    (dialogInterface, i) -> startImexAll(DcContext.DC_IMEX_EXPORT_BACKUP));
              }
              builder.show();
            })
        .execute();
  }

  /***********************************************************************************************
   * Backup to a storage provider, e.g. Google Drive
   **********************************************************************************************/

  private EditText passphraseInput(int hint) {
    EditText input = new EditText(requireActivity());
    input.setHint(hint);
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    return input;
  }

  private void askCloudBackupPassphrase() {
    EditText passphrase = passphraseInput(R.string.cloud_backup_passphrase);
    EditText repeated = passphraseInput(R.string.cloud_backup_passphrase_repeat);
    LinearLayout layout = new LinearLayout(requireActivity());
    layout.setOrientation(LinearLayout.VERTICAL);
    int padding = ViewUtil.dpToPx(requireActivity(), 20);
    layout.setPadding(padding, 0, padding, 0);
    layout.addView(passphrase);
    layout.addView(repeated);

    AlertDialog dialog =
        new AlertDialog.Builder(requireActivity())
            .setTitle(R.string.pref_cloud_backup)
            .setMessage(getString(R.string.cloud_backup_explain, CloudBackup.MIN_PASSPHRASE_LENGTH))
            .setView(layout)
            .setPositiveButton(R.string.cloud_backup_start, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create();
    dialog.setOnShowListener(
        d ->
            dialog
                .getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    v -> {
                      // the dialog stays open until the passphrase is fine
                      CloudBackup.PassphraseProblem problem =
                          CloudBackup.checkPassphrase(
                              passphrase.getText().toString(), repeated.getText().toString());
                      if (problem == CloudBackup.PassphraseProblem.TOO_SHORT) {
                        passphrase.setError(
                            getString(
                                R.string.cloud_backup_passphrase_too_short,
                                CloudBackup.MIN_PASSPHRASE_LENGTH));
                      } else if (problem == CloudBackup.PassphraseProblem.MISMATCH) {
                        repeated.setError(getString(R.string.cloud_backup_passphrase_mismatch));
                      } else {
                        dialog.dismiss();
                        exportCloudBackup(passphrase.getText().toString());
                      }
                    }));
    dialog.show();
  }

  /** Writes the encrypted backup to the cache and asks where to store it. */
  private void exportCloudBackup(String passphrase) {
    final Context context = requireActivity().getApplicationContext();
    final int accountId = dcContext.getAccountId();
    final Rpc rpc = DcHelper.getRpc(context);
    final ProgressDialog progress = new ProgressDialog(requireActivity());
    progress.setMessage(getString(R.string.one_moment));
    progress.setCancelable(false);
    progress.show();

    Util.runOnAnyBackgroundThread(
        () -> {
          File exported = null;
          String error = null;
          try {
            File dir = CloudBackup.prepareDir(context);
            rpc.exportBackup(accountId, dir.getAbsolutePath(), passphrase);
            exported = CloudBackup.findExported(context);
            if (exported == null) {
              error = "no backup was written";
            }
          } catch (Exception e) {
            Log.w(TAG, "Cannot export the backup", e);
            error = e.getMessage() == null ? e.toString() : e.getMessage();
          }
          final File finalExported = exported;
          final String finalError = error;
          Util.runOnMain(
              () -> {
                progress.dismiss();
                if (!isAdded()) {
                  CloudBackup.clear(context);
                  return;
                }
                if (finalError != null) {
                  CloudBackup.clear(context);
                  showCloudBackupMessage(getString(R.string.error_x, finalError));
                  return;
                }
                Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType(CloudBackup.MIME_TYPE);
                intent.putExtra(Intent.EXTRA_TITLE, finalExported.getName());
                try {
                  cloudSaveLauncher.launch(intent);
                } catch (android.content.ActivityNotFoundException e) {
                  CloudBackup.clear(context);
                  showCloudBackupMessage(getString(R.string.cloud_backup_no_provider));
                }
              });
        });
  }

  /**
   * Copies the exported backup to the place the user picked and removes it from the cache.
   *
   * @param destination null if the user did not pick a place
   */
  private void onCloudBackupDestination(@Nullable Uri destination) {
    final Context context = requireActivity().getApplicationContext();
    final File exported = CloudBackup.findExported(context);
    if (destination == null || exported == null) {
      CloudBackup.clear(context);
      return;
    }
    final ProgressDialog progress = new ProgressDialog(requireActivity());
    progress.setMessage(getString(R.string.one_moment));
    progress.setCancelable(false);
    progress.show();

    Util.runOnAnyBackgroundThread(
        () -> {
          String error = null;
          try (InputStream in = new FileInputStream(exported);
              OutputStream out = context.getContentResolver().openOutputStream(destination)) {
            if (out == null) {
              throw new IOException("the storage cannot be written");
            }
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
              out.write(buffer, 0, read);
            }
            out.flush();
          } catch (Exception e) {
            Log.w(TAG, "Cannot store the backup", e);
            error = e.getMessage() == null ? e.toString() : e.getMessage();
          } finally {
            CloudBackup.clear(context);
          }
          final String finalError = error;
          Util.runOnMain(
              () -> {
                progress.dismiss();
                if (isAdded()) {
                  showCloudBackupMessage(
                      finalError == null
                          ? getString(R.string.cloud_backup_done)
                          : getString(R.string.error_x, finalError));
                }
              });
        });
  }

  private void showCloudBackupMessage(String message) {
    new AlertDialog.Builder(requireActivity())
        .setMessage(message)
        .setPositiveButton(android.R.string.ok, null)
        .show();
  }
}
