package org.thoughtcrime.securesms;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.annotation.NonNull;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.thoughtcrime.securesms.util.DynamicTheme;

/**
 * eid.chat: shows the privacy policy or the terms of service. The texts are the Markdown files in
 * the root of the repository; the build copies them to the assets, see {@code copyLegalTexts} in
 * build.gradle.
 */
public class LegalActivity extends WebViewActivity {
  private static final String TAG = LegalActivity.class.getSimpleName();
  public static final String DOCUMENT_EXTRA = "document";
  public static final String PRIVACY_POLICY = "privacy-policy";
  public static final String TERMS_OF_SERVICE = "terms-of-service";

  /** The address the page is loaded with: links between the two texts are relative to it. */
  private static final String BASE = "https://legal.invalid/";

  public static void show(@NonNull Context context, @NonNull String document) {
    Intent intent = new Intent(context, LegalActivity.class);
    intent.putExtra(DOCUMENT_EXTRA, document);
    context.startActivity(intent);
  }

  @Override
  protected boolean allowInLockedMode() {
    return true; // the texts are linked where a profile is created
  }

  @Override
  protected void onCreate(Bundle state, boolean ready) {
    super.onCreate(state, ready);
    // the page is part of the app: no scripts, nothing from the network
    webView.getSettings().setJavaScriptEnabled(false);
    webView.getSettings().setBlockNetworkLoads(true);
    webView.setWebViewClient(
        new WebViewClient() {
          @Override
          public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            if (url.startsWith(BASE)) {
              String name = url.substring(BASE.length()).replace(".md", "");
              if (PRIVACY_POLICY.equals(name) || TERMS_OF_SERVICE.equals(name)) {
                load(name);
              }
            } else if (url.startsWith("https:") || url.startsWith("mailto:")) {
              openOnlineUrl(url);
            }
            return true; // the page itself never navigates
          }
        });
    String document = getIntent().getStringExtra(DOCUMENT_EXTRA);
    load(TERMS_OF_SERVICE.equals(document) ? TERMS_OF_SERVICE : PRIVACY_POLICY);
  }

  private void load(String document) {
    if (getSupportActionBar() != null) {
      getSupportActionBar()
          .setTitle(
              TERMS_OF_SERVICE.equals(document)
                  ? R.string.eid_terms_of_service
                  : R.string.privacy_policy);
    }
    String markdown;
    try (InputStream in = getAssets().open("legal/" + document + ".md")) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int read;
      while ((read = in.read(buffer)) > 0) {
        out.write(buffer, 0, read);
      }
      markdown = new String(out.toByteArray(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      Log.w(TAG, "Cannot read " + document, e);
      markdown = getString(R.string.error);
    }
    boolean dark = DynamicTheme.isDarkTheme(this);
    String html =
        "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
            + "<style>"
            + "html{color-scheme:"
            + (dark ? "dark" : "light")
            + "}"
            + "body{margin:0;padding:8px 20px 48px;font-family:Roboto,sans-serif;font-size:16px;"
            + "line-height:24px;overflow-wrap:break-word;background:"
            + (dark ? "#0B0914" : "#FFFFFF")
            + ";color:"
            + (dark ? "#FFFFFF" : "#100030")
            + "}"
            + "h1{font-size:24px;line-height:30px;margin:16px 0 8px}"
            + "h2{font-size:18px;line-height:24px;margin:28px 0 8px}"
            + "p{margin:0 0 12px}ul{margin:0 0 12px;padding-left:22px}li{margin:0 0 6px}"
            + "a{color:"
            + (dark ? "#B79CFF" : "#5F29EF")
            + "}"
            + "</style></head><body>"
            + LegalMarkdown.toHtml(markdown)
            + "</body></html>";
    webView.loadDataWithBaseURL(BASE, html, "text/html", "utf-8", null);
    webView.scrollTo(0, 0);
  }
}
