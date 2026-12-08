package org.thoughtcrime.securesms.agents;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.text.NumberFormat;
import java.util.Locale;

/**
 * Writes the screen of the agent as a program in OpenUI Lang
 * (https://www.openui.com/docs/openui-lang/specification), which the WebView renders with {@code
 * assets/openui/openui.js}. The actions of the program are handled by {@link AgentsActivity}.
 */
public final class AgentProgram {
  /** Custom actions of the program. */
  public static final String ACTION_EDIT = "EditAgent";

  public static final String ACTION_SET_MODE = "SetMode";
  public static final String ACTION_REMOVE = "RemoveAgent";

  /** The texts of the program, so that it can be built without Android. */
  public static final class Texts {
    public String setupTitle = "";
    public String setupText = "";
    public String setupButton = "";
    public String modeActive = "";
    public String modeAsk = "";
    public String modePaused = "";
    public String modeActiveHint = "";
    public String modeAskHint = "";
    public String modePausedHint = "";
    public String spentOfMonth = ""; // %1$s spent, %2$s limit
    public String perPayment = "";
    public String perPaymentHint = "";
    public String perMonth = "";
    public String modeLabel = "";
    public String apply = "";
    public String edit = "";
    public String remove = "";
    public String noteTitle = "";
    public String noteText = "";
  }

  private AgentProgram() {}

  /** A string of OpenUI Lang. */
  static @NonNull String quote(@NonNull String text) {
    StringBuilder out = new StringBuilder("\"");
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '"' || c == '\\') {
        out.append('\\').append(c);
      } else if (c == '\n') {
        out.append("\\n");
      } else if (c < 0x20) {
        out.append(' ');
      } else {
        out.append(c);
      }
    }
    return out.append('"').toString();
  }

  /** An amount in cents as text, e.g. "63,20 €"; whole amounts without cents. */
  public static @NonNull String formatEuro(long cents, @NonNull Locale locale) {
    NumberFormat format = NumberFormat.getNumberInstance(locale);
    boolean whole = cents % 100 == 0;
    format.setMinimumFractionDigits(whole ? 0 : 2);
    format.setMaximumFractionDigits(whole ? 0 : 2);
    return format.format(cents / 100.0) + "\u00a0€";
  }

  /**
   * Reads an amount typed in by the user, with a comma or a point for the cents.
   *
   * @return the amount in cents, -1 if the text is not an amount
   */
  public static long parseEuro(@Nullable String text) {
    if (text == null) {
      return -1;
    }
    String cleaned = text.replace("€", "").trim().replace(',', '.');
    if (!cleaned.matches("[0-9]{1,7}(\\.[0-9]{1,2})?")) {
      return -1;
    }
    return Math.round(Double.parseDouble(cleaned) * 100);
  }

  public static @NonNull String build(
      @Nullable Agent agent, @NonNull Texts t, @NonNull Locale locale) {
    StringBuilder p = new StringBuilder();
    if (agent == null) {
      p.append("root = Stack([setup, note], \"column\", \"l\")\n");
      p.append("setup = Card([Header(")
          .append(quote(t.setupTitle))
          .append(", ")
          .append(quote(t.setupText))
          .append("), Button(")
          .append(quote(t.setupButton))
          .append(", @")
          .append(ACTION_EDIT)
          .append("(), \"ink\")], \"highlight\")\n");
    } else {
      String modeName;
      String modeHint;
      String tag;
      switch (agent.mode) {
        case ACTIVE:
          modeName = t.modeActive;
          modeHint = t.modeActiveHint;
          tag = "primary";
          break;
        case PAUSED:
          modeName = t.modePaused;
          modeHint = t.modePausedHint;
          tag = "neutral";
          break;
        default:
          modeName = t.modeAsk;
          modeHint = t.modeAskHint;
          tag = "highlight";
      }
      // the agent cannot pay yet, so nothing is spent
      String spent =
          String.format(
              locale,
              t.spentOfMonth,
              formatEuro(0, locale),
              formatEuro(agent.limitPerMonth, locale));

      p.append("root = Stack([status, limits, mode, manage, note], \"column\", \"l\")\n");
      p.append("$mode = ").append(quote(agent.mode.id)).append("\n");
      p.append("status = Card([CardHeader(")
          .append(quote(agent.name))
          .append(", ")
          .append(quote(agent.purpose))
          .append(", Tag(")
          .append(quote(modeName))
          .append(", ")
          .append(quote(tag))
          .append(")), Progress(0, ")
          .append(agent.limitPerMonth)
          .append(", ")
          .append(quote(spent))
          .append("), TextContent(")
          .append(quote(modeHint))
          .append(", \"muted\")])\n");
      p.append("limits = Stack([StatCard(")
          .append(quote(t.perPayment))
          .append(", ")
          .append(quote(formatEuro(agent.limitPerPayment, locale)))
          .append(", ")
          .append(quote(t.perPaymentHint))
          .append("), StatCard(")
          .append(quote(t.perMonth))
          .append(", ")
          .append(quote(formatEuro(agent.limitPerMonth, locale)))
          .append(")], \"row\")\n");
      p.append("mode = Card([Select(")
          .append(quote(t.modeLabel))
          .append(", $mode, [{value: \"active\", label: ")
          .append(quote(t.modeActive))
          .append("}, {value: \"ask\", label: ")
          .append(quote(t.modeAsk))
          .append("}, {value: \"paused\", label: ")
          .append(quote(t.modePaused))
          .append("}]), $mode != ")
          .append(quote(agent.mode.id))
          .append(" ? Button(")
          .append(quote(t.apply))
          .append(", @")
          .append(ACTION_SET_MODE)
          .append("($mode)) : null])\n");
      p.append("manage = Buttons([Button(")
          .append(quote(t.edit))
          .append(", @")
          .append(ACTION_EDIT)
          .append("(), \"ink\"), Button(")
          .append(quote(t.remove))
          .append(", @")
          .append(ACTION_REMOVE)
          .append("(), \"secondary\")])\n");
    }
    p.append("note = Callout(\"info\", ")
        .append(quote(t.noteTitle))
        .append(", ")
        .append(quote(t.noteText))
        .append(")\n");
    return p.toString();
  }
}
