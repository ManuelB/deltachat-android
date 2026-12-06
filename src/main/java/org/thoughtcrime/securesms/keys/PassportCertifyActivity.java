package org.thoughtcrime.securesms.keys;

import android.Manifest;
import android.app.DatePickerDialog;
import android.content.Intent;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.IsoDep;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Base64;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AlertDialog;
import chat.delta.rpc.Rpc;
import chat.delta.rpc.types.PassportAttestation;
import com.b44t.messenger.DcContact;
import com.b44t.messenger.DcContext;
import java.text.DateFormat;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import org.thoughtcrime.securesms.PassphraseRequiredActionBarActivity;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.payments.PaymentIdentityExchange;
import org.thoughtcrime.securesms.permissions.Permissions;
import org.thoughtcrime.securesms.util.Util;
import org.thoughtcrime.securesms.util.ViewUtil;

/**
 * Lets the user certify the profile's OpenPGP key with an electronic passport (ICAO Doc 9303).
 *
 * <p>The chip of the passport is read by NFC; to get access, the document number, the date of birth
 * and the date of expiry printed on the data page are needed. They are taken from the machine
 * readable zone with the camera ({@link PassportMrzScanner}) or entered by hand; as soon as they
 * are known, the user is asked to hold the passport against the phone. From the machine readable
 * zone and the signature of the issuing state, the core creates a "passport attestation": a
 * zero-knowledge proof that discloses only the name, the issuing state and the month of expiry and
 * is bound to the key. Neither what the user entered nor what was read from the chip is stored. See
 * docs/passport-certification.md.
 */
