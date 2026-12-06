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

  public final @DrawableRes int icon;
  public final @StringRes int description;

  ContactBadge(@DrawableRes int icon, @StringRes int description) {
    this.icon = icon;
    this.description = description;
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
