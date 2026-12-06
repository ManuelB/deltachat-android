package org.thoughtcrime.securesms.payments;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;
import chat.delta.rpc.Rpc;
import chat.delta.rpc.RpcException;
import chat.delta.rpc.types.PassportAttestation;
import com.b44t.messenger.DcChat;
import com.b44t.messenger.DcContact;
import com.b44t.messenger.DcContext;
import com.b44t.messenger.DcMsg;
import java.util.LinkedHashSet;
import java.util.Set;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.keys.PassportCertifyActivity;
import org.thoughtcrime.securesms.payments.solana.SolanaKeypair;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;
import org.thoughtcrime.securesms.util.Util;

/**
 * Exchanges the payment data of the profile and its contacts automatically: whether the OpenPGP key
 * is certified and which wallet belongs to it. See docs/payment-identity-exchange.md.
 *
 * <p>The data travel in hidden messages that the core only accepts end-to-end encrypted and signed
 * (see {@link PaymentInfoMessage}); what is missing on this side is shown as a notice in the chat.
 *
 * <p>Methods marked as {@link WorkerThread} block and must not be called from the main thread.
 */
public final class PaymentIdentityExchange {
  private static final String TAG = PaymentIdentityExchange.class.getSimpleName();

  private static final String KEY_REQUESTED = "ui.payments.requested.";
  private static final String KEY_PENDING = "ui.payments.pending.";
  private static final String KEY_PENDING_CONTACTS = "ui.payments.pending_contacts";
  private static final String KEY_INFORMED = "ui.payments.informed.";
  private static final String KEY_INFORMED_CONTACTS = "ui.payments.informed_contacts";
  private static final String KEY_ANSWERED_TIME = "ui.payments.answered_time.";
  private static final String KEY_NOTICE_TIME = "ui.payments.notice_time.";
  private static final String KEY_LAST_INFO_TIME = "ui.payments.last_info_time.";
  private static final String KEY_PARTNER_STATE = "ui.payments.partner_state.";
  private static final String KEY_STATUS_NOTICE = "ui.payments.status_notice.";
  private static final String KEY_SELF_STATE = "ui.payments.self_state";

  /**
   * Time of creation of the passport attestation of the own key, empty if there is none. Set by
   * {@link #setSelfPassport}, so that the own state can be told without asking the core.
   */
  private static final String KEY_SELF_PASSPORT = "ui.payments.self_passport";

  /** The passport attestation, by its time of creation, that was sent to a contact last. */
  private static final String KEY_PASSPORT_SENT = "ui.payments.passport_sent.";

  /** A request is not repeated before this time, the contact may just be offline. */
  static final long REQUEST_INTERVAL_MS = 10 * 60 * 1000;

  /** At most one answer per contact in this time, so that nobody can make the app flood. */
  static final long ANSWER_INTERVAL_MS = 60 * 1000;

  /** The notice telling what is missing is shown at most once per chat in this time. */
  static final long NOTICE_INTERVAL_MS = 24 * 60 * 60 * 1000;

  /** How often to look for the answer to a request while waiting for it. */
  private static final long ANSWER_POLL_MS = 200;

  /** Whether the payment data of a contact are requested. */
  public enum Requested {
    /** Nothing is requested: nothing is missing or the contact cannot be asked. */
    NO,
    /** The data were requested recently, the answer is still missing. */
    EARLIER,
    /** The data were requested just now. */
    NOW
  }

  /** Everything changing the stored state of the exchange is serialized. */
  private static final Object LOCK = new Object();

  /** Accounts for which a check of the own data is scheduled, to coalesce bursts of events. */
  private static final Set<Integer> scheduledSelfChecks = new java.util.HashSet<>();

  private PaymentIdentityExchange() {}

  // Status of a contact

