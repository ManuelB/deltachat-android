package org.thoughtcrime.securesms.contacts;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.TooltipCompat;
import java.util.ArrayList;
import java.util.List;
import org.thoughtcrime.securesms.util.ViewUtil;

/** Shows the {@link ContactBadge}s of a contact as a row of small icons. */
public class ContactBadgesView extends LinearLayout {
  private static final int ICON_SIZE_DP = 18;
  private static final int ICON_SPACING_DP = 4;

  private final List<ContactBadge> badges = new ArrayList<>();

  public ContactBadgesView(Context context) {
    this(context, null);
  }

  public ContactBadgesView(Context context, @Nullable AttributeSet attrs) {
    super(context, attrs);
    setOrientation(HORIZONTAL);
  }

  public void setBadges(@NonNull List<ContactBadge> newBadges) {
    if (badges.equals(newBadges)) {
      return;
    }
    badges.clear();
    badges.addAll(newBadges);

    removeAllViews();
    int size = ViewUtil.dpToPx(getContext(), ICON_SIZE_DP);
    int spacing = ViewUtil.dpToPx(getContext(), ICON_SPACING_DP);
    for (ContactBadge badge : badges) {
      ImageView icon = new ImageView(getContext());
      icon.setImageResource(badge.icon);
      String description = getContext().getString(badge.description);
      icon.setContentDescription(description);
      TooltipCompat.setTooltipText(icon, description);
      LayoutParams params = new LayoutParams(size, size);
      if (getChildCount() > 0) {
        params.setMarginStart(spacing);
      }
      addView(icon, params);
    }
    setVisibility(badges.isEmpty() ? View.GONE : View.VISIBLE);
  }
}
