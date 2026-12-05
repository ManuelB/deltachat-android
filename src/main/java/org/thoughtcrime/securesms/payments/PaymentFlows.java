package org.thoughtcrime.securesms.payments;

import android.app.Activity;
import android.app.ProgressDialog;
import android.content.Intent;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Log;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import chat.delta.rpc.Rpc;
import com.b44t.messenger.DcChat;
import com.b44t.messenger.DcContact;
import com.b44t.messenger.DcContext;
import com.b44t.messenger.DcMsg;
import java.util.Locale;
import org.thoughtcrime.securesms.ConversationActivity;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.keys.KeyCertifyActivity;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;
import org.thoughtcrime.securesms.payments.solana.SolanaRpc;
import org.thoughtcrime.securesms.util.Util;
import org.thoughtcrime.securesms.util.ViewUtil;

/** The dialogs for sending money, requesting money and paying requests in a chat. */
public final class PaymentFlows {
  private static final String TAG = PaymentFlows.class.getSimpleName();

  /** How long to wait for the network to confirm a transaction. */
  private static final long CONFIRMATION_TIMEOUT_MS = 90_000;

  private static final long CONFIRMATION_POLL_MS = 2_000;

  private interface AmountCallback {
    void onAmount(long units, @NonNull String purpose);
  }

  private PaymentFlows() {}

  /** Whether the menu entries for payments make sense in the chat: 1:1 chats with a contact. */
  public static boolean isPaymentChat(@NonNull DcChat chat) {
    return !chat.isMultiUser() && !chat.isSelfTalk() && !chat.isDeviceTalk() && chat.canSend();
  }

  // Preconditions

  /** Checks that the own key is certified and that there is a wallet; explains what is missing. */
  private static boolean checkReady(@NonNull Activity activity, @NonNull DcContext dcContext) {
    if (!PaymentAccess.isSelfCertified(dcContext)) {
      new AlertDialog.Builder(activity)
          .setTitle(R.string.payments_title)
          .setMessage(R.string.payments_self_not_certified)
          .setPositiveButton(
              R.string.key_certify_title,
              (d, w) -> activity.startActivity(new Intent(activity, KeyCertifyActivity.class)))
          .setNegativeButton(R.string.cancel, null)
          .show();
      return false;
    }
    if (!WalletStore.hasWallet(dcContext)) {
      new AlertDialog.Builder(activity)
          .setTitle(R.string.payments_title)
          .setMessage(R.string.payments_no_wallet)
          .setPositiveButton(
              R.string.payments_open_wallet,
              (d, w) -> activity.startActivity(new Intent(activity, WalletActivity.class)))
          .setNegativeButton(R.string.cancel, null)
          .show();
      return false;
    }
    return true;
  }

  /** Returns the contact of the 1:1 chat if money can be exchanged with them, else explains. */
  private static @Nullable DcContact getPartner(
      @NonNull Activity activity, @NonNull DcContext dcContext, int chatId) {
    int[] contactIds = dcContext.getChatContacts(chatId);
    DcContact contact = contactIds.length == 1 ? dcContext.getContact(contactIds[0]) : null;
    if (!PaymentAccess.isPaymentPartner(contact)) {
      showMessage(
          activity,
          activity.getString(
              R.string.payments_partner_not_certified,
              contact == null ? "" : contact.getDisplayName()));
      return null;
    }
    return contact;
  }

  // Send money

  public static void sendMoney(@NonNull Activity activity, int chatId) {
    DcContext dcContext = DcHelper.getContext(activity);
    if (!checkReady(activity, dcContext)) {
      return;
    }
    DcContact partner = getPartner(activity, dcContext, chatId);
    if (partner == null) {
      return;
    }
    askAmount(
        activity,
        activity.getString(R.string.payments_send_to, partner.getDisplayName()),
        0,
        "",
        (units, purpose) -> resolveAndConfirm(activity, chatId, partner, units, purpose));
  }

