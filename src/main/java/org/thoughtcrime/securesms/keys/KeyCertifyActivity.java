package org.thoughtcrime.securesms.keys;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Browser;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ProgressBar;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import chat.delta.rpc.Rpc;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.WebViewActivity;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.permissions.Permissions;
import org.thoughtcrime.securesms.util.IntentUtils;
import org.thoughtcrime.securesms.util.StreamUtil;
import org.thoughtcrime.securesms.util.Util;

/**
 * Lets the user get the profile's OpenPGP key certified by Governikus using the online
 * identification function of the German ID card, see https://pgp.governikus.de
 *
 * <p>The service is a web form to which the public key has to be uploaded. Therefore, the public
 * key is first exported to the "Downloads" folder; then the form is shown in a WebView, where the
 * exported file can be picked using the system's file chooser.
 *
 * <p>The identification itself is done by the AusweisApp, which is started by an eid:// link. When
 * done, the AusweisApp opens the "refresh address" in the app that started it; this activity is
 * registered for that address in the manifest, so that the result is shown in the same WebView and
 * thereby in the same web session.
 */
public class KeyCertifyActivity extends WebViewActivity {
  private static final String TAG = KeyCertifyActivity.class.getSimpleName();

  private static final String SERVICE_HOST = "pgp.governikus.de";
  private static final String SERVICE_URL = "https://" + SERVICE_HOST + "/?lang=";

  private static final String AUSWEISAPP_PACKAGE = "com.governikus.ausweisapp2";
  private static final String EID_SCHEME = "eid";
  private static final int EID_PORT = 24727;

  private @Nullable ValueCallback<Uri[]> fileChooserCallback;

  private final ActivityResultLauncher<Intent> fileChooserLauncher =
      registerForActivityResult(
          new ActivityResultContracts.StartActivityForResult(),
          result -> {
            ValueCallback<Uri[]> callback = fileChooserCallback;
            fileChooserCallback = null;
            if (callback == null) {
              return;
            }
            Uri[] uris = null;
            Intent data = result.getData();
            if (result.getResultCode() == Activity.RESULT_OK
                && data != null
                && data.getData() != null) {
              uris = new Uri[] {data.getData()};
            }
            // must always be called, otherwise the chooser cannot be opened again
            callback.onReceiveValue(uris);
          });

  @Override
  @SuppressLint("SetJavaScriptEnabled")
  protected void onCreate(Bundle state, boolean ready) {
    super.onCreate(state, ready);
    ActionBar actionBar = getSupportActionBar();
    if (actionBar != null) {
      actionBar.setTitle(R.string.key_certify_title);
    }

    // other WebViews of the app are cut off from the internet by a process-wide fake proxy
    toggleFakeProxy(false);

    WebSettings settings = webView.getSettings();
    settings.setJavaScriptEnabled(true);
    settings.setDomStorageEnabled(true);
    settings.setSupportMultipleWindows(false);
    settings.setAllowFileAccess(false);
    settings.setAllowContentAccess(false);
    // the web session is kept in a cookie
    CookieManager.getInstance().setAcceptCookie(true);

    webView.setWebViewClient(new CertifyWebViewClient());
    webView.setWebChromeClient(new CertifyWebChromeClient());

    getOnBackPressedDispatcher()
        .addCallback(
            this,
            new OnBackPressedCallback(true) {
              @Override
              public void handleOnBackPressed() {
                if (webView.canGoBack()) {
                  webView.goBack();
                } else {
                  setEnabled(false);
                  getOnBackPressedDispatcher().onBackPressed();
                }
              }
            });

    if (state != null && webView.restoreState(state) != null) {
      return;
    }

    String refreshUrl = getRefreshUrl(getIntent());
    if (refreshUrl != null) {
      // started by the AusweisApp after this activity was destroyed in the meantime
      webView.loadUrl(refreshUrl);
    } else {
      exportPublicKeyAndStart();
    }
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    String refreshUrl = getRefreshUrl(intent);
    if (refreshUrl != null && webView != null) {
      webView.loadUrl(refreshUrl);
    }
  }

  @Override
  protected void onSaveInstanceState(@NonNull Bundle outState) {
    super.onSaveInstanceState(outState);
    if (webView != null) {
      webView.saveState(outState);
    }
  }

  @Override
  protected void onDestroy() {
    if (fileChooserCallback != null) {
      fileChooserCallback.onReceiveValue(null);
      fileChooserCallback = null;
    }
    super.onDestroy();
  }

  @Override
  public void onRequestPermissionsResult(
      int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    Permissions.onRequestPermissionsResult(this, requestCode, permissions, grantResults);
  }

