package org.thoughtcrime.securesms.keys;

import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.MenuItem;
import android.widget.ImageView;
import android.widget.TextView;
import com.b44t.messenger.DcContact;
import java.util.Set;
import org.thoughtcrime.securesms.PassphraseRequiredActionBarActivity;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.contacts.ContactBadge;
import org.thoughtcrime.securesms.util.ThemeUtil;
import org.thoughtcrime.securesms.util.ViewUtil;

/**
 * Shows with which proofs the own identity is verified and leads to the ways to verify it: the
 * German ID card, an electronic passport and a Virginia driver's license.
 */
public class IdentityActivity extends PassphraseRequiredActionBarActivity {

  @Override
  protected void onCreate(Bundle bundle, boolean ready) {
    setContentView(R.layout.activity_identity);
    getSupportActionBar().setDisplayHomeAsUpEnabled(true);
    getSupportActionBar().setTitle("");
    ViewUtil.applyWindowInsets(findViewById(R.id.identity_scroll));

    findViewById(R.id.identity_id_card)
        .setOnClickListener(v -> startActivity(new Intent(this, KeyCertifyActivity.class)));
    findViewById(R.id.identity_passport)
        .setOnClickListener(v -> startActivity(new Intent(this, PassportCertifyActivity.class)));
    findViewById(R.id.identity_va)
        .setOnClickListener(v -> startActivity(new Intent(this, LicenseProofActivity.class)));
  }

  @Override
  public void onResume() {
    super.onResume();
    Set<ContactBadge.Identity> proofs =
        ContactBadge.identitiesOf(
            DcHelper.getContext(this).getContact(DcContact.DC_CONTACT_ID_SELF));

    ((TextView) findViewById(R.id.identity_status_title))
        .setText(
            proofs.isEmpty() ? R.string.eid_not_identified_title : R.string.eid_identified_short);
    ((TextView) findViewById(R.id.identity_status_summary))
        .setText(
            getString(
                R.string.eid_identity_proofs_x_of_y,
                proofs.size(),
                ContactBadge.Identity.values().length));
    ImageView statusIcon = findViewById(R.id.identity_status_icon);
    statusIcon.setImageResource(
        proofs.isEmpty() ? R.drawable.eid_ic_lock : R.drawable.eid_ic_check);

    bind(
        proofs.contains(ContactBadge.Identity.ID_CARD),
        R.id.identity_id_card_title,
        R.id.identity_id_card_summary,
        R.id.identity_id_card_state,
        R.string.eid_method_id_card,
        R.string.eid_identity_id_card_summary);
    bind(
        proofs.contains(ContactBadge.Identity.PASSPORT),
        R.id.identity_passport_title,
        R.id.identity_passport_summary,
        R.id.identity_passport_state,
        R.string.eid_method_passport,
        R.string.eid_identity_passport_summary);
    bind(
        proofs.contains(ContactBadge.Identity.US_VA_LICENSE),
        R.id.identity_va_title,
        R.id.identity_va_summary,
        R.id.identity_va_state,
        R.string.eid_method_va,
        R.string.eid_identity_va_summary);
  }

  private void bind(boolean proven, int title, int summary, int state, int name, int explain) {
    ((TextView) findViewById(title)).setText(name);
    ((TextView) findViewById(summary))
        .setText(proven ? getString(R.string.eid_identity_proven) : getString(explain));
    ImageView stateView = findViewById(state);
    stateView.setBackgroundResource(
        proven ? R.drawable.eid_dot_primary : R.drawable.eid_circle_outline_bg);
    stateView.setImageResource(proven ? R.drawable.eid_ic_check : R.drawable.eid_ic_chevron);
    stateView.setColorFilter(
        proven ? Color.WHITE : ThemeUtil.getThemedColor(this, R.attr.eid_text_muted));
  }

  @Override
  public boolean onOptionsItemSelected(MenuItem item) {
    if (item.getItemId() == android.R.id.home) {
      finish();
      return true;
    }
    return false;
  }
}
