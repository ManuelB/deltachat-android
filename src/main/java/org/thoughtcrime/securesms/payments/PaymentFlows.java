package org.thoughtcrime.securesms.payments;

import android.app.Activity;
import android.app.ProgressDialog;
import android.content.Context;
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

/**
 * The dialogs for sending money, requesting money and paying requests in a chat. Before money
 * moves, the user is told what is known about the contact, see {@link PartnerStatus}.
 */
public final class PaymentFlows {
  private static final String TAG = PaymentFlows.class.getSimpleName();

  /** How long to wait for the network to confirm a transaction. */
  private static final long CONFIRMATION_TIMEOUT_MS = 90_000;

  private static final long CONFIRMATION_POLL_MS = 2_000;

  /** How long to wait for a contact to answer the request for their payment data. */
  private static final long ANSWER_TIMEOUT_MS = 6_000;

  /** Dialogs telling that something is in progress are not shown for shorter waits. */
  private static final long PROGRESS_DELAY_MS = 400;

  private interface AmountCallback {
    void onAmount(long units, @NonNull String purpose);
  }

  private PaymentFlows() {}

  /** Whether the menu entries for payments make sense in the chat: 1:1 chats with a contact. */
  public static boolean isPaymentChat(@NonNull DcChat chat) {
    return !chat.isMultiUser() && !chat.isSelfTalk() && !chat.isDeviceTalk() && chat.canSend();
  }

  private interface StatusCallback {
    /**
     * @param requested whether the payment data of the contact were requested automatically
     */
    void onStatus(@NonNull PartnerStatus status, boolean requested);
  }

  // Preconditions

  /** Checks that there is a wallet; offers to create one otherwise. */
  private static boolean checkWallet(@NonNull Activity activity, @NonNull DcContext dcContext) {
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

  /** Returns the contact of the 1:1 chat. */
  private static @Nullable DcContact getPartner(@NonNull DcContext dcContext, int chatId) {
    int[] contactIds = dcContext.getChatContacts(chatId);
    return contactIds.length == 1 ? dcContext.getContact(contactIds[0]) : null;
  }

  /**
   * Shows that something is in progress if it takes longer than a moment.
   *
   * @return to be run on the main thread when it is done
   */
  private static @NonNull Runnable showProgress(@NonNull Activity activity, int text) {
    ProgressDialog progress = new ProgressDialog(activity);
    progress.setMessage(activity.getString(text));
    progress.setCancelable(false);
    boolean[] finished = {false};
    Util.runOnMainDelayed(
        () -> {
          if (!finished[0] && !activity.isFinishing() && !activity.isDestroyed()) {
            progress.show();
          }
        },
        PROGRESS_DELAY_MS);
    return () -> {
      finished[0] = true;
      try {
        progress.dismiss();
      } catch (IllegalArgumentException e) {
        // the activity is gone
      }
    };
  }

  /**
   * Finds out what is known about the contact and requests what is missing, see {@link
   * PaymentIdentityExchange}. Waits a moment for the answer, so that the user does not get a
   * warning about something the contact is just telling.
   *
   * @param target the wallet from a payment link, null for the wallet of the contact
   */
  private static void withStatus(
      @NonNull Activity activity,
      int chatId,
      @NonNull DcContact partner,
      @Nullable SolanaPublicKey target,
      @NonNull StatusCallback callback) {
    DcContext dcContext = DcHelper.getContext(activity);
    Rpc rpc = DcHelper.getRpc(activity);
    Runnable done = showProgress(activity, R.string.payments_exchange_checking);
    Util.runOnAnyBackgroundThread(
        () -> {
          PartnerStatus status = PaymentIdentityExchange.getStatus(dcContext, rpc, partner, target);
          boolean requested = false;
          try {
            PaymentIdentityExchange.Requested result =
                PaymentIdentityExchange.requestIfNeeded(
                    activity.getApplicationContext(), dcContext, rpc, chatId, partner, status);
            requested = result != PaymentIdentityExchange.Requested.NO;
            if (result == PaymentIdentityExchange.Requested.NOW
                && PaymentIdentityExchange.awaitAnswer(
                    dcContext, partner.getId(), ANSWER_TIMEOUT_MS)) {
              // the answer is there: judge what is known now
              status = PaymentIdentityExchange.getStatus(dcContext, rpc, partner, target);
              requested = false;
            }
          } catch (Exception e) {
            Log.w(TAG, "Cannot request payment data", e);
          }
          final PartnerStatus finalStatus = status;
          final boolean finalRequested = requested;
          Util.runOnMain(
              () -> {
                done.run();
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                  callback.onStatus(finalStatus, finalRequested);
                }
              });
        });
  }