  /**
   * This activity is exported to receive the result of the identification; make sure nothing else
   * than the service is loaded that way.
   */
  private static @Nullable String getRefreshUrl(@Nullable Intent intent) {
    if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) {
      return null;
    }
    Uri uri = intent.getData();
    if (uri == null || !isServiceUri(uri)) {
      return null;
    }
    return uri.toString();
  }

  private static boolean isServiceUri(@NonNull Uri uri) {
    return "https".equalsIgnoreCase(uri.getScheme())
        && SERVICE_HOST.equalsIgnoreCase(uri.getHost())
        && (uri.getPort() == -1 || uri.getPort() == 443)
        && uri.getUserInfo() == null;
  }

  // export the public key

  private void exportPublicKeyAndStart() {
    Permissions.with(this)
        .request(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        // from Android 10 on, files are added to "Downloads" without permission
        .ifNecessary(Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
        .withPermanentDenialDialog(getString(R.string.perm_explain_access_to_storage_denied))
        .onAllGranted(this::doExportPublicKeyAndStart)
        .onAnyDenied(this::finish)
        .execute();
  }

  private void doExportPublicKeyAndStart() {
    Rpc rpc = DcHelper.getRpc(this);
    int accountId = DcHelper.getContext(this).getAccountId();
    if (TextUtils.isEmpty(DcHelper.getContext(this).getConfig("displayname"))) {
      // Governikus confirms the name; a key without name cannot be certified
      new AlertDialog.Builder(this)
          .setTitle(R.string.key_certify_title)
          .setMessage(R.string.key_certify_name_missing)
          .setCancelable(false)
          .setPositiveButton(R.string.ok, (dialog, which) -> finish())
          .show();
      return;
    }
    Util.runOnAnyBackgroundThread(
        () -> {
          String fileName = null;
          String userId = null;
          long expires = 0;
          String error = null;
          try {
            // the key gets the name and the address of the profile and is valid for 5 years
            java.util.List<String> prepared = rpc.prepareSelfKeyForCertification(accountId);
            userId = prepared.get(0);
            expires = Long.parseLong(prepared.get(1));
            fileName = exportPublicKey(rpc, accountId);
          } catch (Exception e) {
            Log.w(TAG, "Cannot export public key", e);
            error = TextUtils.isEmpty(e.getMessage()) ? e.toString() : e.getMessage();
          }
          final String finalFileName = fileName;
          final String finalUserId = userId;
          final long finalExpires = expires;
          final String finalError = error;
          Util.runOnMain(
              () -> onPublicKeyExported(finalFileName, finalUserId, finalExpires, finalError));
        });
  }

  private void onPublicKeyExported(
      @Nullable String fileName, @Nullable String userId, long expires, @Nullable String error) {
    if (isFinishing() || isDestroyed() || webView == null) {
      return;
    }
    if (fileName == null) {
      new AlertDialog.Builder(this)
          .setMessage(getString(R.string.error_x, error))
          .setCancelable(false)
          .setPositiveButton(R.string.ok, (dialog, which) -> finish())
          .show();
      return;
    }
    new AlertDialog.Builder(this)
        .setTitle(R.string.key_certify_title)
        .setMessage(
            getString(
                R.string.key_certify_exported,
                fileName,
                userId,
                java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG)
                    .format(new java.util.Date(expires * 1000))))
        .setCancelable(false)
        .setPositiveButton(R.string.ok, (dialog, which) -> webView.loadUrl(getServiceUrl()))
        .setNegativeButton(R.string.cancel, (dialog, which) -> finish())
        .show();
  }

  private static @NonNull String getServiceUrl() {
    // the service is available in German and English
    boolean german = "de".equals(Util.getLocale().getLanguage());
    return SERVICE_URL + (german ? "DE" : "EN");
  }

  /**
   * Writes the public key of the profile to the "Downloads" folder.
   *
   * @return the name of the written file
   */
  private @NonNull String exportPublicKey(@NonNull Rpc rpc, int accountId) throws Exception {
    // the core can only export public and private key together to a directory;
    // let it use a private directory that is removed at once and copy the public key only.
    File dir = new File(getCacheDir(), "key-export-" + System.nanoTime());
    try {
      if (!dir.mkdirs()) {
        throw new IOException("Cannot create " + dir);
      }
      rpc.exportSelfKeys(accountId, dir.getAbsolutePath(), null);

      File publicKey = null;
      File[] files = dir.listFiles();
      if (files != null) {
        for (File file : files) {
          String name = file.getName();
          if (name.startsWith("public-key-") && name.endsWith(".asc")) {
            // the key in use is marked as "default"
            if (publicKey == null || name.contains("-default-")) {
              publicKey = file;
            }
          }
        }
      }
      if (publicKey == null) {
        throw new IOException("No public key exported");
      }

      saveToDownloads(publicKey);
      return publicKey.getName();
    } finally {
      File[] files = dir.listFiles();
      if (files != null) {
        for (File file : files) {
          if (!file.delete()) {
            Log.e(TAG, "Cannot delete temporary key file");
          }
        }
      }
      dir.delete();
    }
  }

  private void saveToDownloads(@NonNull File source) throws IOException {
    String name = source.getName();

    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
      File downloads =
          Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
      if (!downloads.exists() && !downloads.mkdirs()) {
        throw new IOException("Cannot create " + downloads);
      }
      try (InputStream in = new FileInputStream(source);
          OutputStream out = new FileOutputStream(new File(downloads, name))) {
        StreamUtil.copy(in, out);
      }
      return;
    }

    ContentResolver resolver = getContentResolver();
    Uri collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);

    // replace the file of a previous export instead of piling up "name (1).asc", "name (2).asc" ...
    try {
      resolver.delete(collection, MediaStore.MediaColumns.DISPLAY_NAME + "=?", new String[] {name});
    } catch (RuntimeException e) {
      Log.w(TAG, "Cannot remove previously exported key", e);
    }

    ContentValues values = new ContentValues();
    values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
    // no MIME_TYPE on purpose: with "application/pgp-keys", MediaStore appends ".key" to the name
    values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
    values.put(MediaStore.MediaColumns.IS_PENDING, 1);
    Uri uri = resolver.insert(collection, values);
    if (uri == null) {
      throw new IOException("Cannot create file in Downloads");
    }
    try {
      try (InputStream in = new FileInputStream(source);
          OutputStream out = resolver.openOutputStream(uri)) {
        if (out == null) {
          throw new IOException("Cannot write file in Downloads");
        }
        StreamUtil.copy(in, out);
      }
      values.clear();
      values.put(MediaStore.MediaColumns.IS_PENDING, 0);
      resolver.update(uri, values, null, null);
    } catch (IOException | RuntimeException e) {
      resolver.delete(uri, null, null);
      throw e;
    }
  }

  // identification using the AusweisApp

  private void startAusweisApp(@NonNull Uri uri) {
    Intent intent = new Intent(Intent.ACTION_VIEW, uri);
    // tells the AusweisApp where to open the result,
    // without it would end up in the default browser that does not know the web session
    intent.putExtra(Browser.EXTRA_APPLICATION_ID, getPackageName());
    try {
      startActivity(intent);
    } catch (ActivityNotFoundException e) {
      new AlertDialog.Builder(this)
          .setMessage(R.string.key_certify_ausweisapp_missing)
          .setPositiveButton(
              R.string.ok,
              (dialog, which) -> {
                try {
                  startActivity(
                      new Intent(
                          Intent.ACTION_VIEW,
                          Uri.parse("market://details?id=" + AUSWEISAPP_PACKAGE)));
                } catch (ActivityNotFoundException e2) {
                  IntentUtils.showInBrowser(
                      this, "https://www.ausweisapp.bund.de/en/mobile-devices");
                }
              })
          .setNegativeButton(R.string.cancel, null)
          .show();
    }
  }

  private static boolean isEidClientUri(@NonNull Uri uri) {
    String host = uri.getHost();
    return uri.getPort() == EID_PORT && ("127.0.0.1".equals(host) || "localhost".equals(host));
  }

  private class CertifyWebViewClient extends WebViewClient {
    @Override
    public boolean shouldOverrideUrlLoading(WebView view, String url) {
      if (url == null) {
        return true;
      }
      Uri uri = Uri.parse(url);
      String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
      switch (scheme) {
        case EID_SCHEME:
          startAusweisApp(uri);
          return true;

        case "http":
        case "https":
          if (isEidClientUri(uri)) {
            // desktop-style activation; on Android, the AusweisApp is started by eid:// only
            startAusweisApp(uri.buildUpon().scheme(EID_SCHEME).build());
            return true;
          } else if (isServiceUri(uri)) {
            return false; // load in the WebView
          }
          // everything else (documentation, legal notices ...) is not part of the service
          IntentUtils.showInBrowser(KeyCertifyActivity.this, url);
          return true;

        case "mailto":
        case "tel":
          try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
          } catch (ActivityNotFoundException e) {
            Log.w(TAG, "No app for " + scheme);
          }
          return true;

        default:
          return true;
      }
    }
  }

  private class CertifyWebChromeClient extends WebChromeClient {
    @Override
    public void onProgressChanged(WebView view, int newProgress) {
      ProgressBar progressBar = findViewById(R.id.webxdc_loading_progress);
      if (progressBar != null) {
        progressBar.setVisibility(newProgress < 100 ? View.VISIBLE : View.GONE);
      }
    }

    @Override
    public boolean onShowFileChooser(
        WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
      if (fileChooserCallback != null) {
        fileChooserCallback.onReceiveValue(null);
      }
      fileChooserCallback = callback;

      Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
      intent.addCategory(Intent.CATEGORY_OPENABLE);
      // key files have no reliable MIME type
      intent.setType("*/*");
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        // open the chooser in "Downloads", where the public key was exported to
        intent.putExtra(
            DocumentsContract.EXTRA_INITIAL_URI,
            DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents",
                "primary:" + Environment.DIRECTORY_DOWNLOADS));
      }
      try {
        fileChooserLauncher.launch(intent);
      } catch (ActivityNotFoundException e) {
        fileChooserCallback = null;
        return false;
      }
      return true;
    }
  }
}
