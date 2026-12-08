package org.thoughtcrime.securesms.components;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import androidx.annotation.NonNull;
import org.thoughtcrime.securesms.ConversationListActivity;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.agents.AgentsActivity;
import org.thoughtcrime.securesms.payments.WalletActivity;
import org.thoughtcrime.securesms.util.ViewUtil;

/**
 * The bottom navigation of the main screens, see the layout {@code eid_bottom_nav}: the chats and
 * the wallet and the AI agent.
 */
public final class EidBottomNav {

  public enum Tab {
    CONTACTS,
    PAYMENTS,
    AGENTS
  }

  private EidBottomNav() {}

  /**
   * Wires the navigation included in the layout of the activity.
   *
   * @param selected the tab the activity shows
   */
  public static void setup(@NonNull Activity activity, @NonNull Tab selected) {
    View nav = activity.findViewById(R.id.eid_bottom_nav);
    if (nav == null) {
      return;
    }
    // keep the navigation above the system bar
    ViewUtil.applyWindowInsetsAsMargin(nav, true, false, true, true);

    View contacts = nav.findViewById(R.id.eid_nav_contacts);
    View payments = nav.findViewById(R.id.eid_nav_payments);
    contacts.setSelected(selected == Tab.CONTACTS);
    payments.setSelected(selected == Tab.PAYMENTS);
    View agents = nav.findViewById(R.id.eid_nav_agents);
    agents.setSelected(selected == Tab.AGENTS);

    contacts.setOnClickListener(
        v -> {
          if (selected != Tab.CONTACTS) {
            Intent intent = new Intent(activity, ConversationListActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            activity.startActivity(intent);
            activity.finish();
            activity.overridePendingTransition(0, 0);
          }
        });
    payments.setOnClickListener(
        v -> {
          if (selected != Tab.PAYMENTS) {
            open(activity, selected, WalletActivity.class);
          }
        });
    agents.setOnClickListener(
        v -> {
          // the agent listens at the own address: talking to it is writing to oneself
          AgentsActivity.openChat(activity);
        });
  }

  /** Opens another main screen; only the chats stay below it. */
  private static void open(
      @NonNull Activity activity, @NonNull Tab selected, @NonNull Class<?> target) {
    activity.startActivity(new Intent(activity, target));
    if (selected != Tab.CONTACTS) {
      activity.finish();
    }
    activity.overridePendingTransition(0, 0);
  }
}