  /**
   * Explains to the user what is known about the contact, for every row of the table in
   * docs/payment-identity-exchange.md.
   */
  static @NonNull String describe(
      @NonNull Context context, @NonNull PartnerStatus status, @NonNull String name) {
    int text;
    switch (status.row()) {
      case 1:
        text = R.string.payments_status_no_key_no_wallet;
        break;
      case 2:
        text = R.string.payments_status_no_key_unconfirmed_wallet;
        break;
      case 3:
        text = R.string.payments_status_key_no_wallet;
        break;
      case 4:
        text = R.string.payments_status_key_key_wallet;
        break;
      case 5:
        text = R.string.payments_status_key_confirmed_wallet;
        break;
      case 6:
        text = R.string.payments_status_key_unconfirmed_wallet;
        break;
      case 7:
        text = R.string.payments_status_certified_no_wallet;
        break;
      case 8:
        text = R.string.payments_status_certified_key_wallet;
        break;
      case 9:
        text = R.string.payments_status_certified_confirmed_wallet;
        break;
      default:
        text = R.string.payments_status_certified_unconfirmed_wallet;
        break;
    }
    String description = context.getString(text, name);
    if (status.walletState == PartnerStatus.WalletState.OPENPGP_KEY && !status.announced) {
      description += "\n\n" + context.getString(R.string.payments_confirm_openpgp_wallet);
    }
    return description;
  }

  private static @NonNull String withRequestNote(
      @NonNull Activity activity,
      @NonNull String text,
      boolean requested,
      @NonNull DcContact partner) {
    return requested
        ? text
            + "\n\n"
            + activity.getString(R.string.payments_exchange_requested, partner.getDisplayName())
        : text;
  }

  /**
   * Shows what is known about the contact if that is not all fine, and continues if the payment is
   * possible and the user wants to.
   */
  private static void warnAndContinue(
      @NonNull Activity activity,
      @NonNull DcContact partner,
      @NonNull PartnerStatus status,
      boolean requested,
      @NonNull Runnable onContinue) {
    PartnerStatus.Level level = status.level();
    if (level == PartnerStatus.Level.OK || level == PartnerStatus.Level.HINT) {
      onContinue.run();
      return;
    }
    String message =
        withRequestNote(
            activity, describe(activity, status, partner.getDisplayName()), requested, partner);
    AlertDialog.Builder builder =
        new AlertDialog.Builder(activity).setTitle(R.string.payments_title).setMessage(message);
    if (level == PartnerStatus.Level.WARNING) {
      builder
          .setPositiveButton(R.string.payments_proceed_anyway, (d, w) -> onContinue.run())
          .setNegativeButton(R.string.cancel, null);
    } else {
      builder.setPositiveButton(R.string.ok, null);
    }
    builder.show();
  }

  // Send money

  public static void sendMoney(@NonNull Activity activity, int chatId) {
    DcContext dcContext = DcHelper.getContext(activity);
    DcContact partner = getPartner(dcContext, chatId);
    if (partner == null || !checkWallet(activity, dcContext)) {
      return;
    }
    withStatus(
        activity,
        chatId,
        partner,
        null,
        (status, requested) ->
            warnAndContinue(
                activity,
                partner,
                status,
                requested,
                () ->
                    askAmount(
                        activity,
                        activity.getString(R.string.payments_send_to, partner.getDisplayName()),
                        0,
                        "",
                        (units, purpose) ->
                            confirmAndSend(activity, chatId, partner, null, units, purpose))));
  }