  /** Finds out where the money for the contact has to go and asks for confirmation. */
  private static void resolveAndConfirm(
      @NonNull Activity activity,
      int chatId,
      @NonNull DcContact partner,
      long units,
      @NonNull String purpose) {
    DcContext dcContext = DcHelper.getContext(activity);
    Rpc rpc = DcHelper.getRpc(activity);
    int accountId = dcContext.getAccountId();
    SolanaPublicKey linked = WalletStore.getContactWallet(dcContext, partner.getId());
    if (linked != null) {
      confirmAndSend(activity, chatId, partner, linked, false, units, purpose);
      return;
    }

    // The contact did not tell a wallet yet: use the one belonging to their OpenPGP key.
    Util.runOnAnyBackgroundThread(
        () -> {
          SolanaPublicKey address = null;
          try {
            address = OpenPgpWalletKeys.contactAddress(rpc, accountId, partner.getId());
          } catch (Exception e) {
            Log.w(TAG, "No wallet for the key of the contact", e);
          }
          final SolanaPublicKey finalAddress = address;
          Util.runOnMain(
              () -> {
                if (activity.isFinishing()) {
                  return;
                }
                if (finalAddress == null) {
                  showMessage(
                      activity,
                      activity.getString(
                          R.string.payments_partner_no_wallet, partner.getDisplayName()));
                } else {
                  confirmAndSend(activity, chatId, partner, finalAddress, true, units, purpose);
                }
              });
        });
  }

  private static void confirmAndSend(
      @NonNull Activity activity,
      int chatId,
      @NonNull DcContact partner,
      @NonNull SolanaPublicKey recipient,
      boolean walletOfOpenPgpKey,
      long units,
      @NonNull String purpose) {
    DcContext dcContext = DcHelper.getContext(activity);
    StringBuilder message = new StringBuilder();
    message.append(
        activity.getString(
            R.string.payments_confirm_send,
            formatAmount(units),
            partner.getDisplayName(),
            recipient.toBase58(),
            networkName(activity, dcContext)));
    if (!purpose.isEmpty()) {
      message.append("\n\n").append(purpose);
    }
    if (walletOfOpenPgpKey) {
      message.append("\n\n").append(activity.getString(R.string.payments_confirm_openpgp_wallet));
    }
    new AlertDialog.Builder(activity)
        .setTitle(R.string.payments_send_money)
        .setMessage(message)
        .setPositiveButton(
            R.string.payments_send_now,
            (d, w) -> send(activity, chatId, recipient, walletOfOpenPgpKey, units, purpose))
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  /** Sends the money and, after the network confirmed it, tells the contact in the chat. */
  private static void send(
      @NonNull Activity activity,
      int chatId,
      @NonNull SolanaPublicKey recipient,
      boolean walletOfOpenPgpKey,
      long units,
      @NonNull String purpose) {
    DcContext dcContext = DcHelper.getContext(activity);
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);
    if (wallet == null) {
      return;
    }
    SolanaRpc rpc = WalletStore.getRpc(dcContext);
    ProgressDialog progress = new ProgressDialog(activity);
    progress.setMessage(activity.getString(R.string.payments_sending));
    progress.setCancelable(false);
    progress.show();

    Util.runOnAnyBackgroundThread(
        () -> {
          String error = null;
          String transactionId = null;
          boolean confirmed = false;
          try {
            long balance = rpc.getTokenBalance(wallet.getPublicKey(), Eurc.MINT);
            if (balance < units) {
              throw new PaymentException(
                  activity.getString(R.string.payments_insufficient_eurc, formatAmount(balance)));
            }
            long needed = EurcTransfer.FEE_PER_SIGNATURE;
            if (!rpc.accountExists(SolanaPublicKey.associatedTokenAddress(recipient, Eurc.MINT))) {
              needed += rpc.getMinimumBalanceForRentExemption(EurcTransfer.TOKEN_ACCOUNT_SIZE);
            }
            if (rpc.getBalance(wallet.getPublicKey()) < needed) {
              throw new PaymentException(
                  activity.getString(R.string.payments_insufficient_sol, formatSol(needed)));
            }

            transactionId = EurcTransfer.send(rpc, wallet, wallet, recipient, units);
            confirmed = waitForConfirmation(rpc, transactionId);
          } catch (PaymentException e) {
            error = e.getMessage();
          } catch (Exception e) {
            Log.w(TAG, "Payment failed", e);
            error = TextUtils.isEmpty(e.getMessage()) ? e.toString() : e.getMessage();
          }

          final String finalError = error;
          final String finalId = transactionId;
          final boolean finalConfirmed = confirmed;
          Util.runOnMain(
              () -> {
                try {
                  progress.dismiss();
                } catch (IllegalArgumentException e) {
                  // the activity is gone
                }
                if (finalError != null) {
                  showMessage(activity, activity.getString(R.string.payments_failed, finalError));
                } else if (!finalConfirmed) {
                  // do not claim a payment that may never arrive
                  showMessage(
                      activity,
                      activity.getString(
                          R.string.payments_unconfirmed,
                          WalletStore.getExplorerUrl(dcContext, finalId)));
                } else {
                  StringBuilder text = new StringBuilder();
                  text.append(activity.getString(R.string.payments_msg_sent, formatAmount(units)));
                  if (!purpose.isEmpty()) {
                    text.append("\n").append(purpose);
                  }
                  text.append("\n").append(WalletStore.getExplorerUrl(dcContext, finalId));
                  if (walletOfOpenPgpKey) {
                    text.append("\n\n").append(activity.getString(R.string.payments_msg_claim));
                  }
                  dcContext.sendTextMsg(chatId, text.toString());
                  Toast.makeText(activity, R.string.payments_done, Toast.LENGTH_LONG).show();
                }
              });
        });
  }

