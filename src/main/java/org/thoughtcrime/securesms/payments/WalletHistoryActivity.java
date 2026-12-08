package org.thoughtcrime.securesms.payments;

import android.os.Bundle;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import com.b44t.messenger.DcContext;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.thoughtcrime.securesms.PassphraseRequiredActionBarActivity;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;
import org.thoughtcrime.securesms.payments.solana.SolanaRpc;
import org.thoughtcrime.securesms.util.IntentUtils;
import org.thoughtcrime.securesms.util.Util;
import org.thoughtcrime.securesms.util.ViewUtil;

/** Shows whom money was sent to and whom it was received from, see {@link WalletHistory}. */
public class WalletHistoryActivity extends PassphraseRequiredActionBarActivity {
  private static final String TAG = WalletHistoryActivity.class.getSimpleName();

  private DcContext dcContext;
  private TextView statusView;
  private EntryAdapter adapter;
  private Map<String, String> names = Collections.emptyMap();

  /** Counts loads so that outdated answers of the network are ignored. */
  private int loadGeneration;

  @Override
  protected void onCreate(Bundle bundle, boolean ready) {
    setContentView(R.layout.activity_wallet_history);
    getSupportActionBar().setDisplayHomeAsUpEnabled(true);
    getSupportActionBar().setTitle(R.string.payments_history);
    dcContext = DcHelper.getContext(this);
    ViewUtil.applyWindowInsets(findViewById(R.id.wallet_history_content));

    statusView = findViewById(R.id.wallet_history_status);
    ListView listView = findViewById(R.id.wallet_history_list);
    adapter = new EntryAdapter();
    listView.setAdapter(adapter);
    listView.setOnItemClickListener(
        (parent, view, position, id) -> showDetails(adapter.getItem(position)));
    findViewById(R.id.wallet_history_refresh).setOnClickListener(v -> load());
    load();
  }

  @Override
  public boolean onOptionsItemSelected(MenuItem item) {
    if (item.getItemId() == android.R.id.home) {
      finish();
      return true;
    }
    return false;
  }

  private void load() {
    SolanaKeypair keypair = WalletStore.getKeypair(dcContext);
    if (keypair == null) {
      finish();
      return;
    }
    final int generation = ++loadGeneration;
    final SolanaPublicKey wallet = keypair.getPublicKey();
    final List<SolanaRpc> nodes = WalletStore.getHistoryRpcs(dcContext);
    final File cache = WalletStore.getHistoryCache(getApplicationContext(), dcContext, wallet);
    statusView.setText(R.string.one_moment);

    Util.runOnAnyBackgroundThread(
        () -> {
          List<WalletHistory.Entry> entries = null;
          String error = null;
          Map<String, String> loadedNames = Collections.emptyMap();
          try {
            loadedNames = WalletStore.getContactWalletNames(dcContext);
            entries =
                WalletHistory.load(
                    nodes,
                    wallet,
                    cache,
                    (done, total) ->
                        Util.runOnMain(
                            () -> {
                              if (generation == loadGeneration && !isFinishing()) {
                                statusView.setText(
                                    getString(R.string.payments_history_loading, done, total));
                              }
                            }));
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            error = e.toString();
          } catch (Exception e) {
            Log.w(TAG, "Cannot load the history", e);
            error = TextUtils.isEmpty(e.getMessage()) ? e.toString() : e.getMessage();
          }
          final List<WalletHistory.Entry> finalEntries = entries;
          final String finalError = error;
          final Map<String, String> finalNames = loadedNames;
          Util.runOnMain(
              () -> {
                if (isFinishing() || generation != loadGeneration) {
                  return;
                }
                if (finalEntries == null) {
                  statusView.setText(getString(R.string.payments_history_error, finalError));
                  return;
                }
                names = finalNames;
                adapter.clear();
                adapter.addAll(finalEntries);
                statusView.setText(
                    finalEntries.isEmpty()
                        ? getString(R.string.payments_history_empty)
                        : getString(
                            R.string.payments_history_note,
                            WalletHistory.LIMIT,
                            PaymentFlows.networkName(this, dcContext)));
              });
        });
  }

  /** The name of the contact owning the wallet, or the shortened address. */
  private String nameOf(@NonNull String address) {
    String name = names.get(address);
    if (!TextUtils.isEmpty(name)) {
      return name;
    }
    return address.length() <= 12
        ? address
        : address.substring(0, 5) + "…" + address.substring(address.length() - 5);
  }