  /**
   * Finds out what is known about the contact.
   *
   * @param target the wallet from a payment link to judge, null to judge the wallet a payment to
   *     the contact would go to
   */
  @WorkerThread
  public static @NonNull PartnerStatus getStatus(
      @NonNull DcContext dcContext,
      @NonNull Rpc rpc,
      @Nullable DcContact contact,
      @Nullable SolanaPublicKey target) {
    boolean keyContact =
        contact != null
            && contact.getId() > DcContact.DC_CONTACT_ID_LAST_SPECIAL
            && contact.isKeyContact();
    SolanaPublicKey keyWallet = null;
    SolanaPublicKey stored = null;
    boolean confirmed = false;
    if (keyContact) {
      try {
        keyWallet =
            OpenPgpWalletKeys.contactAddress(rpc, dcContext.getAccountId(), contact.getId());
      } catch (Exception e) {
        // not an Ed25519 key or no key yet: there is no wallet belonging to the key
        Log.i(TAG, "No wallet for the key of the contact: " + e.getMessage());
      }
    }
    if (contact != null) {
      stored = WalletStore.getContactWallet(dcContext, contact.getId());
      confirmed = WalletStore.isContactWalletConfirmed(dcContext, contact.getId());
    }
    return PartnerStatus.evaluate(
        keyContact, PaymentAccess.isCertified(contact), keyWallet, stored, confirmed, target);
  }

  // Own data

  /** The own data as stored to notice changes: certification and wallet address. */
  private static @NonNull String selfState(@NonNull DcContext dcContext) {
    SolanaKeypair wallet = WalletStore.getKeypair(dcContext);
    String state =
        (PaymentAccess.isSelfCertified(dcContext) ? "1" : "0")
            + ":"
            + (wallet == null ? "" : wallet.getPublicKey().toBase58());
    // a new passport attestation has to be sent even if the key was certified before
    String passport = dcContext.getConfig(KEY_SELF_PASSPORT);
    return TextUtils.isEmpty(passport) ? state : state + ":" + passport;
  }

  /**
   * To be called when the own key was certified by a passport or the certification was removed.
   *
   * @param attestation the new attestation, null if there is none
   */
  public static void setSelfPassport(
      @NonNull Context context,
      @NonNull DcContext dcContext,
      @Nullable PassportAttestation attestation) {
    dcContext.setConfig(
        KEY_SELF_PASSPORT, attestation == null ? null : String.valueOf(attestation.created));
    onSelfStateMaybeChanged(context, dcContext.getAccountId());
  }

  /**
   * Sends the passport attestation of the own key to the chat if the contact does not have it yet.
   * The core of the receiver verifies it and stores it for the key of the sender.
   */
  @WorkerThread
  private static void sendPassportIfNeeded(
      @NonNull DcContext dcContext, @NonNull Rpc rpc, int chatId, int contactId) {
    String passport = dcContext.getConfig(KEY_SELF_PASSPORT);
    if (TextUtils.isEmpty(passport)
        || passport.equals(dcContext.getConfig(KEY_PASSPORT_SENT + contactId))) {
      return;
    }
    try {
      rpc.sendPassportAttestation(dcContext.getAccountId(), chatId);
      dcContext.setConfig(KEY_PASSPORT_SENT + contactId, passport);
    } catch (RpcException e) {
      Log.w(TAG, "Cannot send passport attestation", e);
    }
  }

  /**
   * Returns a line telling name and issuing state from the passport that certifies the key of the
   * contact, starting with an empty line; empty if the key is not certified by a passport.
   */
  @WorkerThread
  static @NonNull String passportNote(
      @NonNull Context context, @NonNull DcContext dcContext, @NonNull Rpc rpc, int contactId) {
    try {
      PassportAttestation attestation =
          rpc.getPassportAttestation(dcContext.getAccountId(), contactId);
      if (attestation == null) {
        return "";
      }
      return "\n\n"
          + context.getString(
              R.string.payments_status_passport,
              PassportCertifyActivity.displayName(attestation),
              PassportCertifyActivity.displayCountry(attestation.country));
    } catch (RpcException e) {
      Log.w(TAG, "Cannot get passport attestation", e);
      return "";
    }
  }

