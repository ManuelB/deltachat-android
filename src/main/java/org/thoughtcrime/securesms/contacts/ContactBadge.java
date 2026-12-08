package org.thoughtcrime.securesms.contacts;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.b44t.messenger.DcContact;
import com.b44t.messenger.DcContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.payments.PaymentAccess;
import org.thoughtcrime.securesms.payments.WalletStore;

/**
 * Small icons shown next to the name of a contact, telling what is known about the contact. The
 * order of the constants is the order in which the badges are shown.
 */
public enum ContactBadge {
  /**
   * The OpenPGP key of the contact is certified by Governikus (https://pgp.governikus.de), i.e. the
   * name on the key was confirmed using the online ID function of the German ID card.
   */
  GOVERNIKUS_CERTIFIED_KEY(
      R.drawable.ic_badge_certified_key, R.string.contact_badge_governikus_certified_key),

  /**
   * There is a zero-knowledge proof that the OpenPGP key of the contact belongs to the holder of a
   * Virginia driver's license or ID card, see {@link
   * org.thoughtcrime.securesms.keys.LicenseProofActivity}. Weaker than a certification by
   * Governikus: the proof shows access to the barcode of the card, not the possession of the card.
   */
  US_VA_LICENSE_PROOF(
      R.drawable.ic_badge_certified_key, R.string.contact_badge_us_va_license_proof),

  /**
   * The OpenPGP key of the contact is certified by an electronic passport: name and issuing state
   * were proven with the signature of the state on the chip, see docs/passport-certification.md.
   */
  PASSPORT_CERTIFIED_KEY(
      R.drawable.ic_badge_passport_certified_key, R.string.contact_badge_passport_certified_key),

  /**
   * The contact has a Solana wallet that EURC can be sent to.
   *
   * <p>Shown if a wallet is linked with the contact that the contact proved to own, see {@link
   * org.thoughtcrime.securesms.payments.PaymentIdentityExchange}. Wallets that were only mentioned
   * in a payment request do not count.
   */
  SOLANA_EURC_WALLET(
      R.drawable.ic_badge_solana_eurc_wallet, R.string.contact_badge_solana_eurc_wallet);

  /** ID of the certifier Governikus as used by the core. */
  private static final String CERTIFIER_GOVERNIKUS = "governikus";

  /** ID the core reports for keys with a proof of identity with a Virginia license. */
  private static final String CERTIFIER_US_VA_LICENSE = "us-va-license";

  public final @DrawableRes int icon;
  public final @StringRes int description;

  ContactBadge(@DrawableRes int icon, @StringRes int description) {
    this.icon = icon;
    this.description = description;
  }

  /** How the identity of a contact was verified, the strongest proof if there are several. */
  public enum Identity {
    /** Certified by Governikus with the online ID function of the German ID card. */
    ID_CARD(R.string.eid_tag_eid, R.string.eid_method_id_card),
    /** Certified with the chip of an electronic passport. */
    PASSPORT(R.string.eid_tag_passport, R.string.eid_method_passport),
    /** Proof with a Virginia driver's license or ID card. */
    US_VA_LICENSE(R.string.eid_tag_va, R.string.eid_method_va);

    /** A very short label to show next to the name. */
    public final @StringRes int tag;

    /** The name of the proof. */
    public final @StringRes int method;

    Identity(@StringRes int tag, @StringRes int method) {
      this.tag = tag;
      this.method = method;
    }
  }

  /** Returns how the identity of the contact was verified, null if it was not. */
  public static @Nullable Identity identityOf(@Nullable DcContact contact) {
    if (contact == null) {
      return null;
    }
    String certifiers = contact.getKeyCertifiers();
    if (certifiers == null || certifiers.isEmpty()) {
      return null;
    }
    List<String> certifierList = Arrays.asList(certifiers.split(" "));
    if (certifierList.contains(CERTIFIER_GOVERNIKUS)) {
      return Identity.ID_CARD;
    } else if (certifierList.contains(PaymentAccess.CERTIFIER_PASSPORT)) {
      return Identity.PASSPORT;
    } else if (certifierList.contains(CERTIFIER_US_VA_LICENSE)) {
      return Identity.US_VA_LICENSE;
    }
    return null;
  }

  /** Returns all the ways the identity of the contact was verified. */
  public static @NonNull java.util.Set<Identity> identitiesOf(@Nullable DcContact contact) {
    java.util.Set<Identity> identities = java.util.EnumSet.noneOf(Identity.class);
    String certifiers = contact == null ? null : contact.getKeyCertifiers();
    if (certifiers == null || certifiers.isEmpty()) {
      return identities;
    }
    List<String> certifierList = Arrays.asList(certifiers.split(" "));
    if (certifierList.contains(CERTIFIER_GOVERNIKUS)) {
      identities.add(Identity.ID_CARD);
    }
    if (certifierList.contains(PaymentAccess.CERTIFIER_PASSPORT)) {
      identities.add(Identity.PASSPORT);
    }
    if (certifierList.contains(CERTIFIER_US_VA_LICENSE)) {
      identities.add(Identity.US_VA_LICENSE);
    }
    return identities;
  }

  /** Returns the badges to show for the given contact. */
  public static @NonNull List<ContactBadge> of(
      @NonNull DcContext dcContext, @Nullable DcContact contact) {
    List<ContactBadge> badges = new ArrayList<>();
    if (contact == null) {
      return badges;
    }

    String certifiers = contact.getKeyCertifiers();
    List<String> certifierList =
        certifiers == null ? new ArrayList<>() : Arrays.asList(certifiers.split(" "));
    if (certifierList.contains(CERTIFIER_GOVERNIKUS)) {
      badges.add(GOVERNIKUS_CERTIFIED_KEY);
    } else if (certifierList.contains(CERTIFIER_US_VA_LICENSE)) {
      // the same icon as for Governikus, which is the stronger statement
      badges.add(US_VA_LICENSE_PROOF);
    }
    if (certifierList.contains(PaymentAccess.CERTIFIER_PASSPORT)) {
      badges.add(PASSPORT_CERTIFIED_KEY);
    }

    if (WalletStore.getContactWallet(dcContext, contact.getId()) != null
        && WalletStore.isContactWalletConfirmed(dcContext, contact.getId())) {
      badges.add(SOLANA_EURC_WALLET);
    }

    return badges;
  }
}