  private String titleOf(WalletHistory.Entry entry) {
    if (!entry.movedMoney()) {
      return getString(R.string.payments_history_other);
    }
    if (entry.counterparty == null) {
      return getString(
          entry.isOutgoing() ? R.string.payments_history_sent : R.string.payments_history_received);
    }
    return getString(
        entry.isOutgoing()
            ? R.string.payments_history_sent_to
            : R.string.payments_history_received_from,
        nameOf(entry.counterparty));
  }

  private static String signed(long amount, String formatted) {
    return (amount > 0 ? "+" : "") + formatted;
  }

  /** The amounts the transaction moved, one per line. */
  private String amountsOf(WalletHistory.Entry entry) {
    List<String> lines = new ArrayList<>();
    if (entry.eurc != 0) {
      lines.add(signed(entry.eurc, PaymentFlows.formatAmount(entry.eurc)));
    }
    if (entry.sol != 0) {
      lines.add(signed(entry.sol, PaymentFlows.formatSol(entry.sol)));
    }
    return TextUtils.join("\n", lines);
  }

  private String timeOf(WalletHistory.Entry entry) {
    return entry.time == 0
        ? ""
        : DateUtils.formatDateTime(
            this,
            entry.time * 1000,
            DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_TIME | DateUtils.FORMAT_SHOW_YEAR);
  }

  private void showDetails(WalletHistory.Entry entry) {
    if (entry == null) {
      return;
    }
    StringBuilder text = new StringBuilder(timeOf(entry));
    if (entry.failed) {
      text.append("\n").append(getString(R.string.payments_history_failed));
    }
    String amounts = amountsOf(entry);
    if (!amounts.isEmpty()) {
      text.append("\n\n").append(amounts);
    }
    if (entry.fee > 0) {
      text.append("\n")
          .append(getString(R.string.payments_history_fee, PaymentFlows.formatSol(entry.fee)));
    }
    if (entry.counterparty != null) {
      text.append("\n\n")
          .append(getString(R.string.payments_address))
          .append(":\n")
          .append(entry.counterparty);
    }
    text.append("\n\n").append(getString(R.string.payments_history_transaction)).append(":\n");
    text.append(entry.id);

    AlertDialog.Builder builder =
        new AlertDialog.Builder(this)
            .setTitle(titleOf(entry))
            .setMessage(text)
            .setPositiveButton(R.string.ok, null)
            .setNeutralButton(
                R.string.payments_history_open_explorer,
                (d, w) ->
                    IntentUtils.showInBrowser(
                        this, WalletStore.getExplorerUrl(dcContext, entry.id)));
    if (entry.counterparty != null) {
      builder.setNegativeButton(
          R.string.payments_history_copy_address,
          (d, w) -> {
            Util.writeTextToClipboard(this, entry.counterparty);
            Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show();
          });
    }
    builder.show();
  }

  private class EntryAdapter extends ArrayAdapter<WalletHistory.Entry> {
    EntryAdapter() {
      super(WalletHistoryActivity.this, R.layout.wallet_history_item, new ArrayList<>());
    }

    @Override
    public @NonNull View getView(int position, View convertView, @NonNull ViewGroup parent) {
      View view =
          convertView != null
              ? convertView
              : LayoutInflater.from(getContext())
                  .inflate(R.layout.wallet_history_item, parent, false);
      WalletHistory.Entry entry = getItem(position);
      if (entry == null) {
        return view;
      }
      ((TextView) view.findViewById(R.id.wallet_history_title)).setText(titleOf(entry));

      String subtitle = timeOf(entry);
      if (entry.failed) {
        subtitle += " · " + getString(R.string.payments_history_failed);
      } else if (!entry.movedMoney() && entry.fee > 0) {
        subtitle +=
            " · " + getString(R.string.payments_history_fee, PaymentFlows.formatSol(entry.fee));
      }
      ((TextView) view.findViewById(R.id.wallet_history_subtitle)).setText(subtitle);

      TextView amounts = view.findViewById(R.id.wallet_history_amounts);
      amounts.setText(amountsOf(entry));
      amounts.setTextColor(
          getResources()
              .getColor(
                  entry.isOutgoing() || !entry.movedMoney()
                      ? R.color.wallet_history_out
                      : R.color.wallet_history_in,
                  getTheme()));
      return view;
    }
  }
}
