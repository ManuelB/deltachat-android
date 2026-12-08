package org.thoughtcrime.securesms.payments;

import android.content.Context;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.util.ThemeUtil;

/**
 * Shows a transaction of the wallet as a line of a list, see the layout {@code
 * wallet_history_item}: in the history and in the preview of it on the screen of the wallet.
 */
final class WalletHistoryRow {
  private WalletHistoryRow() {}

  /** The name of the contact owning the wallet, or the shortened address. */
  static @NonNull String nameOf(@NonNull Map<String, String> names, @NonNull String address) {
    String name = names.get(address);
    if (!TextUtils.isEmpty(name)) {
      return name;
    }
    return shortAddress(address);
  }

  /** The start and the end of an address, e.g. "7xKXa…w9fQp". */
  static @NonNull String shortAddress(@NonNull String address) {
    return address.length() <= 12
        ? address
        : address.substring(0, 5) + "…" + address.substring(address.length() - 5);
  }

  static @NonNull String titleOf(
      @NonNull Context context,
      @NonNull WalletHistory.Entry entry,
      @NonNull Map<String, String> names) {
    if (!entry.movedMoney()) {
      return context.getString(R.string.payments_history_other);
    }
    if (entry.counterparty == null) {
      return context.getString(
          entry.isOutgoing() ? R.string.payments_history_sent : R.string.payments_history_received);
    }
    return context.getString(
        entry.isOutgoing()
            ? R.string.payments_history_sent_to
            : R.string.payments_history_received_from,
        nameOf(names, entry.counterparty));
  }

  private static String signed(long amount, String formatted) {
    return (amount > 0 ? "+" : "") + formatted;
  }

  /** The amounts the transaction moved, one per line. */
  static @NonNull String amountsOf(@NonNull WalletHistory.Entry entry) {
    List<String> lines = new ArrayList<>();
    if (entry.eurc != 0) {
      lines.add(signed(entry.eurc, PaymentFlows.formatAmount(entry.eurc)));
    }
    if (entry.sol != 0) {
      lines.add(signed(entry.sol, PaymentFlows.formatSol(entry.sol)));
    }
    return TextUtils.join("\n", lines);
  }

  static @NonNull String timeOf(@NonNull Context context, @NonNull WalletHistory.Entry entry) {
    return entry.time == 0
        ? ""
        : DateUtils.formatDateTime(
            context,
            entry.time * 1000,
            DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_SHOW_YEAR);
  }

  /** Fills a view inflated from {@code wallet_history_item}. */
  static void bind(
      @NonNull Context context,
      @NonNull View view,
      @NonNull WalletHistory.Entry entry,
      @NonNull Map<String, String> names) {
    ((TextView) view.findViewById(R.id.wallet_history_title))
        .setText(titleOf(context, entry, names));

    String subtitle = timeOf(context, entry);
    if (entry.failed) {
      subtitle += " · " + context.getString(R.string.payments_history_failed);
    } else if (!entry.movedMoney() && entry.fee > 0) {
      subtitle +=
          " · "
              + context.getString(R.string.payments_history_fee, PaymentFlows.formatSol(entry.fee));
    }
    ((TextView) view.findViewById(R.id.wallet_history_subtitle)).setText(subtitle);

    boolean incoming = entry.movedMoney() && !entry.isOutgoing();
    TextView amounts = view.findViewById(R.id.wallet_history_amounts);
    amounts.setText(amountsOf(entry));
    amounts.setTextColor(
        context
            .getResources()
            .getColor(
                incoming ? R.color.wallet_history_in : R.color.wallet_history_out,
                context.getTheme()));

    // received money stands out, as in the eid.chat design
    ImageView icon = view.findViewById(R.id.wallet_history_icon);
    icon.setImageResource(incoming ? R.drawable.eid_ic_arrow_in : R.drawable.eid_ic_arrow_out);
    icon.setBackgroundResource(
        incoming ? R.drawable.eid_history_in_bg : R.drawable.eid_history_out_bg);
    icon.setColorFilter(
        ThemeUtil.getThemedColor(
            context, incoming ? R.attr.eid_tint_foreground : R.attr.eid_text_primary));
  }
}