  /**
   * Sends the own data to the chat.
   *
   * @param id for requests, the ID of the request; for infos, the ID of the answered request or
   *     empty
   * @return false if the data cannot be sent, e.g. because the chat is not encrypted
   */
  @WorkerThread
  private static boolean send(
      @NonNull Context context,
      @NonNull DcContext dcContext,
      @NonNull Rpc rpc,
      int chatId,
      int contactId,
      @NonNull PaymentInfoMessage.Type type,
      @NonNull String id) {
    try {
      int accountId = dcContext.getAccountId();
      String fingerprint = rpc.getContactKeyFingerprint(accountId, DcContact.DC_CONTACT_ID_SELF);
      if (fingerprint == null) {
        return false;
      }
      String state = selfState(dcContext);
      PaymentInfoMessage message =
          PaymentInfoMessage.create(
              type,
              id,
              fingerprint,
              PaymentAccess.isSelfCertified(dcContext),
              WalletStore.getKeypair(dcContext));
      String text = context.getString(R.string.payments_exchange_msg) + "\n" + message.toUrl();
      // first, so that the receiver knows about the passport when it reads the info
      sendPassportIfNeeded(dcContext, rpc, chatId, contactId);
      rpc.sendPaymentInfo(accountId, chatId, text);
      dcContext.setConfig(KEY_INFORMED + contactId, state);
      addToList(dcContext, KEY_INFORMED_CONTACTS, contactId);
      return true;
    } catch (RpcException | IllegalArgumentException e) {
      Log.w(TAG, "Cannot send payment info", e);
      return false;
    }
  }

  // Requesting the data of a contact

  /**
   * Called when the user wants to send money to or request money from the contact: requests the
   * payment data of the contact if something is missing; otherwise makes sure the contact knows the
   * own data.
   *
   * @return whether the data of the contact are requested now or were requested recently
   */
  @WorkerThread
  public static @NonNull Requested requestIfNeeded(
      @NonNull Context context,
      @NonNull DcContext dcContext,
      @NonNull Rpc rpc,
      int chatId,
      @NonNull DcContact partner,
      @NonNull PartnerStatus status) {
    if (status.keyState == PartnerStatus.KeyState.NONE
        || !dcContext.getChat(chatId).isEncrypted()) {
      // answers could not be verified
      return Requested.NO;
    }
    synchronized (LOCK) {
      int contactId = partner.getId();
      // using payments in the chat is the consent to answer a request from a contact request
      String pending = dcContext.getConfig(KEY_PENDING + contactId);

      if (!status.needsExchange()) {
        if (!selfState(dcContext).equals(dcContext.getConfig(KEY_INFORMED + contactId))) {
          send(
              context,
              dcContext,
              rpc,
              chatId,
              contactId,
              PaymentInfoMessage.Type.INFO,
              pending == null ? "" : pending);
          clearPendingIfComplete(dcContext, contactId);
        }
        return Requested.NO;
      }

      long now = System.currentTimeMillis();
      String requested = dcContext.getConfig(KEY_REQUESTED + contactId);
      if (now - timeOf(requested) < REQUEST_INTERVAL_MS && timeOf(requested) <= now) {
        return Requested.EARLIER;
      }
      String id = PaymentInfoMessage.newId();
      if (!send(context, dcContext, rpc, chatId, contactId, PaymentInfoMessage.Type.REQUEST, id)) {
        return Requested.NO;
      }
      dcContext.setConfig(KEY_REQUESTED + contactId, id + ":" + now);
      clearPendingIfComplete(dcContext, contactId);
      return Requested.NOW;
    }
  }

  /** Whether the answer to a request sent to the contact is still missing. */
  public static boolean isAnswerMissing(@NonNull DcContext dcContext, int contactId) {
    return !TextUtils.isEmpty(dcContext.getConfig(KEY_REQUESTED + contactId));
  }

