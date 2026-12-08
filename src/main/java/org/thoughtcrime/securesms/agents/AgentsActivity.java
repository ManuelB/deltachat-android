package org.thoughtcrime.securesms.agents;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import com.b44t.messenger.DcContact;
import com.b44t.messenger.DcContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Locale;
import org.json.JSONObject;
import org.thoughtcrime.securesms.ApplicationPreferencesActivity;
import org.thoughtcrime.securesms.PassphraseRequiredActionBarActivity;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.components.AvatarView;
import org.thoughtcrime.securesms.components.EidBottomNav;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.mms.GlideApp;
import org.thoughtcrime.securesms.recipients.Recipient;
import org.thoughtcrime.securesms.util.DynamicNoActionBarTheme;
import org.thoughtcrime.securesms.util.DynamicTheme;
import org.thoughtcrime.securesms.util.IntentUtils;
import org.thoughtcrime.securesms.util.ViewUtil;

/**
 * The rules of the one agent of the profile: its limits and its mode. Opened from the chat with the
 * agent, see {@link #openChat}.
 *
 * <p>The agent is drawn by a WebView from a program in OpenUI Lang, see {@link AgentProgram}. The
 * page of the WebView comes from the assets of the app, cannot load anything from the network and
 * only tells the app which action the user chose.
 */
public class AgentsActivity extends PassphraseRequiredActionBarActivity {
  private static final String TAG = AgentsActivity.class.getSimpleName();
  private static final String PAGE = "file:///android_asset/openui/index.html";
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private DcContext dcContext;
  private WebView webView;
  private boolean pageReady;

  /**
   * Opens the chat with the agent. The agent reads the mail of the own address, so this is the chat
   * with oneself.
   */
  public static void openChat(@androidx.annotation.NonNull android.app.Activity activity) {
    DcContext dcContext = DcHelper.getContext(activity);
    int chatId = dcContext.createChatByContactId(DcContact.DC_CONTACT_ID_SELF);
    if (chatId == 0) {
      return;
    }
    Intent intent = new Intent(activity, org.thoughtcrime.securesms.ConversationActivity.class);
    intent.putExtra(org.thoughtcrime.securesms.ConversationActivity.CHAT_ID_EXTRA, chatId);
    activity.startActivity(intent);
  }

  @Override
  protected void onPreCreate() {
    // a main screen of the eid.chat design: a large heading instead of a bar at the top
    dynamicTheme = new DynamicNoActionBarTheme();
    super.onPreCreate();
  }

