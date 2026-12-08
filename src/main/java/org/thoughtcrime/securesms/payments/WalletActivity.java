package org.thoughtcrime.securesms.payments;

import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import chat.delta.rpc.Rpc;
import com.b44t.messenger.DcContact;
import com.b44t.messenger.DcContext;
import org.thoughtcrime.securesms.ApplicationPreferencesActivity;
import org.thoughtcrime.securesms.PassphraseRequiredActionBarActivity;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.components.AvatarView;
import org.thoughtcrime.securesms.components.EidBottomNav;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.keys.IdentityActivity;
import org.thoughtcrime.securesms.keys.KeyCertifyActivity;
import org.thoughtcrime.securesms.keys.PassportCertifyActivity;
import org.thoughtcrime.securesms.mms.GlideApp;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;
import org.thoughtcrime.securesms.payments.solana.SolanaRpc;
import org.thoughtcrime.securesms.recipients.Recipient;
import org.thoughtcrime.securesms.util.DynamicNoActionBarTheme;
import org.thoughtcrime.securesms.util.Util;

/**
 * Manages the Solana wallet of the profile: creating it, showing address and balances, choosing the
 * network, saving the secret key and claiming money that was sent to the OpenPGP key.
 */
public class WalletActivity extends PassphraseRequiredActionBarActivity {
  private static final String TAG = WalletActivity.class.getSimpleName();

  private DcContext dcContext;
  private TextView statusView;
  private TextView addressView;
  private TextView balanceView;
  private TextView balanceDetailsView;
  private TextView networkView;
  private TextView claimView;
  private View walletSection;
  private View createSection;
  private Button certifyButton;
  private Button certifyPassportButton;
  private Button claimButton;

  /** Counts refreshes so that outdated answers of the network are ignored. */
  private int refreshGeneration;

  /** Whether the QR code being scanned is the address of a recipient, not a wallet to import. */
  private boolean scanForRecipient;

  /** The amount typed in before the scanner or the list of contacts was opened. */
  private String pendingSolAmount = "";

  @Override
  protected void onCreate(Bundle bundle, boolean ready) {
    setContentView(R.layout.activity_wallet);
    dcContext = DcHelper.getContext(this);
    EidBottomNav.setup(this, EidBottomNav.Tab.PAYMENTS);
    balanceDetailsView = findViewById(R.id.wallet_balance_details);
    findViewById(R.id.wallet_identity)
        .setOnClickListener(v -> startActivity(new Intent(this, IdentityActivity.class)));
    AvatarView selfAvatar = findViewById(R.id.wallet_self_avatar);
    String selfName = dcContext.getConfig(DcHelper.CONFIG_DISPLAY_NAME);
    selfAvatar.setAvatar(
        GlideApp.with(this),
        new Recipient(
            this,
            dcContext.getContact(DcContact.DC_CONTACT_ID_SELF),
            android.text.TextUtils.isEmpty(selfName) ? getString(R.string.unnamed) : selfName),
        false);
    selfAvatar.setAvatarClickListener(
        v -> startActivity(new Intent(this, ApplicationPreferencesActivity.class)));
    // the window is drawn edge-to-edge: keep the content off the bars
    org.thoughtcrime.securesms.util.ViewUtil.applyWindowInsets(findViewById(R.id.wallet_scroll));

    statusView = findViewById(R.id.wallet_status);
    addressView = findViewById(R.id.wallet_address);
    balanceView = findViewById(R.id.wallet_balance);
    networkView = findViewById(R.id.wallet_network);
    claimView = findViewById(R.id.wallet_claim_info);
    walletSection = findViewById(R.id.wallet_section);
    createSection = findViewById(R.id.wallet_create_section);
    certifyButton = findViewById(R.id.wallet_certify);
    certifyPassportButton = findViewById(R.id.wallet_certify_passport);
    claimButton = findViewById(R.id.wallet_claim);

    certifyButton.setOnClickListener(
        v -> startActivity(new Intent(this, KeyCertifyActivity.class)));
    certifyPassportButton.setOnClickListener(
        v -> startActivity(new Intent(this, PassportCertifyActivity.class)));
    findViewById(R.id.wallet_create_new).setOnClickListener(v -> createNewWallet());
    findViewById(R.id.wallet_create_from_key).setOnClickListener(v -> confirmWalletFromKey());
    findViewById(R.id.wallet_import).setOnClickListener(v -> askImport());
    findViewById(R.id.wallet_copy_address).setOnClickListener(v -> copyAddress());
    findViewById(R.id.wallet_refresh).setOnClickListener(v -> refreshBalances());
    findViewById(R.id.wallet_change_network).setOnClickListener(v -> chooseNetwork());
    findViewById(R.id.wallet_show_secret).setOnClickListener(v -> confirmShowSecret());
    findViewById(R.id.wallet_remove).setOnClickListener(v -> confirmRemove());
    claimButton.setOnClickListener(v -> claimFromOpenPgpKey());
    findViewById(R.id.wallet_send_sol).setOnClickListener(v -> askSendSol("", ""));
    findViewById(R.id.wallet_receive).setOnClickListener(v -> showReceive());
    findViewById(R.id.wallet_history)
        .setOnClickListener(v -> startActivity(new Intent(this, WalletHistoryActivity.class)));
  }