public class PassportCertifyActivity extends PassphraseRequiredActionBarActivity
    implements NfcAdapter.ReaderCallback, PassportMrzScanner.Listener {
  private static final String TAG = PassportCertifyActivity.class.getSimpleName();

  private static final String STATE_DATE_OF_BIRTH = "date_of_birth";
  private static final String STATE_DATE_OF_EXPIRY = "date_of_expiry";
  private static final String STATE_MANUAL_INPUT = "manual_input";

  private enum Step {
    /** Showing the form or the existing attestation. */
    INPUT,
    /** The camera looks for the machine readable zone. */
    SCANNING,
    /** Waiting for a passport in the field. */
    WAITING,
    /** Reading the chip. */
    READING,
    /** The core creates the proof. */
    PROVING
  }

  private DcContext dcContext;
  private Rpc rpc;
  private @Nullable NfcAdapter nfcAdapter;

  private TextView statusView;
  private View inputSection;
  private Button scanButton;
  private Button manualButton;
  private ViewGroup cameraContainer;
  private @Nullable PassportMrzScanner scanner;

  /** Whether the form for entering the data by hand is shown; always if scanning is impossible. */
  private boolean manualInput;

  private EditText documentNumberView;
  private Button dateOfBirthButton;
  private Button dateOfExpiryButton;
  private View progressView;
  private Button cancelButton;
  private Button removeButton;

  /** Dates as {year, month (1-12), day}. */
  private @Nullable int[] dateOfBirth;

  private @Nullable int[] dateOfExpiry;

  private volatile @NonNull Step step = Step.INPUT;
  private volatile @Nullable PassportAccessKey accessKey;
  private @Nullable PassportAttestation attestation;

  @Override
  protected void onCreate(Bundle state, boolean ready) {
    setContentView(R.layout.activity_passport_certify);
    getSupportActionBar().setDisplayHomeAsUpEnabled(true);
    getSupportActionBar().setTitle(R.string.passport_certify_title);
    dcContext = DcHelper.getContext(this);
    rpc = DcHelper.getRpc(this);
    nfcAdapter = NfcAdapter.getDefaultAdapter(this);
    ViewUtil.applyWindowInsets(findViewById(R.id.passport_scroll));
    // the data of the passport shall not end up in screenshots or the list of recent apps
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);

    statusView = findViewById(R.id.passport_status);
    inputSection = findViewById(R.id.passport_input_section);
    scanButton = findViewById(R.id.passport_scan);
    manualButton = findViewById(R.id.passport_manual);
    cameraContainer = findViewById(R.id.passport_camera);
    if (PassportMrzScanner.isAvailable(this)) {
      scanner = new PassportMrzScanner(this, cameraContainer, this);
    } else {
      manualInput = true;
    }
    documentNumberView = findViewById(R.id.passport_document_number);
    dateOfBirthButton = findViewById(R.id.passport_date_of_birth);
    dateOfExpiryButton = findViewById(R.id.passport_date_of_expiry);
    progressView = findViewById(R.id.passport_progress);
    cancelButton = findViewById(R.id.passport_cancel);
    removeButton = findViewById(R.id.passport_remove);

    if (state != null) {
      manualInput = manualInput || state.getBoolean(STATE_MANUAL_INPUT);
      dateOfBirth = state.getIntArray(STATE_DATE_OF_BIRTH);
      dateOfExpiry = state.getIntArray(STATE_DATE_OF_EXPIRY);
    }

    dateOfBirthButton.setOnClickListener(v -> pickDate(true));
    dateOfExpiryButton.setOnClickListener(v -> pickDate(false));
    findViewById(R.id.passport_start).setOnClickListener(v -> start());
    scanButton.setOnClickListener(v -> startScan());
    manualButton.setOnClickListener(
        v -> {
          manualInput = true;
          render();
        });
    cancelButton.setOnClickListener(v -> cancel());
    removeButton.setOnClickListener(v -> confirmRemove());

    loadAttestation();
  }

  @Override
  protected void onSaveInstanceState(@NonNull Bundle outState) {
    super.onSaveInstanceState(outState);
    outState.putBoolean(STATE_MANUAL_INPUT, manualInput);
    outState.putIntArray(STATE_DATE_OF_BIRTH, dateOfBirth);
    outState.putIntArray(STATE_DATE_OF_EXPIRY, dateOfExpiry);
  }

  @Override
  public void onResume() {
    super.onResume();
    if (step == Step.WAITING) {
      enableReader();
    }
  }

  @Override
  public void onPause() {
    super.onPause();
    disableReader();
  }

  @Override
  protected void onDestroy() {
    if (scanner != null) {
      scanner.close();
    }
    super.onDestroy();
  }

  @Override
  public void onRequestPermissionsResult(
      int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    Permissions.onRequestPermissionsResult(this, requestCode, permissions, grantResults);
  }

  @Override
  public boolean onOptionsItemSelected(MenuItem item) {
    if (item.getItemId() == android.R.id.home) {
      finish();
      return true;
    }
    return false;
  }

  // Showing the state

  private void loadAttestation() {
    int accountId = dcContext.getAccountId();
    Util.runOnAnyBackgroundThread(
        () -> {
          PassportAttestation loaded = null;
          try {
            loaded = rpc.getPassportAttestation(accountId, DcContact.DC_CONTACT_ID_SELF);
          } catch (Exception e) {
            Log.w(TAG, "Cannot load passport attestation", e);
          }
          final PassportAttestation result = loaded;
          Util.runOnMain(
              () -> {
                if (isFinishing() || isDestroyed()) {
                  return;
                }
                attestation = result;
                render();
              });
        });
  }

  private void render() {
    Step step = this.step;
    boolean input = step == Step.INPUT;
    boolean scanning = step == Step.SCANNING;
    inputSection.setVisibility(input && manualInput ? View.VISIBLE : View.GONE);
    scanButton.setVisibility(input && scanner != null ? View.VISIBLE : View.GONE);
    manualButton.setVisibility(input && !manualInput ? View.VISIBLE : View.GONE);
    cameraContainer.setVisibility(scanning ? View.VISIBLE : View.GONE);
    progressView.setVisibility(input || scanning ? View.GONE : View.VISIBLE);
    cancelButton.setVisibility(scanning || step == Step.WAITING ? View.VISIBLE : View.GONE);
    removeButton.setVisibility(input && attestation != null ? View.VISIBLE : View.GONE);
    dateOfBirthButton.setText(formatDate(dateOfBirth));
    dateOfExpiryButton.setText(formatDate(dateOfExpiry));

    switch (step) {
      case SCANNING:
        statusView.setText(R.string.passport_certify_scan_hint);
        break;
      case WAITING:
        statusView.setText(R.string.passport_certify_hold);
        break;
      case READING:
        statusView.setText(R.string.passport_certify_reading);
        break;
      case PROVING:
        statusView.setText(R.string.passport_certify_proving);
        break;
      default:
        String text = getString(R.string.passport_certify_intro);
        if (attestation != null) {
          text = describe(attestation) + "\n\n" + getString(R.string.passport_certify_again);
        }
        statusView.setText(text);
        break;
    }
  }

  private @NonNull String describe(@NonNull PassportAttestation attestation) {
    return getString(
        R.string.passport_certify_certified,
        displayName(attestation),
        displayCountry(attestation.country),
        DateFormat.getDateInstance(DateFormat.LONG).format(new Date(attestation.expires * 1000)));
  }

  /** The name as it is written in the machine readable zone, given names first. */
  public static @NonNull String displayName(@NonNull PassportAttestation attestation) {
    String given = attestation.givenNames == null ? "" : attestation.givenNames;
    String surname = attestation.surname == null ? "" : attestation.surname;
    return (given + " " + surname).trim();
  }

  /** The name of the country in the language of the user, with its code. */
  public static @NonNull String displayCountry(@Nullable String country) {
    if (TextUtils.isEmpty(country)) {
      return "?";
    }
    String name = new Locale("", country).getDisplayCountry(Util.getLocale());
    return TextUtils.isEmpty(name) || name.equals(country) ? country : name + " (" + country + ")";
  }

  private @NonNull String formatDate(@Nullable int[] date) {
    if (date == null) {
      return getString(R.string.passport_certify_choose_date);
    }
    Calendar calendar = Calendar.getInstance();
    calendar.clear();
    calendar.set(date[0], date[1] - 1, date[2]);
    return DateFormat.getDateInstance(DateFormat.MEDIUM).format(calendar.getTime());
  }

  // Entering the data

  private void pickDate(boolean birth) {
    Calendar today = Calendar.getInstance();
    int[] date = birth ? dateOfBirth : dateOfExpiry;
    if (date == null) {
      // typical values save scrolling
      int year = today.get(Calendar.YEAR) + (birth ? -30 : 5);
      date = new int[] {year, today.get(Calendar.MONTH) + 1, today.get(Calendar.DAY_OF_MONTH)};
    }
    new DatePickerDialog(
            this,
            (view, year, month, day) -> {
              int[] picked = new int[] {year, month + 1, day};
              if (birth) {
                dateOfBirth = picked;
              } else {
                dateOfExpiry = picked;
              }
              render();
            },
            date[0],
            date[1] - 1,
            date[2])
        .show();
  }

  private void start() {
    int[] birth = dateOfBirth;
    int[] expiry = dateOfExpiry;
    PassportAccessKey key =
        birth == null || expiry == null
            ? null
            : PassportAccessKey.create(
                documentNumberView.getText().toString(),
                PassportAccessKey.formatDate(birth[0], birth[1], birth[2]),
                PassportAccessKey.formatDate(expiry[0], expiry[1], expiry[2]));
    if (key == null) {
      showMessage(R.string.passport_certify_input_invalid);
      return;
    }
    if (!checkNfc()) {
      return;
    }
    waitForPassport(key);
  }

  /** Tells the user if the chip cannot be read with this device at the moment. */
  private boolean checkNfc() {
    if (nfcAdapter == null) {
      showMessage(R.string.passport_certify_no_nfc);
      return false;
    }
    if (!nfcAdapter.isEnabled()) {
      new AlertDialog.Builder(this)
          .setMessage(R.string.passport_certify_nfc_disabled)
          .setPositiveButton(
              R.string.ok,
              (dialog, which) -> {
                try {
                  startActivity(new Intent(Settings.ACTION_NFC_SETTINGS));
                } catch (RuntimeException e) {
                  Log.w(TAG, "Cannot open NFC settings", e);
                }
              })
          .setNegativeButton(R.string.cancel, null)
          .show();
      return false;
    }
    return true;
  }

  /** The data to get access are known: asks for the passport. */
  private void waitForPassport(@NonNull PassportAccessKey key) {
    accessKey = key;
    step = Step.WAITING;
    render();
    enableReader();
  }

  private void cancel() {
    if (step == Step.SCANNING) {
      if (scanner != null) {
        scanner.stop();
      }
      step = Step.INPUT;
      render();
    } else if (step == Step.WAITING) {
      disableReader();
      step = Step.INPUT;
      render();
    }
  }

  // Scanning the machine readable zone

  private void startScan() {
    PassportMrzScanner scanner = this.scanner;
    // without NFC, scanning would be in vain
    if (scanner == null || step != Step.INPUT || !checkNfc()) {
      return;
    }
    Permissions.with(this)
        .request(Manifest.permission.CAMERA)
        .ifNecessary()
        .withPermanentDenialDialog(getString(R.string.perm_explain_access_to_camera_denied))
        .onAllGranted(
            () -> {
              if (step != Step.INPUT || isFinishing() || isDestroyed()) {
                return;
              }
              step = Step.SCANNING;
              render();
              scanner.start();
            })
        .onAnyDenied(
            () -> {
              manualInput = true;
              render();
            })
        .execute();
  }

  @Override
  public void onMrzFound(@NonNull PassportAccessKey key) {
    if (step != Step.SCANNING || isFinishing() || isDestroyed()) {
      return;
    }
    // tells the user that the camera is done without having to look at the screen
    statusView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    waitForPassport(key);
  }

  @Override
  public void onScannerError(@NonNull Exception e) {
    if (isFinishing() || isDestroyed()) {
      return;
    }
    step = Step.INPUT;
    manualInput = true;
    render();
    showMessage(R.string.passport_certify_scan_failed);
  }

  // Reading the passport

  private void enableReader() {
    if (nfcAdapter == null) {
      return;
    }
    Bundle options = new Bundle();
    // the proof takes a while; keep the phone from checking too often whether the chip is there
    options.putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 1000);
    try {
      nfcAdapter.enableReaderMode(
          this,
          this,
          NfcAdapter.FLAG_READER_NFC_A
              | NfcAdapter.FLAG_READER_NFC_B
              | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
          options);
    } catch (RuntimeException e) {
      Log.w(TAG, "Cannot enable NFC reader", e);
    }
  }

  private void disableReader() {
    if (nfcAdapter == null) {
      return;
    }
    try {
      nfcAdapter.disableReaderMode(this);
    } catch (RuntimeException e) {
      Log.w(TAG, "Cannot disable NFC reader", e);
    }
  }

  /** Called on a thread of the NFC service when a chip comes into the field. */
  @Override
  public void onTagDiscovered(Tag tag) {
    PassportAccessKey key = accessKey;
    if (key == null) {
      return;
    }
    synchronized (this) {
      if (step != Step.WAITING) {
        return;
      }
      step = Step.READING;
    }
    Util.runOnMain(this::renderIfAlive);

    IsoDep isoDep = IsoDep.get(tag);
    if (isoDep == null) {
      fail(R.string.passport_certify_not_a_passport, null, true);
      return;
    }
    PassportReader.Files files;
    try {
      files = PassportReader.read(isoDep, key);
    } catch (PassportReader.AccessDeniedException e) {
      Log.w(TAG, "Passport refused the access key");
      fail(R.string.passport_certify_access_denied, null, false);
      return;
    } catch (Exception e) {
      Log.w(TAG, "Cannot read passport", e);
      fail(R.string.passport_certify_read_failed, null, true);
      return;
    }

    step = Step.PROVING;
    Util.runOnMain(
        () -> {
          disableReader();
          renderIfAlive();
        });
    int accountId = dcContext.getAccountId();
    try {
      PassportAttestation created =
          rpc.certifyKeyByPassport(
              accountId,
              Base64.encodeToString(files.dg1, Base64.NO_WRAP),
              Base64.encodeToString(files.sod, Base64.NO_WRAP));
      Util.runOnMain(() -> onCertified(created));
    } catch (Exception e) {
      Log.w(TAG, "Cannot certify key by passport", e);
      fail(
          R.string.passport_certify_failed,
          TextUtils.isEmpty(e.getMessage()) ? e.toString() : e.getMessage(),
          false);
    } finally {
      // do not keep the data of the passport in memory longer than needed
      Arrays.fill(files.dg1, (byte) 0);
      Arrays.fill(files.sod, (byte) 0);
    }
  }

  private void renderIfAlive() {
    if (!isFinishing() && !isDestroyed()) {
      render();
    }
  }

  /**
   * @param retry whether to keep waiting for the passport, e.g. after it was moved away too early
   */
  private void fail(@StringRes int message, @Nullable String detail, boolean retry) {
    Util.runOnMain(
        () -> {
          if (isFinishing() || isDestroyed()) {
            return;
          }
          step = retry ? Step.WAITING : Step.INPUT;
          if (!retry) {
            disableReader();
          }
          render();
          String text = detail == null ? getString(message) : getString(message, detail);
          new AlertDialog.Builder(this)
              .setMessage(text)
              .setPositiveButton(R.string.ok, null)
              .show();
        });
  }

  private void onCertified(@NonNull PassportAttestation created) {
    accessKey = null;
    step = Step.INPUT;
    attestation = created;
    // contacts are told automatically
    PaymentIdentityExchange.setSelfPassport(this, dcContext, created);
    if (isFinishing() || isDestroyed()) {
      return;
    }
    documentNumberView.setText("");
    dateOfBirth = null;
    dateOfExpiry = null;
    render();
    new AlertDialog.Builder(this)
        .setTitle(R.string.passport_certify_title)
        .setMessage(describe(created) + "\n\n" + getString(R.string.passport_certify_done))
        .setPositiveButton(R.string.ok, null)
        .show();
  }

  // Removing the attestation

  private void confirmRemove() {
    new AlertDialog.Builder(this)
        .setMessage(R.string.passport_certify_remove_confirm)
        .setPositiveButton(R.string.passport_certify_remove, (dialog, which) -> remove())
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private void remove() {
    int accountId = dcContext.getAccountId();
    Util.runOnAnyBackgroundThread(
        () -> {
          try {
            rpc.removePassportAttestation(accountId);
            PaymentIdentityExchange.setSelfPassport(this, dcContext, null);
          } catch (Exception e) {
            Log.w(TAG, "Cannot remove passport attestation", e);
          }
          Util.runOnMain(
              () -> {
                if (!isFinishing() && !isDestroyed()) {
                  loadAttestation();
                }
              });
        });
  }

  private void showMessage(@StringRes int message) {
    new AlertDialog.Builder(this).setMessage(message).setPositiveButton(R.string.ok, null).show();
  }
}
