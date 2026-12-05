package org.thoughtcrime.securesms.payments;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.b44t.messenger.DcContact;
import com.b44t.messenger.DcContext;
import java.util.Arrays;

/**
 * Decides who may use payments: they are only available between people whose OpenPGP key is
 * certified by Governikus, i.e. whose name was confirmed with their ID card.
 */
public final class PaymentAccess {
  private static final String CERTIFIER_GOVERNIKUS = "governikus";

  private PaymentAccess() {}

  /** Whether the key of the contact is certified by Governikus. */
  public static boolean isCertified(@Nullable DcContact contact) {
    if (contact == null) {
      return false;
    }
    String certifiers = contact.getKeyCertifiers();
    return certifiers != null
        && Arrays.asList(certifiers.split(" ")).contains(CERTIFIER_GOVERNIKUS);
  }

  /** Whether the own key is certified by Governikus, the precondition for all payment functions. */
  public static boolean isSelfCertified(@NonNull DcContext dcContext) {
    return isCertified(dcContext.getContact(DcContact.DC_CONTACT_ID_SELF));
  }

  /**
   * Whether money can be exchanged with the contact: the contact must be identified by a key
   * (messages are end-to-end encrypted and signed) that is certified by Governikus.
   */
  public static boolean isPaymentPartner(@Nullable DcContact contact) {
    return contact != null
        && contact.getId() > DcContact.DC_CONTACT_ID_LAST_SPECIAL
        && contact.isKeyContact()
        && isCertified(contact);
  }
}