  /**
   * Asks the user to confirm the payment. What is known about the contact is judged again: their
   * payment data may have arrived while the user typed the amount. Also finds out what the payment
   * costs, see {@link EurcTransfer.Costs}.
   *
   * @param target the wallet from a payment link, null for the wallet of the contact
   */
  private static void confirmAndSend(
      @NonNull Activity activity,
      int chatId,
      @NonNull DcContact partner,
      @Nullable SolanaPublicKey target,
      long units,
      @NonNull String purpose) {
    DcContext dcContext = DcHelper.getContext(activity);
    Rpc rpc = DcHelper.getRpc(activity);
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);
    if (wallet == null) {
      return;
    }
    SolanaRpc solanaRpc = WalletStore.getRpc(dcContext);
    Runnable done = showProgress(activity, R.string.payments_preparing);
    Util.runOnAnyBackgroundThread(
        () -> {
          PartnerStatus status = PaymentIdentityExchange.getStatus(dcContext, rpc, partner, target);
          EurcTransfer.Costs costs = null;
          String error = null;
          if (status.target != null && status.level() != PartnerStatus.Level.BLOCKED) {
            try {
              costs = EurcTransfer.getCosts(solanaRpc, wallet.getPublicKey(), status.target);
            } catch (Exception e) {
              Log.w(TAG, "Cannot get the costs of the payment", e);
              error = TextUtils.isEmpty(e.getMessage()) ? e.toString() : e.getMessage();
            }
          }
          final EurcTransfer.Costs finalCosts = costs;
          final String finalError = error;
          Util.runOnMain(
              () -> {
                done.run();
                if (activity.isFinishing() || activity.isDestroyed()) {
                  return;
                }
                if (finalError != null) {
                  showMessage(activity, activity.getString(R.string.payments_failed, finalError));
                } else if (finalCosts == null) {
                  // not possible any longer, e.g. the contact removed their wallet
                  showMessage(activity, describe(activity, status, partner.getDisplayName()));
                } else {
                  confirmAndSend(activity, chatId, partner, status, finalCosts, units, purpose);
                }
              });
        });
  }

  /** Tells what a payment costs in SOL besides the network fee, empty if it is only the fee. */
  private static @NonNull String describeCosts(
      @NonNull Context context, @NonNull EurcTransfer.Costs costs) {
    if (!costs.isSetup()) {
      return "";
    }
    StringBuilder text = new StringBuilder();
    text.append(context.getString(R.string.payments_costs_setup, formatSol(costs.total())));
    if (costs.tokenAccountRent > 0) {
      text.append("\n")
          .append(
              context.getString(
                  R.string.payments_costs_token_account, formatSol(costs.tokenAccountRent)));
    }
    if (costs.starterSol > 0) {
      text.append("\n")
          .append(context.getString(R.string.payments_costs_starter, formatSol(costs.starterSol)));
    }
    text.append("\n").append(context.getString(R.string.payments_costs_fee, formatSol(costs.fee)));
    return text.toString();
  }

  private static @NonNull String insufficientSol(
      @NonNull Context context, @NonNull EurcTransfer.Costs costs) {
    return context.getString(
        costs.isSetup()
            ? R.string.payments_insufficient_sol_setup
            : R.string.payments_insufficient_sol_x,
        formatSol(costs.senderBalance),
        formatSol(costs.required()),
        formatSol(costs.total()),
        formatSol(costs.reserve));
  }

  private static void confirmAndSend(
      @NonNull Activity activity,
      int chatId,
      @NonNull DcContact partner,
      @NonNull PartnerStatus status,
      @NonNull EurcTransfer.Costs costs,
      long units,
      @NonNull String purpose) {
    SolanaPublicKey recipient = status.target;
    if (recipient == null || status.level() == PartnerStatus.Level.BLOCKED) {
      return;
    }
    DcContext dcContext = DcHelper.getContext(activity);
    if (!costs.isAffordable()) {
      String text = insufficientSol(activity, costs);
      String details = describeCosts(activity, costs);
      showMessage(activity, details.isEmpty() ? text : text + "\n\n" + details);
      return;
    }
    boolean warning = status.level() == PartnerStatus.Level.WARNING;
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
    message
        .append("\n\n")
        .append(warning ? "⚠️ " : "")
        .append(describe(activity, status, partner.getDisplayName()));
    String costsText = describeCosts(activity, costs);
    if (!costsText.isEmpty()) {
      message.append("\n\n").append(costsText);
    }
    // the contact has to claim money sent to the wallet of their OpenPGP key
    boolean walletOfOpenPgpKey =
        status.walletState == PartnerStatus.WalletState.OPENPGP_KEY && !status.announced;
    new AlertDialog.Builder(activity)
        .setTitle(R.string.payments_send_money)
        .setMessage(message)
        .setPositiveButton(
            warning ? R.string.payments_send_anyway : R.string.payments_send_now,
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
          long starterSol = 0;
          try {
            long balance = rpc.getTokenBalance(wallet.getPublicKey(), Eurc.MINT);
            if (balance < units) {
              throw new PaymentException(
                  activity.getString(R.string.payments_insufficient_eurc, formatAmount(balance)));
            }
            // A wallet getting its first payment also gets the SOL it needs to exist and to pay
            // fees; the state is read again as it may have changed since the user was asked.
            EurcTransfer.Costs costs = EurcTransfer.getCosts(rpc, wallet.getPublicKey(), recipient);
            if (!costs.isAffordable()) {
              throw new PaymentException(insufficientSol(activity, costs));
            }
            starterSol = costs.starterSol;

            transactionId =
                EurcTransfer.send(rpc, wallet, wallet, recipient, units, costs.starterSol);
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
          final long finalStarterSol = starterSol;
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
                  if (finalStarterSol > 0) {
                    text.append("\n")
                        .append(
                            activity.getString(
                                R.string.payments_msg_starter, formatSol(finalStarterSol)));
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
    DcContact partner = getPartner(dcContext, chatId);
    if (partner == null || !checkWallet(activity, dcContext)) {
      return;
    }
    if (!dcContext.getChat(chatId).isEncrypted() || !partner.isKeyContact()) {
      // the request could not be verified by the receiver
      showMessage(activity, activity.getString(R.string.payments_chat_not_encrypted));
      return;
    }
    if (!PaymentAccess.isSelfCertified(dcContext)) {
      // the receiver will be warned
      new AlertDialog.Builder(activity)
          .setTitle(R.string.payments_title)
          .setMessage(
              activity.getString(
                  R.string.payments_request_self_not_certified, partner.getDisplayName()))
          .setPositiveButton(
              R.string.key_certify_title,
              (d, w) -> activity.startActivity(new Intent(activity, KeyCertifyActivity.class)))
          .setNeutralButton(
              R.string.payments_request_anyway,
              (d, w) -> requestMoneyFrom(activity, chatId, partner))
          .setNegativeButton(R.string.cancel, null)
          .show();
      return;
    }
    requestMoneyFrom(activity, chatId, partner);
  }

  private static void requestMoneyFrom(
      @NonNull Activity activity, int chatId, @NonNull DcContact partner) {
    // Sends the own payment data first, so that the receiver can verify the wallet of the request.
    withStatus(
        activity,
        chatId,
        partner,
        null,
        (status, requested) -> {
          Runnable ask = () -> askAndSendRequest(activity, chatId, partner);
          if (status.keyState == PartnerStatus.KeyState.CERTIFIED) {
            ask.run();
            return;
          }
          // who pays is not identified; their wallet does not matter for a request
          new AlertDialog.Builder(activity)
              .setTitle(R.string.payments_title)
              .setMessage(
                  withRequestNote(
                      activity,
                      activity.getString(
                          R.string.payments_request_partner_not_certified,
                          partner.getDisplayName()),
                      requested,
                      partner))
              .setPositiveButton(R.string.payments_request_anyway, (d, w) -> ask.run())
              .setNegativeButton(R.string.cancel, null)
              .show();
        });
  }

  private static void askAndSendRequest(
      @NonNull Activity activity, int chatId, @NonNull DcContact partner) {
    DcContext dcContext = DcHelper.getContext(activity);
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);
    if (wallet == null) {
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
    DcContact sender = received.sender;
    PaymentRequestLink link = received.link;
    switch (received.verdict) {
      case NO_REQUEST:
        showMessage(activity, activity.getString(R.string.payments_request_invalid));
        break;
      case OWN_REQUEST:
        showMessage(activity, activity.getString(R.string.payments_request_own));
        break;
      case NOT_SIGNED:
        // row 2 of the table: anyone could have written the request
        showMessage(activity, activity.getString(R.string.payments_request_not_signed));
        break;
      case SIGNED:
        if (sender != null && link != null && checkWallet(activity, dcContext)) {
          withStatus(
              activity,
              chatId,
              sender,
              link.recipient,
              (status, requested) ->
                  warnAndContinue(
                      activity,
                      sender,
                      status,
                      requested,
                      () -> payRequest(activity, chatId, sender, link)));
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
      confirmAndSend(activity, chatId, sender, link.recipient, link.amount, link.message);
    } else {
      // the link only tells the wallet
      askAmount(
          activity,
          activity.getString(R.string.payments_send_to, sender.getDisplayName()),
          0,
          link.message,
          (units, purpose) ->
              confirmAndSend(activity, chatId, sender, link.recipient, units, purpose));
    }
  }

  // Status

  /**
   * Shows what is known about the own profile and the contact of the chat and offers what can be
   * done about it: certify the key, open the wallet. Opened by tapping a payment notice in a chat.
   */
  public static void showStatus(@NonNull Activity activity, int chatId) {
    DcContext dcContext = DcHelper.getContext(activity);
    DcContact partner = getPartner(dcContext, chatId);
    if (partner == null) {
      return;
    }
    Rpc rpc = DcHelper.getRpc(activity);
    Util.runOnAnyBackgroundThread(
        () -> {
          PartnerStatus status = PaymentIdentityExchange.getStatus(dcContext, rpc, partner, null);
          String passportNote =
              PaymentIdentityExchange.passportNote(activity, dcContext, rpc, partner.getId());
          Util.runOnMain(
              () -> {
                if (activity.isFinishing() || activity.isDestroyed()) {
                  return;
                }
                boolean certified = PaymentAccess.isSelfCertified(dcContext);
                boolean hasWallet = WalletStore.hasWallet(dcContext);
                String name = partner.getDisplayName();
                String message =
                    activity.getString(
                            certified
                                ? R.string.payments_status_self_certified
                                : R.string.payments_status_self_not_certified)
                        + "\n\n"
                        + activity.getString(
                            hasWallet
                                ? R.string.payments_status_self_wallet
                                : R.string.payments_status_self_no_wallet)
                        + "\n\n"
                        + name
                        + ":\n"
                        + describe(activity, status, name)
                        + passportNote;
                AlertDialog.Builder builder =
                    new AlertDialog.Builder(activity)
                        .setTitle(R.string.payments_status_title)
                        .setMessage(message)
                        .setNegativeButton(R.string.close, null);
                if (!certified) {
                  builder.setPositiveButton(
                      R.string.key_certify_title,
                      (d, w) ->
                          activity.startActivity(new Intent(activity, KeyCertifyActivity.class)));
                }
                if (!hasWallet || certified) {
                  builder.setNeutralButton(
                      R.string.payments_open_wallet,
                      (d, w) -> activity.startActivity(new Intent(activity, WalletActivity.class)));
                }
                builder.show();
              });
        });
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
