package org.thoughtcrime.securesms.payments;

import android.content.Context;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.b44t.messenger.DcContact;
import com.b44t.messenger.DcContext;
import com.b44t.messenger.DcMsg;
import org.thoughtcrime.securesms.connect.DcHelper;

/**
 * Handles received payment requests: messages containing a {@link PaymentRequestLink}.
 *
 * <p>A request tells a wallet of the sender. It can only be paid if the message is end-to-end
 * encrypted and signed with the key of the contact; otherwise, anyone could make money go to their
 * own wallet by sending a request with a faked sender. Whether the sender is identified and proved
 * to own the wallet is judged separately, see {@link PartnerStatus}.
 */
public final class PaymentRequests {
  private static final String TAG = PaymentRequests.class.getSimpleName();

  /** Number of newest messages of a chat that are searched for a clicked link. */
  private static final int MAX_MESSAGES_TO_SEARCH = 500;

  /** Result of verifying a request. */
  public enum Verdict {
    /** The request was written by the owner of the key of the contact. */
    SIGNED,
    /** The message is not end-to-end encrypted and signed. */
    NOT_SIGNED,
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
   * Verifies the request in the given message. If it is signed and no wallet is known for the
   * sender yet, the wallet is linked with the sender as "not confirmed"; a link never replaces a
   * wallet the sender proved to own.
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
    // The padlock tells that the core decrypted the message and verified its signature
    // with the key of the sender; key-contacts are identified by that key.
    if (msg.showPadlock() == 0
        || !sender.isKeyContact()
        || sender.getId() <= DcContact.DC_CONTACT_ID_LAST_SPECIAL) {
      return new Received(Verdict.NOT_SIGNED, link, sender);
    }

    if (WalletStore.getContactWallet(dcContext, sender.getId()) == null) {
      WalletStore.setContactWallet(dcContext, sender.getId(), link.recipient, false);
      Log.i(TAG, "Linked unconfirmed wallet with contact " + sender.getId());
    }
    return new Received(Verdict.SIGNED, link, sender);
  }

  /** Called for every incoming message: links wallets mentioned in signed requests. */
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
