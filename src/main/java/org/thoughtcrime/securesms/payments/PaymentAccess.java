package org.thoughtcrime.securesms.payments;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.b44t.messenger.DcContact;
import com.b44t.messenger.DcContext;
import java.util.Arrays;

/**
 * Tells whose OpenPGP key is certified, i.e. whose name was confirmed with their ID card by
 * Governikus or with the chip of their passport. Payments are possible without, but the user is
 * warned, see {@link PartnerStatus}.
 */
public final class PaymentAccess {
  private static final String CERTIFIER_GOVERNIKUS = "governikus";

  /** ID the core reports for keys certified by a passport, see docs/passport-certification.md. */
  public static final String CERTIFIER_PASSPORT = "passport";

  private PaymentAccess() {}

  /** Whether the key of the contact is certified by Governikus or by a passport. */
  public static boolean isCertified(@Nullable DcContact contact) {
    if (contact == null) {
      return false;
    }
    String certifiers = contact.getKeyCertifiers();
    if (certifiers == null) {
      return false;
    }
    java.util.List<String> list = Arrays.asList(certifiers.split(" "));
    return list.contains(CERTIFIER_GOVERNIKUS) || list.contains(CERTIFIER_PASSPORT);
  }

  /** Whether the own key is certified by Governikus or by a passport. */
  public static boolean isSelfCertified(@NonNull DcContext dcContext) {
    return isCertified(dcContext.getContact(DcContact.DC_CONTACT_ID_SELF));
  }
}