  @Override
  protected void onPreCreate() {
    // a main screen of the eid.chat design: a large heading instead of a bar at the top
    dynamicTheme = new DynamicNoActionBarTheme();
    super.onPreCreate();
  }

  @Override
  public void onResume() {
    super.onResume();
    render();
  }

  @Override
  public boolean onOptionsItemSelected(MenuItem item) {
    if (item.getItemId() == android.R.id.home) {
      finish();
      return true;
    }
    return false;
  }

  private void render() {
    boolean certified = PaymentAccess.isSelfCertified(dcContext);
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);

    // the line about the identity leads to all the ways to verify it
    certifyButton.setVisibility(View.GONE);
    certifyPassportButton.setVisibility(View.GONE);
    // A wallet does not need a certified key; without one, contacts are warned before paying.
    createSection.setVisibility(wallet == null ? View.VISIBLE : View.GONE);
    int walletVisibility = wallet != null ? View.VISIBLE : View.GONE;
    walletSection.setVisibility(walletVisibility);
    findViewById(R.id.wallet_actions).setVisibility(walletVisibility);
    findViewById(R.id.wallet_manage_rows).setVisibility(walletVisibility);
    findViewById(R.id.wallet_history_section).setVisibility(walletVisibility);
    addressView.setVisibility(walletVisibility);
    claimView.setVisibility(View.GONE);
    claimButton.setVisibility(View.GONE);

    // whether contacts know who they pay
    ((TextView) findViewById(R.id.wallet_identity_title))
        .setText(certified ? R.string.eid_identified_title : R.string.eid_not_identified_title);
    ((TextView) findViewById(R.id.wallet_identity_summary))
        .setText(certified ? R.string.eid_identified_summary : R.string.eid_not_identified_summary);
    android.widget.ImageView identityIcon = findViewById(R.id.wallet_identity_icon);
    identityIcon.setBackgroundResource(
        certified ? R.drawable.eid_dot_primary : R.drawable.eid_circle_outline_bg);
    identityIcon.setImageResource(certified ? R.drawable.eid_ic_check : R.drawable.eid_ic_plus);
    identityIcon.setColorFilter(
        certified
            ? android.graphics.Color.WHITE
            : org.thoughtcrime.securesms.util.ThemeUtil.getThemedColor(
                this, R.attr.eid_accent_text));