  @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
  @Override
  protected void onCreate(Bundle bundle, boolean ready) {
    setContentView(R.layout.activity_agents);
    dcContext = DcHelper.getContext(this);
    ViewUtil.applyWindowInsets(findViewById(R.id.agents_content), true, true, true, false);
    EidBottomNav.setup(this, EidBottomNav.Tab.AGENTS);

    String selfName = dcContext.getConfig(DcHelper.CONFIG_DISPLAY_NAME);
    AvatarView selfAvatar = findViewById(R.id.agents_self_avatar);
    selfAvatar.setAvatar(
        GlideApp.with(this),
        new Recipient(
            this,
            dcContext.getContact(DcContact.DC_CONTACT_ID_SELF),
            TextUtils.isEmpty(selfName) ? getString(R.string.unnamed) : selfName),
        false);
    selfAvatar.setAvatarClickListener(
        v -> startActivity(new Intent(this, ApplicationPreferencesActivity.class)));

    webView = findViewById(R.id.agents_web_view);
    webView.setBackgroundColor(0);
    WebSettings settings = webView.getSettings();
    settings.setJavaScriptEnabled(true);
    // the page is part of the app and must not reach anything else
    settings.setBlockNetworkLoads(true);
    settings.setAllowContentAccess(false);
    settings.setAllowFileAccessFromFileURLs(false);
    settings.setAllowUniversalAccessFromFileURLs(false);
    settings.setSupportMultipleWindows(false);
    webView.setWebViewClient(
        new WebViewClient() {
          @Override
          public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return true; // the page never navigates
          }
        });
    webView.addJavascriptInterface(new Host(), "EidHost");
    webView.loadUrl(PAGE);
  }

  @Override
  public void onResume() {
    super.onResume();
    showProgram();
  }

  @Override
  protected void onDestroy() {
    if (webView != null) {
      webView.removeJavascriptInterface("EidHost");
      webView.destroy();
    }
    super.onDestroy();
  }

  /** What the page calls. The methods run on a thread of the WebView. */
  private class Host {
    @JavascriptInterface
    public void onReady() {
      runOnUiThread(
          () -> {
            pageReady = true;
            showProgram();
          });
    }

    @JavascriptInterface
    public void onAction(String events) {
      runOnUiThread(() -> handleEvents(events));
    }

    @JavascriptInterface
    public void onErrors(String errors) {
      if (errors != null && !"[]".equals(errors)) {
        Log.w(TAG, "OpenUI Lang: " + errors);
      }
    }
  }

  private void showProgram() {
    if (!pageReady || isFinishing()) {
      return;
    }
    String program = AgentProgram.build(AgentStore.get(dcContext), texts(), Locale.getDefault());
    webView.evaluateJavascript(
        "showProgram(" + JSONObject.quote(program) + "," + DynamicTheme.isDarkTheme(this) + ")",
        null);
  }

  private AgentProgram.Texts texts() {
    AgentProgram.Texts t = new AgentProgram.Texts();
    t.setupTitle = getString(R.string.eid_agent_setup_title);
    t.setupText = getString(R.string.eid_agent_setup_text);
    t.setupButton = getString(R.string.eid_agent_setup_button);
    t.modeActive = getString(R.string.eid_agent_mode_active);
    t.modeAsk = getString(R.string.eid_agent_mode_ask);
    t.modePaused = getString(R.string.eid_agent_mode_paused);
    t.modeActiveHint = getString(R.string.eid_agent_mode_active_hint);
    t.modeAskHint = getString(R.string.eid_agent_mode_ask_hint);
    t.modePausedHint = getString(R.string.eid_agent_mode_paused_hint);
    t.spentOfMonth = getString(R.string.eid_agent_spent_of_month);
    t.perPayment = getString(R.string.eid_agent_per_payment);
    t.perPaymentHint = getString(R.string.eid_agent_per_payment_hint);
    t.perMonth = getString(R.string.eid_agent_per_month);
    t.modeLabel = getString(R.string.eid_agent_mode_label);
    t.apply = getString(R.string.eid_agent_apply);
    t.edit = getString(R.string.eid_agent_edit);
    t.remove = getString(R.string.eid_agent_remove);
    t.noteTitle = getString(R.string.eid_agent_note_title);
    t.noteText = getString(R.string.eid_agent_note_text);
    return t;
  }

  /** Handles the events of an action of the program, see the action events of OpenUI Lang. */
  private void handleEvents(String json) {
    if (isFinishing()) {
      return;
    }
    try {
      for (JsonNode event : MAPPER.readTree(json)) {
        String type = event.path("type").asText();
        JsonNode params = event.path("params");
        switch (type) {
          case AgentProgram.ACTION_EDIT:
            editAgent();
            break;
          case AgentProgram.ACTION_SET_MODE:
            Agent agent = AgentStore.get(dcContext);
            if (agent != null) {
              AgentStore.set(
                  dcContext, agent.withMode(Agent.Mode.of(params.path("args").path(0).asText())));
              showProgram();
            }
            break;
          case AgentProgram.ACTION_REMOVE:
            confirmRemove();
            break;
          case "open_url":
            confirmOpenUrl(params.path("url").asText());
            break;
          default:
            // e.g. continue_conversation: there is no assistant to talk to
            Log.i(TAG, "Ignoring the action " + type);
        }
      }
    } catch (Exception e) {
      Log.w(TAG, "Cannot read the action", e);
    }
  }

  private void editAgent() {
    Agent agent = AgentStore.get(dcContext);
    View view = View.inflate(this, R.layout.dialog_agent_edit, null);
    EditText name = view.findViewById(R.id.agent_name);
    EditText purpose = view.findViewById(R.id.agent_purpose);
    EditText limitPayment = view.findViewById(R.id.agent_limit_payment);
    EditText limitMonth = view.findViewById(R.id.agent_limit_month);
    name.setText(agent != null ? agent.name : getString(R.string.eid_agent_default_name));
    purpose.setText(agent != null ? agent.purpose : getString(R.string.eid_agent_default_purpose));
    limitPayment.setText(amountForEditing(agent != null ? agent.limitPerPayment : 5000));
    limitMonth.setText(amountForEditing(agent != null ? agent.limitPerMonth : 20000));

    new AlertDialog.Builder(this)
        .setTitle(agent == null ? R.string.eid_agent_setup_button : R.string.eid_agent_edit)
        .setView(view)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(
            R.string.ok,
            (dialog, which) -> {
              String newName = name.getText().toString().trim();
              long perPayment = AgentProgram.parseEuro(limitPayment.getText().toString());
              long perMonth = AgentProgram.parseEuro(limitMonth.getText().toString());
              if (newName.isEmpty() || perPayment < 0 || perMonth < 0 || perPayment > perMonth) {
                Toast.makeText(this, R.string.eid_agent_invalid, Toast.LENGTH_LONG).show();
                return;
              }
              AgentStore.set(
                  dcContext,
                  new Agent(
                      newName,
                      purpose.getText().toString().trim(),
                      // a new agent starts with the careful mode
                      agent != null ? agent.mode : Agent.Mode.ASK_ALWAYS,
                      perPayment,
                      perMonth));
              showProgram();
            })
        .show();
  }

  private static String amountForEditing(long cents) {
    return cents % 100 == 0
        ? String.valueOf(cents / 100)
        : String.format(Locale.ROOT, "%d.%02d", cents / 100, cents % 100);
  }

  private void confirmRemove() {
    new AlertDialog.Builder(this)
        .setMessage(R.string.eid_agent_remove_confirm)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(
            R.string.eid_agent_remove,
            (dialog, which) -> {
              AgentStore.set(dcContext, null);
              showProgram();
            })
        .show();
  }

  /** A program may ask to open an address; the user decides, and only the web is opened. */
  private void confirmOpenUrl(String url) {
    Uri uri = Uri.parse(url);
    if (!"https".equals(uri.getScheme())) {
      return;
    }
    new AlertDialog.Builder(this)
        .setTitle(R.string.eid_agent_open_url)
        .setMessage(url)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.ok, (dialog, which) -> IntentUtils.showInBrowser(this, url))
        .show();
  }
}