  /**
   * Waits for the answer to a request sent to the contact. Contacts that are online answer within a
   * few seconds, so that the user does not have to decide on outdated data.
   *
   * @return whether the answer arrived
   */
  @WorkerThread
  public static boolean awaitAnswer(@NonNull DcContext dcContext, int contactId, long timeoutMs) {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (isAnswerMissing(dcContext, contactId)) {
      if (System.currentTimeMillis() >= deadline) {
        return false;
      }
      try {
        Thread.sleep(ANSWER_POLL_MS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return false;
      }
    }
    return true;
  }

  /** The time from a stored "ID:TIME" value, 0 if there is none. */
  private static long timeOf(@Nullable String value) {
    if (value == null) {
      return 0;
    }
    try {
      return Long.parseLong(value.substring(value.indexOf(':') + 1));
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  private static long getLong(@NonNull DcContext dcContext, @NonNull String key) {
    return timeOf(dcContext.getConfig(key));
  }

  // Incoming messages

  /**
   * Called for {@link DcContext#DC_EVENT_INCOMING_PAYMENT_INFO}: the core received a hidden message
   * with payment data, end-to-end encrypted and signed.
   */
  public static void onIncomingPaymentInfo(
      @NonNull Context context, int accountId, int chatId, int msgId) {
    Context appContext = context.getApplicationContext();
    Util.runOnAnyBackgroundThread(
        () -> {
          try {
            DcContext dcContext = DcHelper.getAccounts(appContext).getAccount(accountId);
            if (dcContext != null) {
              process(appContext, dcContext, DcHelper.getRpc(appContext), chatId, msgId);
            }
          } catch (Exception e) {
            Log.w(TAG, "Cannot process payment info", e);
          }
        });
  }

  @WorkerThread
  private static void process(
      @NonNull Context context,
      @NonNull DcContext dcContext,
      @NonNull Rpc rpc,
      int chatId,
      int msgId)
      throws RpcException {
    DcMsg msg = dcContext.getMsg(msgId);
    // The padlock tells that the core decrypted the message and verified its signature
    // with the key of the sender; key-contacts are identified by that key.
    if (msg.isOutgoing() || msg.showPadlock() == 0) {
      return;
    }
    DcContact sender = dcContext.getContact(msg.getFromId());
    int contactId = sender.getId();
    if (contactId <= DcContact.DC_CONTACT_ID_LAST_SPECIAL
        || !sender.isKeyContact()
        || sender.isBlocked()) {
      return;
    }
    PaymentInfoMessage message = PaymentInfoMessage.findIn(msg.getText());
    if (message == null) {
      return;
    }
    int accountId = dcContext.getAccountId();
    String fingerprint = rpc.getContactKeyFingerprint(accountId, contactId);
    if (fingerprint == null || !fingerprint.equalsIgnoreCase(message.fingerprint)) {
      Log.w(TAG, "Payment info is not for the key of the sender");
      return;
    }

    synchronized (LOCK) {
      // an older message must not undo a newer one
      long sent = msg.getTimestamp();
      if (sent < getLong(dcContext, KEY_LAST_INFO_TIME + contactId)) {
        return;
      }
      dcContext.setConfig(KEY_LAST_INFO_TIME + contactId, String.valueOf(sent));

      if (message.wallet != null) {
        WalletStore.setContactWallet(dcContext, contactId, message.wallet, true);
      } else {
        WalletStore.removeContactWallet(dcContext, contactId);
      }

      if (message.type == PaymentInfoMessage.Type.REQUEST) {
        answer(context, dcContext, rpc, chatId, sender, message.id);
      }

      // Tell the result if the user is waiting for it or if it changed, e.g. because the
      // contact got their key certified in the meantime.
      PartnerStatus status = getStatus(dcContext, rpc, sender, null);
      String state = status + "/" + (status.target == null ? "" : status.target.toBase58());
      String previous = dcContext.getConfig(KEY_PARTNER_STATE + contactId);
      boolean waiting = !TextUtils.isEmpty(dcContext.getConfig(KEY_REQUESTED + contactId));
      boolean changed = !TextUtils.isEmpty(previous) && !state.equals(previous);
      dcContext.setConfig(KEY_PARTNER_STATE + contactId, state);
      if (waiting) {
        dcContext.setConfig(KEY_REQUESTED + contactId, null);
      }
      if (waiting || changed) {
        // The chat shows what is known now: a notice that is outdated, e.g. because the contact
        // created a wallet right after answering, would contradict the new one.
        int outdated = (int) getLong(dcContext, KEY_STATUS_NOTICE + contactId);
        if (outdated != 0) {
          dcContext.deleteMsgs(new int[] {outdated});
        }
        Integer notice =
            rpc.addPaymentNotice(
                accountId,
                chatId,
                context.getString(
                    R.string.payments_notice_received,
                    sender.getDisplayName(),
                    PaymentFlows.describe(context, status, sender.getDisplayName())
                        + passportNote(context, dcContext, rpc, contactId)));
        dcContext.setConfig(
            KEY_STATUS_NOTICE + contactId, notice == null ? null : String.valueOf(notice));
      }
    }
  }

  /** Answers the request of a contact and tells the user what is missing on this side. */
  @WorkerThread
  private static void answer(
      @NonNull Context context,
      @NonNull DcContext dcContext,
      @NonNull Rpc rpc,
      int chatId,
      @NonNull DcContact sender,
      @NonNull String requestId)
      throws RpcException {
    int contactId = sender.getId();
    DcChat chat = dcContext.getChat(chatId);
    boolean certified = PaymentAccess.isSelfCertified(dcContext);
    boolean hasWallet = WalletStore.hasWallet(dcContext);
    boolean complete = certified && hasWallet;
    long now = System.currentTimeMillis();

    // The wallet address is only told to accepted contacts.
    boolean accepted = !chat.isContactRequest() && chat.isEncrypted() && chat.canSend();
    long answered = getLong(dcContext, KEY_ANSWERED_TIME + contactId);
    boolean tooFast = now - answered < ANSWER_INTERVAL_MS && answered <= now;
    boolean sent = false;
    if (accepted && !tooFast) {
      sent =
          send(context, dcContext, rpc, chatId, contactId, PaymentInfoMessage.Type.INFO, requestId);
      dcContext.setConfig(KEY_ANSWERED_TIME + contactId, String.valueOf(now));
    }

    if (!sent || !complete) {
      // answer again when the data are complete
      dcContext.setConfig(KEY_PENDING + contactId, requestId);
      addToList(dcContext, KEY_PENDING_CONTACTS, contactId);
    } else {
      clearPending(dcContext, contactId);
    }

    if (accepted && !complete) {
      long noticed = getLong(dcContext, KEY_NOTICE_TIME + contactId);
      if (now - noticed >= NOTICE_INTERVAL_MS || noticed > now) {
        int text =
            !certified && !hasWallet
                ? R.string.payments_notice_need_both
                : !certified
                    ? R.string.payments_notice_need_cert
                    : R.string.payments_notice_need_wallet;
        rpc.addPaymentNotice(
            dcContext.getAccountId(), chatId, context.getString(text, sender.getDisplayName()));
        dcContext.setConfig(KEY_NOTICE_TIME + contactId, String.valueOf(now));
      }
    }
  }

  // Changes of the own data

  /**
   * To be called when the own data may have changed: the certification of the own key arrived, or a
   * wallet was created, imported or removed. Tells the user about a new certification and sends the
   * new data to everyone who is waiting for them or knows outdated ones.
   */
  public static void onSelfStateMaybeChanged(@NonNull Context context, int accountId) {
    Context appContext = context.getApplicationContext();
    synchronized (scheduledSelfChecks) {
      if (!scheduledSelfChecks.add(accountId)) {
        // the scheduled check will see the change as well
        return;
      }
    }
    Util.runOnAnyBackgroundThread(
        () -> {
          synchronized (scheduledSelfChecks) {
            scheduledSelfChecks.remove(accountId);
          }
          try {
            DcContext dcContext = DcHelper.getAccounts(appContext).getAccount(accountId);
            if (dcContext != null && dcContext.isConfigured() != 0) {
              updateSelfState(appContext, dcContext, DcHelper.getRpc(appContext));
            }
          } catch (Exception e) {
            Log.w(TAG, "Cannot update own payment data", e);
          }
        });
  }

  @WorkerThread
  private static void updateSelfState(
      @NonNull Context context, @NonNull DcContext dcContext, @NonNull Rpc rpc) {
    synchronized (LOCK) {
      String state = selfState(dcContext);
      String previous = dcContext.getConfig(KEY_SELF_STATE);
      if (state.equals(previous)) {
        return;
      }
      dcContext.setConfig(KEY_SELF_STATE, state);

      boolean certified = state.startsWith("1");
      if (certified && previous != null && previous.startsWith("0")) {
        // the certification arrived, e.g. by the e-mail of Governikus
        DcMsg msg = new DcMsg(dcContext, DcMsg.DC_MSG_TEXT);
        msg.setText(context.getString(R.string.payments_self_certified_device_msg));
        dcContext.addDeviceMsg(null, msg);
      }

      Set<Integer> contacts = new LinkedHashSet<>(getList(dcContext, KEY_PENDING_CONTACTS));
      contacts.addAll(getList(dcContext, KEY_INFORMED_CONTACTS));
      for (int contactId : contacts) {
        if (state.equals(dcContext.getConfig(KEY_INFORMED + contactId))) {
          clearPendingIfComplete(dcContext, contactId);
          continue;
        }
        DcContact contact = dcContext.getContact(contactId);
        int chatId = dcContext.getChatIdByContactId(contactId);
        if (chatId == 0 || contact.isBlocked() || !contact.isKeyContact()) {
          continue;
        }
        DcChat chat = dcContext.getChat(chatId);
        if (chat.isContactRequest() || !chat.isEncrypted() || !chat.canSend()) {
          continue;
        }
        String pending = dcContext.getConfig(KEY_PENDING + contactId);
        if (send(
            context,
            dcContext,
            rpc,
            chatId,
            contactId,
            PaymentInfoMessage.Type.INFO,
            pending == null ? "" : pending)) {
          clearPendingIfComplete(dcContext, contactId);
        }
      }
    }
  }

  // Stored lists

  private static void clearPendingIfComplete(@NonNull DcContext dcContext, int contactId) {
    if (PaymentAccess.isSelfCertified(dcContext) && WalletStore.hasWallet(dcContext)) {
      clearPending(dcContext, contactId);
    }
  }

  private static void clearPending(@NonNull DcContext dcContext, int contactId) {
    if (dcContext.getConfig(KEY_PENDING + contactId) != null) {
      dcContext.setConfig(KEY_PENDING + contactId, null);
    }
    Set<Integer> list = getList(dcContext, KEY_PENDING_CONTACTS);
    if (list.remove(contactId)) {
      setList(dcContext, KEY_PENDING_CONTACTS, list);
    }
  }

  private static @NonNull Set<Integer> getList(@NonNull DcContext dcContext, @NonNull String key) {
    Set<Integer> list = new LinkedHashSet<>();
    String value = dcContext.getConfig(key);
    if (!TextUtils.isEmpty(value)) {
      for (String item : value.split(",")) {
        try {
          list.add(Integer.parseInt(item));
        } catch (NumberFormatException e) {
          // ignore
        }
      }
    }
    return list;
  }

  private static void setList(
      @NonNull DcContext dcContext, @NonNull String key, @NonNull Set<Integer> list) {
    dcContext.setConfig(key, list.isEmpty() ? null : TextUtils.join(",", list));
  }

  private static void addToList(@NonNull DcContext dcContext, @NonNull String key, int contactId) {
    Set<Integer> list = getList(dcContext, key);
    if (list.add(contactId)) {
      setList(dcContext, key, list);
    }
  }
}
