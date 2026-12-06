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
import com.b44t.messenger.DcContext;
import org.thoughtcrime.securesms.PassphraseRequiredActionBarActivity;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.keys.KeyCertifyActivity;
import org.thoughtcrime.securesms.keys.PassportCertifyActivity;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;
import org.thoughtcrime.securesms.payments.solana.SolanaRpc;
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
  private TextView networkView;
  private TextView claimView;
  private View walletSection;
  private View createSection;
  private Button certifyButton;
  private Button certifyPassportButton;
  private Button claimButton;

  /** Counts refreshes so that outdated answers of the network are ignored. */
  private int refreshGeneration;

  @Override
  protected void onCreate(Bundle bundle, boolean ready) {
    setContentView(R.layout.activity_wallet);
    getSupportActionBar().setDisplayHomeAsUpEnabled(true);
    getSupportActionBar().setTitle(R.string.payments_title);
    dcContext = DcHelper.getContext(this);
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

    certifyButton.setVisibility(certified ? View.GONE : View.VISIBLE);
    certifyPassportButton.setVisibility(certified ? View.GONE : View.VISIBLE);
    // A wallet does not need a certified key; without one, contacts are warned before paying.
    createSection.setVisibility(wallet == null ? View.VISIBLE : View.GONE);
    walletSection.setVisibility(wallet != null ? View.VISIBLE : View.GONE);
    claimView.setVisibility(View.GONE);
    claimButton.setVisibility(View.GONE);

    String status =
        getString(
            wallet == null
                ? R.string.payments_wallet_intro
                : WalletStore.isFromOpenPgpKey(dcContext)
                    ? R.string.payments_wallet_from_key
                    : R.string.payments_wallet_own_key);
    if (!certified) {
      status += "\n\n" + getString(R.string.payments_self_not_certified);
    }
    statusView.setText(status);
    // contacts waiting for the wallet or knowing another one are told automatically
    PaymentIdentityExchange.onSelfStateMaybeChanged(this, dcContext.getAccountId());
    networkView.setText(
        getString(
            R.string.payments_network_x,
            PaymentFlows.networkName(this, dcContext),
            WalletStore.getRpcUrl(dcContext)));
    if (wallet != null) {
      addressView.setText(wallet.getPublicKey().toBase58());
      refreshBalances();
    }
  }

  private void refreshBalances() {
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);
    if (wallet == null) {
      return;
    }
    final int generation = ++refreshGeneration;
    balanceView.setText(R.string.one_moment);
    SolanaRpc rpc = WalletStore.getRpc(dcContext);
    boolean checkKeyWallet = !WalletStore.isFromOpenPgpKey(dcContext);
    Rpc dcRpc = DcHelper.getRpc(this);
    int accountId = dcContext.getAccountId();

    Util.runOnAnyBackgroundThread(
        () -> {
          String text;
          long claimable = 0;
          try {
            long eurc = rpc.getTokenBalance(wallet.getPublicKey(), Eurc.MINT);
            long lamports = rpc.getBalance(wallet.getPublicKey());
            text =
                getString(
                    R.string.payments_balance_x,
                    PaymentFlows.formatAmount(eurc),
                    PaymentFlows.formatSol(lamports));
            if (lamports < EurcTransfer.FEE_PER_SIGNATURE) {
              text += "\n\n" + getString(R.string.payments_sol_hint);
            }
          } catch (Exception e) {
            Log.w(TAG, "Cannot load balances", e);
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

          final String finalText = text;
          final long finalClaimable = claimable;
          Util.runOnMain(
              () -> {
                if (isFinishing() || generation != refreshGeneration) {
                  return;
                }
                balanceView.setText(finalText);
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
        importFrom(result.getContents());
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
