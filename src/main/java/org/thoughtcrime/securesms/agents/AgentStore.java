package org.thoughtcrime.securesms.agents;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.b44t.messenger.DcContext;

/** Keeps the agent of a profile in the settings of the profile. */
public final class AgentStore {
  private static final String KEY_AGENT = "ui.eid.agent";

  private AgentStore() {}

  public static @Nullable Agent get(@NonNull DcContext dcContext) {
    return Agent.fromJson(dcContext.getConfig(KEY_AGENT));
  }

  public static void set(@NonNull DcContext dcContext, @Nullable Agent agent) {
    dcContext.setConfig(KEY_AGENT, agent == null ? null : agent.toJson());
  }
}
