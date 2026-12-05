package org.thoughtcrime.securesms.payments;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.b44t.messenger.DcContact;
import com.b44t.messenger.DcContext;
import java.util.Arrays;

/**
 * Tells whose OpenPGP key is certified by Governikus, i.e. whose name was confirmed with their ID
 * card. Payments are possible without, but the user is warned, see {@link PartnerStatus}.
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

  /** Whether the own key is certified by Governikus. */
  public static boolean isSelfCertified(@NonNull DcContext dcContext) {
    return isCertified(dcContext.getContact(DcContact.DC_CONTACT_ID_SELF));
  }
}
