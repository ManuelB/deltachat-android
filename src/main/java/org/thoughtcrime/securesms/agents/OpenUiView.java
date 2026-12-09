package org.thoughtcrime.securesms.agents;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.util.Log;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.json.JSONObject;
import org.thoughtcrime.securesms.util.DynamicTheme;

/**
 * Renders a program in OpenUI Lang (https://www.openui.com/docs/openui-lang/specification) with the
 * interpreter in {@code assets/openui}.
 *
 * <p>The page comes from the assets of the app, cannot load anything from the network and cannot
 * navigate; it only reports which action the user chose.
 */
public class OpenUiView extends WebView {
  private static final String TAG = OpenUiView.class.getSimpleName();
  private static final String PAGE = "file:///android_asset/openui/index.html";
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** Receives the actions of a program, see the action events of OpenUI Lang. */
  public interface Listener {
    /**
     * @param type "continue_conversation", "open_url" or the name of a custom action
     * @param params the parameters of the action
     * @param label the text of the button, may be empty
     * @param id the id of the button: the name of its statement, else its label; may be empty
     */
    void onAction(
        @NonNull String type, @NonNull JsonNode params, @NonNull String label, @NonNull String id);
  }

  private boolean pageReady;
  private long lastTouch;
  private float downX;
  private float downY;

  /** Whether the finger went down on something that scrolls sideways, e.g. a wide table. */
  private volatile boolean touchScrollsSideways;

  private boolean embedded;
  private @Nullable String program;
  private @Nullable Listener listener;

  public OpenUiView(Context context) {
    this(context, null);
  }

  @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
  public OpenUiView(Context context, AttributeSet attrs) {
    super(context, attrs);
    setBackgroundColor(0);
    WebSettings settings = getSettings();
    settings.setJavaScriptEnabled(true);
    // the page is part of the app and must not reach anything else
    settings.setBlockNetworkLoads(true);
    settings.setAllowContentAccess(false);
    settings.setAllowFileAccessFromFileURLs(false);
    settings.setAllowUniversalAccessFromFileURLs(false);
    settings.setSupportMultipleWindows(false);
    setWebViewClient(
        new WebViewClient() {
          @Override
          public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return true; // the page never navigates
          }
        });
    addJavascriptInterface(new Host(), "EidHost");
    loadUrl(PAGE);
  }

  /**
   * Shows the program.
   *
   * @param embedded whether the view is part of something else, e.g. a message: it then has no
   *     background and takes the height of the program
   */
  public void setProgram(@NonNull String program, boolean embedded, @Nullable Listener listener) {
    this.listener = listener;
    this.embedded = embedded;
    if (program.equals(this.program)) {
      return;
    }
    this.program = program;
    show();
  }

  private void show() {
    if (!pageReady || program == null) {
      return;
    }
    evaluateJavascript(
        "showProgram("
            + JSONObject.quote(program)
            + ","
            + DynamicTheme.isDarkTheme(getContext())
            + ","
            + embedded
            + ")",
        null);
  }

  @Override
  public boolean dispatchTouchEvent(MotionEvent event) {
    lastTouch = SystemClock.uptimeMillis();
    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
      touchScrollsSideways = false;
      downX = event.getX();
      downY = event.getY();
    } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE && touchScrollsSideways) {
      // a swipe to the side over a wide table scrolls the table: the list of the chat must not
      // take it for a swipe on the message
      float dx = Math.abs(event.getX() - downX);
      float dy = Math.abs(event.getY() - downY);
      if (dx > dy && dx > ViewConfiguration.get(getContext()).getScaledTouchSlop() / 2f) {
        ViewParent parent = getParent();
        if (parent != null) {
          parent.requestDisallowInterceptTouchEvent(true);
        }
      }
    }
    return super.dispatchTouchEvent(event);
  }

  /**
   * A chat is laid out from its end, so a message that grows pushes its own top away. When the user
   * caused that, e.g. by choosing a tab, what they touched has to stay under the finger.
   */
  private void keepTopInPlace(int grown) {
    if (SystemClock.uptimeMillis() - lastTouch > 2000) {
      return;
    }
    ViewParent parent = getParent();
    while (parent != null && !(parent instanceof RecyclerView)) {
      parent = parent.getParent();
    }
    if (parent == null) {
      return;
    }
    RecyclerView list = (RecyclerView) parent;
    final int topBefore = topIn(list);
    list.post(
        () -> {
          int moved = topIn(list) - topBefore;
          if (moved != 0 && isAttachedToWindow()) {
            list.scrollBy(0, moved);
          }
        });
  }

  private int topIn(RecyclerView list) {
    int[] own = new int[2];
    int[] other = new int[2];
    getLocationOnScreen(own);
    list.getLocationOnScreen(other);
    return own[1] - other[1];
  }

  /** What the page calls. The methods run on a thread of the WebView. */
  private class Host {
    @JavascriptInterface
    public void onReady() {
      post(
          () -> {
            pageReady = true;
            show();
          });
    }

    @JavascriptInterface
    public void onAction(String events) {
      post(
          () -> {
            if (listener == null) {
              return;
            }
            try {
              for (JsonNode event : MAPPER.readTree(events)) {
                listener.onAction(
                    event.path("type").asText(),
                    event.path("params"),
                    event.path("humanFriendlyMessage").asText(""),
                    event.path("id").asText(""));
              }
            } catch (Exception e) {
              Log.w(TAG, "Cannot read the action", e);
            }
          });
    }

    @JavascriptInterface
    public void onTouch(boolean scrollsSideways) {
      touchScrollsSideways = scrollsSideways;
    }

    @JavascriptInterface
    public void onErrors(String errors) {
      if (errors != null && !"[]".equals(errors)) {
        Log.w(TAG, "OpenUI Lang: " + errors);
      }
    }

    /**
     * @param cssHeight the height of the program in pixels of the page
     */
    @JavascriptInterface
    public void onHeight(int cssHeight) {
      post(
          () -> {
            ViewGroup.LayoutParams params = getLayoutParams();
            if (!embedded || params == null || cssHeight <= 0) {
              return;
            }
            int height = (int) Math.ceil(cssHeight * getResources().getDisplayMetrics().density);
            if (params.height != height) {
              int grown = height - params.height;
              params.height = height;
              setLayoutParams(params);
              keepTopInPlace(grown);
            }
          });
    }
  }
}
