package org.thoughtcrime.securesms.keys;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import chat.delta.rpc.Rpc;
import chat.delta.rpc.RpcException;
import com.b44t.messenger.DcContact;
import com.b44t.messenger.DcContext;
import com.google.zxing.client.android.Intents;
import com.google.zxing.integration.android.IntentIntegrator;
import java.text.DateFormat;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.thoughtcrime.securesms.PassphraseRequiredActionBarActivity;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.qr.RegistrationQrActivity;
import org.thoughtcrime.securesms.util.Util;
import org.thoughtcrime.securesms.util.ViewUtil;

/**
 * Proves that the OpenPGP key of the profile belongs to the holder of a Virginia driver's license
 * or ID card: the user scans the PDF417 barcode on the back of the card, which is signed by the
 * Virginia DMV, and the core creates a zero-knowledge proof (a STARK) on the device. The proof
 * reveals the name and the expiration date of the card only; the core sends it to the contacts.
 *
 * <p>The barcode is passed to the core and then forgotten, it is not stored anywhere.
 */
public class LicenseProofActivity extends PassphraseRequiredActionBarActivity {
  private static final String TAG = LicenseProofActivity.class.getSimpleName();

  private DcContext dcContext;
  private TextView statusView;
  private View progressView;
  private Button scanButton;

  private final ActivityResultLauncher<Intent> scanLauncher =
      registerForActivityResult(
          new ActivityResultContracts.StartActivityForResult(),
          result -> {
            Intent data = result.getData();
            if (result.getResultCode() != Activity.RESULT_OK || data == null) {
              // the user left the scanner
              return;
            }
            // scanned codes are returned by the scanner library, pasted ones by the activity
            String barcode = data.getStringExtra(Intents.Scan.RESULT);
            if (barcode == null) {
              barcode = data.getStringExtra(RegistrationQrActivity.QRDATA_EXTRA);
            }
            if (barcode == null || barcode.isEmpty()) {
              showFailure(getString(R.string.license_proof_nothing_scanned));
            } else {
              createProof(barcode);
            }
          });

  @Override
  protected void onCreate(Bundle bundle, boolean ready) {
    setContentView(R.layout.activity_license_proof);
    getSupportActionBar().setDisplayHomeAsUpEnabled(true);
    getSupportActionBar().setTitle(R.string.license_proof_title);
    dcContext = DcHelper.getContext(this);
    // the window is drawn edge-to-edge: keep the content off the bars
    ViewUtil.applyWindowInsets(findViewById(R.id.license_proof_scroll));

    statusView = findViewById(R.id.license_proof_status);
    progressView = findViewById(R.id.license_proof_progress);
    scanButton = findViewById(R.id.license_proof_scan);
    scanButton.setOnClickListener(v -> scan());
    showCurrentProof();
  }

  @Override
  public boolean onOptionsItemSelected(@NonNull MenuItem item) {
    if (item.getItemId() == android.R.id.home) {
      finish();
      return true;
    }
    return super.onOptionsItemSelected(item);
  }

  private void scan() {
    Intent intent =
        new IntentIntegrator(this)
            .setCaptureActivity(RegistrationQrActivity.class)
            .setBeepEnabled(false)
            .createScanIntent();
    // looking for this format only makes it more likely that the dense barcode is read
    intent.putExtra(Intents.Scan.FORMATS, "PDF_417");
    intent.putExtra(RegistrationQrActivity.RAW_SCAN_EXTRA, true);
    intent.putExtra(
        RegistrationQrActivity.TITLE_EXTRA, getString(R.string.license_proof_scan_title));
    intent.putExtra(RegistrationQrActivity.HINT_EXTRA, getString(R.string.license_proof_scan_hint));
    scanLauncher.launch(intent);
  }

  private void setBusy(boolean busy) {
    progressView.setVisibility(busy ? View.VISIBLE : View.GONE);
    scanButton.setEnabled(!busy);
  }

  private void createProof(@NonNull String barcode) {
    Rpc rpc = DcHelper.getRpc(this);
    int accountId = dcContext.getAccountId();
    setBusy(true);
    statusView.setText(R.string.license_proof_creating);
    Toast.makeText(this, R.string.license_proof_scanned, Toast.LENGTH_SHORT).show();
    Util.runOnAnyBackgroundThread(
        () -> {
          List<String> proof = null;
          String error = null;
          try {
            proof = rpc.createIdentityProof(accountId, barcode);
          } catch (RpcException e) {
            // the message does not contain data of the card
            Log.w(TAG, "cannot create identity proof", e);
            error = e.getMessage();
          }
          List<String> finalProof = proof;
          String finalError = error;
          Util.runOnMain(
              () -> {
                if (isFinishing() || isDestroyed()) {
                  return;
                }
                setBusy(false);
                if (finalProof != null && finalProof.size() >= 4) {
                  showProof(finalProof);
                  new AlertDialog.Builder(this)
                      .setTitle(R.string.license_proof_done_title)
                      .setMessage(
                          getString(
                              R.string.license_proof_done,
                              finalProof.get(2),
                              finalProof.get(1),
                              formatDate(finalProof.get(3))))
                      .setPositiveButton(R.string.ok, null)
                      .show();
                } else {
                  showFailure(
                      getString(
                          R.string.license_proof_failed, finalError == null ? "" : finalError));
                }
              });
        });
  }

  /** Tells the user what went wrong, on the screen and in a dialog that cannot be overlooked. */
  private void showFailure(@NonNull String message) {
    statusView.setText(message);
    new AlertDialog.Builder(this)
        .setTitle(R.string.license_proof_failed_title)
        .setMessage(message)
        .setPositiveButton(R.string.ok, null)
        .show();
  }

  private void showCurrentProof() {
    Rpc rpc = DcHelper.getRpc(this);
    int accountId = dcContext.getAccountId();
    statusView.setText(R.string.license_proof_none);
    Util.runOnAnyBackgroundThread(
        () -> {
          List<String> proof = null;
          try {
            proof = rpc.getIdentityProof(accountId, DcContact.DC_CONTACT_ID_SELF);
          } catch (RpcException e) {
            Log.w(TAG, "cannot load identity proof", e);
          }
          List<String> finalProof = proof;
          Util.runOnMain(
              () -> {
                if (!isFinishing() && !isDestroyed() && finalProof != null) {
                  showProof(finalProof);
                }
              });
        });
  }

  /** Shows issuer, family name, given name and expiration date as returned by the core. */
  private void showProof(@NonNull List<String> proof) {
    if (proof.size() < 4) {
      return;
    }
    statusView.setText(
        getString(
            R.string.license_proof_present, proof.get(2), proof.get(1), formatDate(proof.get(3))));
  }

  /** Formats a date given as {@code YYYYMMDD} for the locale of the user. */
  static @NonNull String formatDate(@Nullable String date) {
    if (date == null) {
      return "";
    }
    try {
      SimpleDateFormat parser = new SimpleDateFormat("yyyyMMdd", Locale.US);
      parser.setLenient(false);
      Date parsed = parser.parse(date);
      if (parsed == null) {
        return date;
      }
      return DateFormat.getDateInstance(DateFormat.MEDIUM).format(parsed);
    } catch (ParseException e) {
      return date;
    }
  }
}
