package org.thoughtcrime.securesms.agents;

import androidx.annotation.NonNull;
import com.b44t.messenger.DcContext;

/**
 * Keeps the conversation with the model on the device in the settings of the profile: it is removed
 * with the profile and, unlike a chat, neither sent nor synced to other devices.
 */
public final class LocalChatStore {
  private static final String KEY_CHAT = "ui.eid.local_chat";
  private static final String KEY_DECLINED = "ui.eid.local_chat_declined";

  private LocalChatStore() {}

  public static @NonNull LocalChat get(@NonNull DcContext dcContext) {
    return LocalChat.fromJson(dcContext.getConfig(KEY_CHAT));
  }

  public static void set(@NonNull DcContext dcContext, @NonNull LocalChat chat) {
    dcContext.setConfig(KEY_CHAT, chat.isEmpty() ? null : chat.toJson());
  }

  /** The message of the chat with the agent for which the user did not want the offer, or 0. */
  public static int getDeclinedMsgId(@NonNull DcContext dcContext) {
    return dcContext.getConfigInt(KEY_DECLINED);
  }

  public static void setDeclinedMsgId(@NonNull DcContext dcContext, int msgId) {
    dcContext.setConfigInt(KEY_DECLINED, msgId);
  }
}
