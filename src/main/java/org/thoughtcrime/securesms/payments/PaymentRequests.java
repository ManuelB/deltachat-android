package org.thoughtcrime.securesms.payments;

import android.content.Context;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.b44t.messenger.DcContact;
import com.b44t.messenger.DcContext;
import com.b44t.messenger.DcMsg;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.payments.solana.SolanaPublicKey;

/**
 * Handles received payment requests: messages containing a {@link PaymentRequestLink}.
 *
 * <p>A request tells the wallet of the sender. Before the wallet is linked with the contact and can
 * be paid to, the request is verified: the message must be end-to-end encrypted and signed with the
 * key of the contact, and this key must be certified by Governikus. Otherwise, anyone could make
 * money go to their own wallet by sending a request with a faked sender.
 */
public final class PaymentRequests {
  private static final String TAG = PaymentRequests.class.getSimpleName();

  /** Number of newest messages of a chat that are searched for a clicked link. */
  private static final int MAX_MESSAGES_TO_SEARCH = 500;

  /** Result of verifying a request. */
  public enum Verdict {
    /** The request is authentic; the wallet is linked with the contact. */
    VERIFIED,
    /** The own key is not certified by Governikus: payments are not available. */
    SELF_NOT_CERTIFIED,
    /** The message is not end-to-end encrypted and signed. */
    NOT_SIGNED,
    /** The key of the sender is not certified by Governikus. */
    SENDER_NOT_CERTIFIED,
    /** The request was sent by oneself. */
    OWN_REQUEST,
    /** The message does not contain a valid request for EURC. */
    NO_REQUEST
  }

  /** A received request together with the result of its verification. */
  public static final class Received {
    public final @NonNull Verdict verdict;
    public final @Nullable PaymentRequestLink link;
    public final @Nullable DcContact sender;

    Received(
        @NonNull Verdict verdict, @Nullable PaymentRequestLink link, @Nullable DcContact sender) {
      this.verdict = verdict;
      this.link = link;
      this.sender = sender;
    }
  }

  private PaymentRequests() {}

  /**
   * Verifies the request in the given message and, if it is authentic, links the wallet with the
   * sender.
   */
  public static @NonNull Received verifyAndLink(@NonNull DcContext dcContext, @NonNull DcMsg msg) {
    PaymentRequestLink link = PaymentRequestLink.findIn(msg.getText());
    if (link == null) {
      return new Received(Verdict.NO_REQUEST, null, null);
    }
    if (msg.isOutgoing()) {
      return new Received(Verdict.OWN_REQUEST, link, null);
    }
    DcContact sender = dcContext.getContact(msg.getFromId());
    if (!PaymentAccess.isSelfCertified(dcContext)) {
      return new Received(Verdict.SELF_NOT_CERTIFIED, link, sender);
    }
    // The padlock tells that the core decrypted the message and verified its signature
    // with the key of the sender; key-contacts are identified by that key.
    if (msg.showPadlock() == 0 || !sender.isKeyContact()) {
      return new Received(Verdict.NOT_SIGNED, link, sender);
    }
    if (!PaymentAccess.isPaymentPartner(sender)) {
      return new Received(Verdict.SENDER_NOT_CERTIFIED, link, sender);
    }

    SolanaPublicKey known = WalletStore.getContactWallet(dcContext, sender.getId());
    if (!link.recipient.equals(known)) {
      WalletStore.setContactWallet(dcContext, sender.getId(), link.recipient);
      Log.i(TAG, "Linked wallet with contact " + sender.getId());
    }
    return new Received(Verdict.VERIFIED, link, sender);
  }

  /** Called for every incoming message: links wallets announced by authentic requests. */
  public static void onIncomingMessage(@NonNull Context context, int accountId, int msgId) {
    try {
      DcContext dcContext = DcHelper.getAccounts(context).getAccount(accountId);
      if (dcContext == null) {
        return;
      }
      DcMsg msg = dcContext.getMsg(msgId);
      String text = msg.getText();
      if (text == null || !text.contains(PaymentRequestLink.SCHEME + ":")) {
        return;
      }
      verifyAndLink(dcContext, msg);
    } catch (Exception e) {
      Log.w(TAG, "Cannot process payment request", e);
    }
  }

  /**
   * Finds the newest message of the chat that contains the given link, so that a clicked link can
   * be verified.
   */
  public static @Nullable DcMsg findMessageWithLink(
      @NonNull DcContext dcContext, int chatId, @NonNull String url) {
    int[] msgIds = dcContext.getChatMsgs(chatId, 0, 0);
    int oldest = Math.max(0, msgIds.length - MAX_MESSAGES_TO_SEARCH);
    for (int i = msgIds.length - 1; i >= oldest; i--) {
      DcMsg msg = dcContext.getMsg(msgIds[i]);
      String text = msg.getText();
      if (text != null && text.contains(url)) {
        return msg;
      }
    }
    return null;
  }
}