  /**
   * Waits until the network confirmed the transaction.
   *
   * @return false if it is still unknown after the timeout
   * @throws PaymentException if the transaction failed
   */
  static boolean waitForConfirmation(@NonNull SolanaRpc rpc, @NonNull String transactionId)
      throws PaymentException, InterruptedException {
    long deadline = System.currentTimeMillis() + CONFIRMATION_TIMEOUT_MS;
    while (System.currentTimeMillis() < deadline) {
      try {
        SolanaRpc.Status status = rpc.getTransactionStatus(transactionId);
        if (status == SolanaRpc.Status.CONFIRMED) {
          return true;
        } else if (status == SolanaRpc.Status.FAILED) {
          throw new PaymentException("the network rejected the transaction " + transactionId);
        }
      } catch (java.io.IOException e) {
        // keep trying: the transaction is sent, only its status is unknown
        Log.w(TAG, "Cannot get transaction status", e);
      }
      Thread.sleep(CONFIRMATION_POLL_MS);
    }
    return false;
  }

  // Request money

  public static void requestMoney(@NonNull Activity activity, int chatId) {
    DcContext dcContext = DcHelper.getContext(activity);
    if (!checkReady(activity, dcContext)) {
      return;
    }
    DcContact partner = getPartner(activity, dcContext, chatId);
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);
    if (partner == null || wallet == null) {
      return;
    }
    if (!dcContext.getChat(chatId).isEncrypted()) {
      // the request could not be verified by the receiver
      showMessage(activity, activity.getString(R.string.payments_chat_not_encrypted));
      return;
    }
    askAmount(
        activity,
        activity.getString(R.string.payments_request_from, partner.getDisplayName()),
        0,
        "",
        (units, purpose) -> {
          PaymentRequestLink link = new PaymentRequestLink(wallet.getPublicKey(), units, purpose);
          StringBuilder text = new StringBuilder();
          text.append(activity.getString(R.string.payments_msg_request, formatAmount(units)));
          if (!purpose.isEmpty()) {
            text.append("\n").append(purpose);
          }
          text.append("\n").append(link.toUrl());
          dcContext.sendTextMsg(chatId, text.toString());
        });
  }

  // Pay a request

  /**
   * Called when a link in a message is clicked.
   *
   * @return false if the link is not a payment link
   */
  public static boolean onLinkClicked(@NonNull Activity activity, @NonNull String url) {
    if (!url.regionMatches(true, 0, PaymentRequestLink.SCHEME + ":", 0, 7)) {
      return false;
    }
    if (!(activity instanceof ConversationActivity)) {
      return true;
    }
    int chatId = activity.getIntent().getIntExtra(ConversationActivity.CHAT_ID_EXTRA, -1);
    DcContext dcContext = DcHelper.getContext(activity);
    DcMsg msg = chatId < 0 ? null : PaymentRequests.findMessageWithLink(dcContext, chatId, url);
    if (msg == null) {
      showMessage(activity, activity.getString(R.string.payments_request_invalid));
      return true;
    }

    PaymentRequests.Received received = PaymentRequests.verifyAndLink(dcContext, msg);
    String sender = received.sender == null ? "" : received.sender.getDisplayName();
    switch (received.verdict) {
      case NO_REQUEST:
        showMessage(activity, activity.getString(R.string.payments_request_invalid));
        break;
      case OWN_REQUEST:
        showMessage(activity, activity.getString(R.string.payments_request_own));
        break;
      case SELF_NOT_CERTIFIED:
        checkReady(activity, dcContext);
        break;
      case NOT_SIGNED:
        showMessage(activity, activity.getString(R.string.payments_request_not_signed));
        break;
      case SENDER_NOT_CERTIFIED:
        showMessage(activity, activity.getString(R.string.payments_partner_not_certified, sender));
        break;
      case VERIFIED:
        if (checkReady(activity, dcContext) && received.link != null && received.sender != null) {
          payRequest(activity, chatId, received.sender, received.link);
        }
        break;
    }
    return true;
  }

  private static void payRequest(
      @NonNull Activity activity,
      int chatId,
      @NonNull DcContact sender,
      @NonNull PaymentRequestLink link) {
    if (link.amount > 0) {
      confirmAndSend(activity, chatId, sender, link.recipient, false, link.amount, link.message);
    } else {
      // the link only tells the wallet
      askAmount(
          activity,
          activity.getString(R.string.payments_send_to, sender.getDisplayName()),
          0,
          link.message,
          (units, purpose) ->
              confirmAndSend(activity, chatId, sender, link.recipient, false, units, purpose));
    }
  }

  // Helpers

  private static void askAmount(
      @NonNull Activity activity,
      @NonNull String title,
      long prefillUnits,
      @NonNull String prefillPurpose,
      @NonNull AmountCallback callback) {
    int padding = ViewUtil.dpToPx(activity, 20);
    LinearLayout layout = new LinearLayout(activity);
    layout.setOrientation(LinearLayout.VERTICAL);
    layout.setPadding(padding, padding / 2, padding, 0);

    EditText amountView = new EditText(activity);
    amountView.setHint(R.string.payments_amount_hint);
    amountView.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
    // both separators are accepted, whatever the keyboard offers
    amountView.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789.,"));
    if (prefillUnits > 0) {
      amountView.setText(Eurc.toPlainString(prefillUnits));
    }
    layout.addView(amountView);

    EditText purposeView = new EditText(activity);
    purposeView.setHint(R.string.payments_purpose_hint);
    purposeView.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
    purposeView.setFilters(
        new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(140)});
    purposeView.setText(prefillPurpose);
    layout.addView(purposeView);

    AlertDialog dialog =
        new AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(layout)
            .setPositiveButton(R.string.ok, null)
            .setNegativeButton(R.string.cancel, null)
            .create();
    dialog.setOnShowListener(
        d ->
            dialog
                .getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                    v -> {
                      long units;
                      try {
                        units = Eurc.parse(amountView.getText().toString());
                      } catch (IllegalArgumentException e) {
                        amountView.setError(activity.getString(R.string.payments_amount_invalid));
                        return;
                      }
                      dialog.dismiss();
                      // one line, links in it could be mistaken for the request
                      String purpose =
                          purposeView.getText().toString().replaceAll("\\s+", " ").trim();
                      callback.onAmount(units, purpose);
                    }));
    dialog.show();
    amountView.requestFocus();
  }

  static @NonNull String formatAmount(long units) {
    return Eurc.format(units, Locale.getDefault());
  }

  static @NonNull String formatSol(long lamports) {
    return formatSol(lamports, Locale.getDefault());
  }

  /** The amount of SOL in the number format of the locale, e.g. "4,99923 SOL". */
  static @NonNull String formatSol(long lamports, @NonNull Locale locale) {
    java.text.DecimalFormat format =
        new java.text.DecimalFormat(
            "#,##0.#########", java.text.DecimalFormatSymbols.getInstance(locale));
    return format.format(java.math.BigDecimal.valueOf(lamports, 9)) + " SOL";
  }

  static @NonNull String networkName(@NonNull Activity activity, @NonNull DcContext dcContext) {
    return activity.getString(
        WalletStore.getNetwork(dcContext) == WalletStore.Network.MAINNET
            ? R.string.payments_network_mainnet
            : R.string.payments_network_devnet);
  }

  static void showMessage(@NonNull Activity activity, @NonNull String message) {
    if (activity.isFinishing()) {
      return;
    }
    new AlertDialog.Builder(activity)
        .setTitle(R.string.payments_title)
        .setMessage(message)
        .setPositiveButton(R.string.ok, null)
        .show();
  }

  /** A problem with a message meant for the user. */
  static class PaymentException extends Exception {
    PaymentException(String message) {
      super(message);
    }
  }
}