    String status = "";
    if (wallet != null) {
      status =
          getString(
              WalletStore.isFromOpenPgpKey(dcContext)
                  ? R.string.payments_wallet_from_key
                  : R.string.payments_wallet_own_key);
    }
    if (!certified) {
      status += (status.isEmpty() ? "" : "\n\n") + getString(R.string.payments_self_not_certified);
    }
    statusView.setText(status);
    statusView.setVisibility(status.isEmpty() ? View.GONE : View.VISIBLE);
    // contacts waiting for the wallet or knowing another one are told automatically
    PaymentIdentityExchange.onSelfStateMaybeChanged(this, dcContext.getAccountId());
    networkView.setText(
        getString(
            R.string.payments_network_x,
            PaymentFlows.networkName(this, dcContext),
            WalletStore.getRpcUrl(dcContext)));
    if (wallet != null) {
      String address = wallet.getPublicKey().toBase58();
      addressView.setText(address);
      ((TextView) findViewById(R.id.wallet_address_short))
          .setText(WalletHistoryRow.shortAddress(address));
      ((TextView) findViewById(R.id.wallet_network_chip))
          .setText(
              WalletStore.getNetwork(dcContext) == WalletStore.Network.MAINNET
                  ? "Solana Mainnet"
                  : "Solana Devnet");
      renderHistoryPreview(wallet.getPublicKey());
      refreshBalances();
    }
  }

  /**
   * Shows the latest transactions known from the last time the history was opened; loading the
   * history from the network takes too long for this screen.
   */
  private void renderHistoryPreview(SolanaPublicKey wallet) {
    android.view.ViewGroup preview = findViewById(R.id.wallet_history_preview);
    preview.removeAllViews();
    java.util.List<WalletHistory.Entry> entries =
        WalletHistory.cached(
            WalletStore.getHistoryCache(getApplicationContext(), dcContext, wallet));
    java.util.Map<String, String> names =
        entries.isEmpty()
            ? java.util.Collections.emptyMap()
            : WalletStore.getContactWalletNames(dcContext);
    android.view.LayoutInflater inflater = android.view.LayoutInflater.from(this);
    for (int i = 0; i < Math.min(3, entries.size()); i++) {
      View row = inflater.inflate(R.layout.wallet_history_item, preview, false);
      WalletHistoryRow.bind(this, row, entries.get(i), names);
      row.setOnClickListener(v -> startActivity(new Intent(this, WalletHistoryActivity.class)));
      preview.addView(row);
    }
    if (entries.isEmpty()) {
      TextView row = (TextView) inflater.inflate(R.layout.eid_row, preview, false);
      row.setText(R.string.payments_history);
      row.setOnClickListener(v -> startActivity(new Intent(this, WalletHistoryActivity.class)));
      preview.addView(row);
    }
  }

  private void refreshBalances() {
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);
    if (wallet == null) {
      return;
    }
    final int generation = ++refreshGeneration;
    balanceView.setText("…");
    balanceDetailsView.setText(R.string.one_moment);
    SolanaRpc rpc = WalletStore.getRpc(dcContext);
    boolean checkKeyWallet = !WalletStore.isFromOpenPgpKey(dcContext);
    Rpc dcRpc = DcHelper.getRpc(this);
    int accountId = dcContext.getAccountId();

    Util.runOnAnyBackgroundThread(
        () -> {
          // the balance in EURC is the large number of the card, the rest is below it
          String balance;
          String text;
          long claimable = 0;
          try {
            long eurc = rpc.getTokenBalance(wallet.getPublicKey(), Eurc.MINT);
            long lamports = rpc.getBalance(wallet.getPublicKey());
            balance = PaymentFlows.formatAmount(eurc);
            String both =
                getString(R.string.payments_balance_x, balance, PaymentFlows.formatSol(lamports));
            text = both.startsWith(balance) ? both.substring(balance.length()).trim() : both;
            if (lamports < EurcTransfer.FEE_PER_SIGNATURE) {
              text += "\n\n" + getString(R.string.payments_sol_hint);
            }
          } catch (Exception e) {
            Log.w(TAG, "Cannot load balances", e);
            balance = "–";
            text = getString(R.string.payments_network_error, messageOf(e));
          }
          if (checkKeyWallet) {
            try {
              SolanaPublicKey keyWallet =
                  OpenPgpWalletKeys.ownKeypair(getApplicationContext(), dcRpc, accountId)
                      .getPublicKey();
              if (!keyWallet.equals(wallet.getPublicKey())) {
                claimable = rpc.getTokenBalance(keyWallet, Eurc.MINT);
              }
            } catch (Exception e) {
              // e.g. the OpenPGP key is not an Ed25519 key: nothing to claim
              Log.i(TAG, "No wallet for the OpenPGP key: " + e);
            }
          }

          final String finalBalance = balance;
          final String finalText = text;
          final long finalClaimable = claimable;
          Util.runOnMain(
              () -> {
                if (isFinishing() || generation != refreshGeneration) {
                  return;
                }
                balanceView.setText(finalBalance);
                balanceDetailsView.setText(finalText);
                if (finalClaimable > 0) {
                  claimView.setText(
                      getString(
                          R.string.payments_claim_info, PaymentFlows.formatAmount(finalClaimable)));
                  claimView.setVisibility(View.VISIBLE);
                  claimButton.setVisibility(View.VISIBLE);
                } else {
                  claimView.setVisibility(View.GONE);
                  claimButton.setVisibility(View.GONE);
                }
              });
        });
  }

  // Creating

  private void createNewWallet() {
    WalletStore.setKeypair(dcContext, SolanaKeypair.generate(), false);
    render();
    PaymentFlows.showMessage(this, getString(R.string.payments_wallet_created));
  }

  private void confirmWalletFromKey() {
    new AlertDialog.Builder(this)
        .setTitle(R.string.payments_create_from_key)
        .setMessage(R.string.payments_create_from_key_explain)
        .setPositiveButton(R.string.ok, (d, w) -> createWalletFromKey())
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private void createWalletFromKey() {
    Rpc dcRpc = DcHelper.getRpc(this);
    int accountId = dcContext.getAccountId();
    Util.runOnAnyBackgroundThread(
        () -> {
          SolanaKeypair keypair = null;
          String error = null;
          try {
            keypair = OpenPgpWalletKeys.ownKeypair(getApplicationContext(), dcRpc, accountId);
          } catch (OpenPgpEd25519.UnsupportedKeyException e) {
            error = getString(R.string.payments_key_not_ed25519);
          } catch (Exception e) {
            Log.w(TAG, "Cannot use the OpenPGP key", e);
            error = getString(R.string.error_x, messageOf(e));
          }
          final SolanaKeypair finalKeypair = keypair;
          final String finalError = error;
          Util.runOnMain(
              () -> {
                if (isFinishing()) {
                  return;
                }
                if (finalKeypair == null) {
                  PaymentFlows.showMessage(this, finalError);
                } else {
                  WalletStore.setKeypair(dcContext, finalKeypair, true);
                  render();
                }
              });
        });
  }

  // Importing

  private void askImport() {
    EditText input = new EditText(this);
    input.setInputType(
        InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
    input.setMinLines(3);
    input.setHint(R.string.payments_import_hint);
    // the keyboard must not learn the key
    input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(R.string.payments_import)
            .setMessage(R.string.payments_import_explain)
            .setView(input)
            .setPositiveButton(
                R.string.ok,
                (d, w) -> {
                  String text = input.getText().toString();
                  input.setText("");
                  importFrom(text);
                })
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.qrscan_title, (d, w) -> scanImportQr())
            .create();
    // no screenshots and no preview in the list of recent apps while the key is visible
    if (dialog.getWindow() != null) {
      dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
    }
    dialog.show();
  }

  private void scanImportQr() {
    scanForRecipient = false;
    new com.google.zxing.integration.android.IntentIntegrator(this)
        .setCaptureActivity(org.thoughtcrime.securesms.qr.QrActivity.class)
        .addExtra(org.thoughtcrime.securesms.qr.QrActivity.EXTRA_SCAN_RELAY, true)
        .addExtra(
            org.thoughtcrime.securesms.qr.QrActivity.EXTRA_SCAN_TITLE, R.string.payments_import)
        .initiateScan();
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    if (resultCode == RESULT_OK
        && requestCode == com.google.zxing.integration.android.IntentIntegrator.REQUEST_CODE) {
      com.google.zxing.integration.android.IntentResult result =
          com.google.zxing.integration.android.IntentIntegrator.parseActivityResult(
              resultCode, data);
      if (result != null && result.getContents() != null) {
        if (scanForRecipient) {
          askSendSol(result.getContents().trim(), pendingSolAmount);
        } else {
          importFrom(result.getContents());
        }
      }
    }
  }

  /**
   * @param text secret key or recovery phrase as typed in, or the content of a scanned QR code
   */
  private void importFrom(String text) {
    Util.runOnAnyBackgroundThread(
        () -> {
          java.util.List<WalletImport.Candidate> candidates = null;
          try {
            candidates = WalletImport.parse(WalletImport.textOfQr(text));
          } catch (IllegalArgumentException e) {
            // never log the reason: it may contain parts of the key
          }
          final java.util.List<WalletImport.Candidate> finalCandidates = candidates;
          Util.runOnMain(
              () -> {
                if (isFinishing()) {
                  return;
                }
                if (finalCandidates == null) {
                  PaymentFlows.showMessage(this, getString(R.string.payments_import_invalid));
                } else if (finalCandidates.size() == 1) {
                  confirmImport(finalCandidates.get(0).keypair);
                } else {
                  chooseImport(finalCandidates);
                }
              });
        });
  }

  /** A recovery phrase stands for several wallets: let the user pick the one they know. */
  private void chooseImport(java.util.List<WalletImport.Candidate> candidates) {
    CharSequence[] items = new CharSequence[candidates.size()];
    for (int i = 0; i < items.length; i++) {
      items[i] = candidates.get(i).keypair.getPublicKey().toBase58();
    }
    new AlertDialog.Builder(this)
        .setTitle(R.string.payments_import_choose)
        .setItems(items, (d, which) -> confirmImport(candidates.get(which).keypair))
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private void confirmImport(SolanaKeypair keypair) {
    new AlertDialog.Builder(this)
        .setTitle(R.string.payments_import)
        .setMessage(getString(R.string.payments_import_confirm, keypair.getPublicKey().toBase58()))
        .setPositiveButton(
            R.string.payments_import_now,
            (d, w) -> {
              WalletStore.setKeypair(dcContext, keypair, false);
              render();
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  // Using

  private void copyAddress() {
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);
    if (wallet != null) {
      Util.writeTextToClipboard(this, wallet.getPublicKey().toBase58());
      Toast.makeText(this, R.string.copied_to_clipboard, Toast.LENGTH_SHORT).show();
    }
  }

  private void chooseNetwork() {
    WalletStore.Network current = WalletStore.getNetwork(dcContext);
    CharSequence[] items = {
      getString(R.string.payments_network_mainnet),
      getString(R.string.payments_network_devnet),
      getString(R.string.payments_custom_node)
    };
    new AlertDialog.Builder(this)
        .setTitle(R.string.payments_change_network)
        .setItems(
            items,
            (d, which) -> {
              if (which == 0 && current != WalletStore.Network.MAINNET) {
                confirmMainnet();
              } else if (which == 1 && current != WalletStore.Network.DEVNET) {
                WalletStore.setNetwork(dcContext, WalletStore.Network.DEVNET);
                render();
              } else if (which == 2) {
                askCustomNode();
              }
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private void confirmMainnet() {
    new AlertDialog.Builder(this)
        .setTitle(R.string.payments_network_mainnet)
        .setMessage(R.string.payments_mainnet_warning)
        .setPositiveButton(
            R.string.ok,
            (d, w) -> {
              WalletStore.setNetwork(dcContext, WalletStore.Network.MAINNET);
              render();
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private void askCustomNode() {
    EditText input = new EditText(this);
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    input.setHint(WalletStore.getNetwork(dcContext).defaultRpcUrl);
    input.setText(WalletStore.getCustomRpcUrl(dcContext));
    new AlertDialog.Builder(this)
        .setTitle(R.string.payments_custom_node)
        .setMessage(
            getString(
                R.string.payments_custom_node_explain, PaymentFlows.networkName(this, dcContext)))
        .setView(input)
        .setPositiveButton(
            R.string.ok,
            (d, w) -> {
              String url = input.getText().toString().trim();
              if (!url.isEmpty() && !url.startsWith("https://")) {
                PaymentFlows.showMessage(this, getString(R.string.payments_custom_node_invalid));
                return;
              }
              WalletStore.setCustomRpcUrl(dcContext, url);
              render();
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private void confirmShowSecret() {
    new AlertDialog.Builder(this)
        .setTitle(R.string.payments_show_secret)
        .setMessage(R.string.payments_show_secret_warning)
        .setPositiveButton(R.string.payments_show_secret, (d, w) -> showSecret())
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private void showSecret() {
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);
    if (wallet == null) {
      return;
    }
    TextView view = new TextView(this);
    int padding = org.thoughtcrime.securesms.util.ViewUtil.dpToPx(this, 20);
    view.setPadding(padding, padding, padding, 0);
    view.setTextIsSelectable(true);
    view.setText(wallet.toSecretKeyBase58());
    new AlertDialog.Builder(this)
        .setTitle(R.string.payments_show_secret)
        .setView(view)
        .setPositiveButton(R.string.ok, null)
        .show();
  }

  private void confirmRemove() {
    new AlertDialog.Builder(this)
        .setTitle(R.string.payments_remove_wallet)
        .setMessage(R.string.payments_remove_wallet_warning)
        .setPositiveButton(
            R.string.payments_remove_wallet,
            (d, w) -> {
              WalletStore.removeWallet(dcContext);
              render();
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  // Receiving

  /** Shows the address of the wallet as text and as QR code for the sender to scan. */
  private void showReceive() {
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);
    if (wallet == null) {
      return;
    }
    String address = wallet.getPublicKey().toBase58();
    int padding = org.thoughtcrime.securesms.util.ViewUtil.dpToPx(this, 20);
    android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
    layout.setOrientation(android.widget.LinearLayout.VERTICAL);
    layout.setPadding(padding, padding / 2, padding, 0);

    TextView explain = new TextView(this);
    explain.setText(
        getString(R.string.payments_receive_explain, PaymentFlows.networkName(this, dcContext)));
    layout.addView(explain);

    try {
      int size = org.thoughtcrime.securesms.util.ViewUtil.dpToPx(this, 220);
      android.graphics.Bitmap qr =
          new com.journeyapps.barcodescanner.BarcodeEncoder()
              .encodeBitmap(address, com.google.zxing.BarcodeFormat.QR_CODE, size, size);
      android.widget.ImageView image = new android.widget.ImageView(this);
      image.setImageBitmap(qr);
      image.setPadding(0, padding / 2, 0, padding / 2);
      layout.addView(image);
    } catch (Exception e) {
      Log.w(TAG, "Cannot draw the QR code", e);
    }

    TextView addressView = new TextView(this);
    addressView.setTypeface(android.graphics.Typeface.MONOSPACE);
    addressView.setTextIsSelectable(true);
    addressView.setText(address);
    layout.addView(addressView);

    new AlertDialog.Builder(this)
        .setTitle(R.string.payments_receive)
        .setView(layout)
        .setPositiveButton(R.string.ok, null)
        .setNeutralButton(R.string.menu_copy_to_clipboard, (d, w) -> copyAddress())
        .show();
  }

  // Sending SOL

  /**
   * Asks for the recipient and the amount of a transfer of SOL.
   *
   * @param address the address to start with, e.g. from a scanned QR code
   * @param amount the amount to start with as it was typed in
   */
  private void askSendSol(String address, String amount) {
    if (WalletStore.getKeypair(dcContext) == null || isFinishing()) {
      return;
    }
    int padding = org.thoughtcrime.securesms.util.ViewUtil.dpToPx(this, 20);
    android.widget.LinearLayout layout = new android.widget.LinearLayout(this);
    layout.setOrientation(android.widget.LinearLayout.VERTICAL);
    layout.setPadding(padding, padding / 2, padding, 0);

    EditText addressView = new EditText(this);
    addressView.setHint(R.string.payments_sol_recipient_hint);
    addressView.setInputType(
        InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    addressView.setTypeface(android.graphics.Typeface.MONOSPACE);
    addressView.setTextSize(14);
    addressView.setText(address);
    layout.addView(addressView);

    EditText amountView = new EditText(this);
    amountView.setHint(R.string.payments_sol_amount_hint);
    amountView.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
    // both separators are accepted, whatever the keyboard offers
    amountView.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789.,"));
    amountView.setText(amount);
    layout.addView(amountView);

    android.widget.LinearLayout helpers = new android.widget.LinearLayout(this);
    helpers.setOrientation(android.widget.LinearLayout.HORIZONTAL);
    Button pickContact = new Button(this, null, android.R.attr.borderlessButtonStyle);
    pickContact.setText(R.string.payments_pick_contact);
    helpers.addView(pickContact);
    Button scan = new Button(this, null, android.R.attr.borderlessButtonStyle);
    scan.setText(R.string.qrscan_title);
    helpers.addView(scan);
    layout.addView(helpers);

    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(R.string.payments_send_sol)
            .setView(layout)
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create();
    pickContact.setOnClickListener(
        v -> {
          dialog.dismiss();
          pickRecipient(amountView.getText().toString());
        });
    scan.setOnClickListener(
        v -> {
          dialog.dismiss();
          pendingSolAmount = amountView.getText().toString();
          scanForRecipient = true;
          new com.google.zxing.integration.android.IntentIntegrator(this)
              .setCaptureActivity(org.thoughtcrime.securesms.qr.QrActivity.class)
              .addExtra(org.thoughtcrime.securesms.qr.QrActivity.EXTRA_SCAN_RELAY, true)
              .addExtra(
                  org.thoughtcrime.securesms.qr.QrActivity.EXTRA_SCAN_TITLE,
                  R.string.payments_send_sol)
              .initiateScan();
        });
    dialog.setOnShowListener(
        d ->
            dialog
                .getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    v -> {
                      // the dialog stays open until recipient and amount are fine
                      SolanaPublicKey recipient;
                      try {
                        recipient =
                            WalletStore.parseWalletAddress(addressView.getText().toString());
                      } catch (IllegalArgumentException e) {
                        addressView.setError(getString(R.string.payments_address_invalid));
                        return;
                      }
                      long lamports;
                      try {
                        lamports = SolTransfer.parse(amountView.getText().toString());
                      } catch (IllegalArgumentException | ArithmeticException e) {
                        amountView.setError(getString(R.string.payments_sol_amount_invalid));
                        return;
                      }
                      dialog.dismiss();
                      checkAndConfirmSol(recipient, lamports);
                    }));
    dialog.show();
  }

  /** Lets the user pick one of the contacts whose wallet is known as recipient. */
  private void pickRecipient(String amount) {
    Util.runOnAnyBackgroundThread(
        () -> {
          java.util.Map<String, String> names = WalletStore.getContactWalletNames(dcContext);
          Util.runOnMain(
              () -> {
                if (isFinishing()) {
                  return;
                }
                if (names.isEmpty()) {
                  new AlertDialog.Builder(this)
                      .setMessage(R.string.payments_no_contact_wallets)
                      .setPositiveButton(R.string.ok, (d, w) -> askSendSol("", amount))
                      .setOnCancelListener(d -> askSendSol("", amount))
                      .show();
                  return;
                }
                java.util.List<String> addresses = new java.util.ArrayList<>(names.keySet());
                CharSequence[] items = new CharSequence[addresses.size()];
                for (int i = 0; i < items.length; i++) {
                  items[i] = names.get(addresses.get(i));
                }
                new AlertDialog.Builder(this)
                    .setTitle(R.string.payments_pick_contact)
                    .setItems(items, (d, which) -> askSendSol(addresses.get(which), amount))
                    .setNegativeButton(R.string.cancel, (d, w) -> askSendSol("", amount))
                    .show();
              });
        });
  }

  /** Asks the network whether the transfer is possible and the user whether they are sure. */
  private void checkAndConfirmSol(SolanaPublicKey recipient, long lamports) {
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);
    if (wallet == null) {
      return;
    }
    SolanaRpc rpc = WalletStore.getRpc(dcContext);
    org.thoughtcrime.securesms.util.views.ProgressDialog progress =
        org.thoughtcrime.securesms.util.views.ProgressDialog.show(
            this, null, getString(R.string.payments_preparing), true, false);
    Util.runOnAnyBackgroundThread(
        () -> {
          SolTransfer.Check check = null;
          String error = null;
          String name = null;
          try {
            check = SolTransfer.check(rpc, wallet.getPublicKey(), recipient, lamports);
            name = WalletStore.getContactWalletNames(dcContext).get(recipient.toBase58());
          } catch (Exception e) {
            Log.w(TAG, "Cannot check the transfer", e);
            error = messageOf(e);
          }
          final SolTransfer.Check finalCheck = check;
          final String finalError = error;
          final String finalName = name;
          Util.runOnMain(
              () -> {
                progress.dismiss();
                if (isFinishing()) {
                  return;
                }
                if (finalCheck == null) {
                  PaymentFlows.showMessage(this, getString(R.string.payments_failed, finalError));
                } else if (finalCheck.problem != null) {
                  PaymentFlows.showMessage(this, describeProblem(finalCheck));
                } else {
                  confirmSendSol(recipient, finalName, lamports, finalCheck);
                }
              });
        });
  }

  private String describeProblem(SolTransfer.Check check) {
    switch (check.problem) {
      case SAME_WALLET:
        return getString(R.string.payments_sol_same_wallet);
      case NOT_A_WALLET:
        return getString(R.string.payments_address_invalid);
      case INSUFFICIENT:
        return getString(
            R.string.payments_sol_insufficient,
            PaymentFlows.formatSol(check.senderBalance),
            PaymentFlows.formatSol(check.fee));
      case BELOW_RESERVE:
        return getString(
            R.string.payments_sol_below_reserve,
            PaymentFlows.formatSol(check.walletRent),
            PaymentFlows.formatSol(check.maxAmount()));
      case BELOW_MINIMUM:
      default:
        return getString(
            R.string.payments_sol_below_minimum, PaymentFlows.formatSol(check.walletRent));
    }
  }

  private void confirmSendSol(
      SolanaPublicKey recipient, String name, long lamports, SolTransfer.Check check) {
    String address = recipient.toBase58();
    String to = TextUtils.isEmpty(name) ? address : name + " (" + address + ")";
    new AlertDialog.Builder(this)
        .setTitle(R.string.payments_send_sol)
        .setMessage(
            getString(
                R.string.payments_sol_confirm,
                PaymentFlows.formatSol(lamports),
                to,
                PaymentFlows.formatSol(check.fee),
                PaymentFlows.networkName(this, dcContext)))
        .setPositiveButton(R.string.payments_send_now, (d, w) -> sendSol(recipient, lamports))
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private void sendSol(SolanaPublicKey recipient, long lamports) {
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);
    if (wallet == null) {
      return;
    }
    SolanaRpc rpc = WalletStore.getRpc(dcContext);
    org.thoughtcrime.securesms.util.views.ProgressDialog progress =
        org.thoughtcrime.securesms.util.views.ProgressDialog.show(
            this, null, getString(R.string.payments_sending), true, false);
    Util.runOnAnyBackgroundThread(
        () -> {
          String result;
          try {
            String id = SolTransfer.send(rpc, wallet, recipient, lamports);
            boolean confirmed = PaymentFlows.waitForConfirmation(rpc, id);
            result =
                confirmed
                    ? getString(R.string.payments_sol_sent, PaymentFlows.formatSol(lamports))
                    : getString(
                        R.string.payments_unconfirmed, WalletStore.getExplorerUrl(dcContext, id));
          } catch (Exception e) {
            Log.w(TAG, "Sending SOL failed", e);
            result = getString(R.string.payments_failed, messageOf(e));
          }
          final String finalResult = result;
          Util.runOnMain(
              () -> {
                progress.dismiss();
                if (isFinishing()) {
                  return;
                }
                PaymentFlows.showMessage(this, finalResult);
                refreshBalances();
              });
        });
  }

  // Claiming

  /**
   * Moves the EURC that others sent to the wallet of the OpenPGP key to the wallet of the profile.
   * The wallet of the profile pays the network fee, so the other one does not need SOL.
   */
  private void claimFromOpenPgpKey() {
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);
    if (wallet == null) {
      return;
    }
    claimButton.setEnabled(false);
    SolanaRpc rpc = WalletStore.getRpc(dcContext);
    Rpc dcRpc = DcHelper.getRpc(this);
    int accountId = dcContext.getAccountId();
    Util.runOnAnyBackgroundThread(
        () -> {
          String result;
          try {
            SolanaKeypair keyWallet =
                OpenPgpWalletKeys.ownKeypair(getApplicationContext(), dcRpc, accountId);
            long units = rpc.getTokenBalance(keyWallet.getPublicKey(), Eurc.MINT);
            if (units <= 0) {
              throw new PaymentFlows.PaymentException(
                  getString(R.string.payments_nothing_to_claim));
            }
            if (rpc.getBalance(wallet.getPublicKey()) < 2 * EurcTransfer.FEE_PER_SIGNATURE) {
              throw new PaymentFlows.PaymentException(
                  getString(
                      R.string.payments_insufficient_sol,
                      PaymentFlows.formatSol(2 * EurcTransfer.FEE_PER_SIGNATURE)));
            }
            String id = EurcTransfer.send(rpc, wallet, keyWallet, wallet.getPublicKey(), units);
            boolean confirmed = PaymentFlows.waitForConfirmation(rpc, id);
            result =
                confirmed
                    ? getString(R.string.payments_claimed, PaymentFlows.formatAmount(units))
                    : getString(
                        R.string.payments_unconfirmed, WalletStore.getExplorerUrl(dcContext, id));
          } catch (Exception e) {
            Log.w(TAG, "Claiming failed", e);
            result = getString(R.string.payments_failed, messageOf(e));
          }
          final String finalResult = result;
          Util.runOnMain(
              () -> {
                if (isFinishing()) {
                  return;
                }
                claimButton.setEnabled(true);
                PaymentFlows.showMessage(this, finalResult);
                refreshBalances();
              });
        });
  }

  private static String messageOf(Exception e) {
    return TextUtils.isEmpty(e.getMessage()) ? e.toString() : e.getMessage();
  }
}
