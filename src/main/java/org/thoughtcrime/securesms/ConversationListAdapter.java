/*
 * Copyright (C) 2011 Whisper Systems
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package org.thoughtcrime.securesms;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;
import com.b44t.messenger.DcChat;
import com.b44t.messenger.DcChatlist;
import com.b44t.messenger.DcContext;
import com.b44t.messenger.DcLot;
import java.lang.ref.WeakReference;
import org.thoughtcrime.securesms.connect.DcHelper;
import org.thoughtcrime.securesms.contacts.ContactBadge;
import org.thoughtcrime.securesms.mms.GlideRequests;
import org.thoughtcrime.securesms.util.ViewUtil;

/**
 * A CursorAdapter for building a list of conversation threads.
 *
 * @author Moxie Marlinspike
 */
class ConversationListAdapter
    extends BaseConversationListAdapter<ConversationListAdapter.ViewHolder> {

  private static final int MESSAGE_TYPE_SWITCH_ARCHIVE = 1;
  private static final int MESSAGE_TYPE_THREAD = 2;
  private static final int MESSAGE_TYPE_INBOX_ZERO = 3;

  private final WeakReference<Context> context;
  private @NonNull DcContext dcContext;
  private @NonNull DcChatlist dcChatlist;
  private final @NonNull GlideRequests glideRequests;
  private final @NonNull LayoutInflater inflater;
  private final @Nullable ItemClickListener clickListener;

  protected static class ViewHolder extends RecyclerView.ViewHolder {
    public <V extends View & BindableConversationListItem> ViewHolder(final @NonNull V itemView) {
      super(itemView);
    }

    public BindableConversationListItem getItem() {
      return (BindableConversationListItem) itemView;
    }
  }

  /** Which chats of the chatlist are shown. */
  public enum Filter {
    ALL,
    /** Chats with a single contact whose identity is verified, e.g. with an eID. */
    VERIFIED,
    GROUPS
  }

  private @NonNull Filter filter = Filter.ALL;

  /** The positions in the chatlist of the chats shown, null if all are shown. */
  private @Nullable int[] shown;

  /** Returns the position in the chatlist of the item at the given position of the list. */
  private int index(int position) {
    return shown == null ? position : shown[position];
  }

  void setFilter(@NonNull Filter filter) {
    if (this.filter != filter) {
      this.filter = filter;
      applyFilter();
      notifyDataSetChanged();
    }
  }

  @NonNull
  Filter getFilter() {
    return filter;
  }

  private void applyFilter() {
    if (filter == Filter.ALL) {
      shown = null;
      return;
    }
    int count = dcChatlist.getCnt();
    int[] positions = new int[count];
    int used = 0;
    for (int i = 0; i < count; i++) {
      int chatId = dcChatlist.getChatId(i);
      if (chatId <= DcChat.DC_CHAT_ID_LAST_SPECIAL) {
        continue; // the link to the archive and hints are not chats
      }
      DcChat chat = dcContext.getChat(chatId);
      boolean matches;
      if (filter == Filter.GROUPS) {
        matches = chat.isMultiUser();
      } else {
        matches = false;
        if (!chat.isMultiUser() && !chat.isSelfTalk() && !chat.isDeviceTalk()) {
          int[] contacts = dcContext.getChatContacts(chatId);
          matches =
              contacts.length == 1
                  && ContactBadge.identityOf(dcContext.getContact(contacts[0])) != null;
        }
      }
      if (matches) {
        positions[used++] = i;
      }
    }
    shown = java.util.Arrays.copyOf(positions, used);
  }

  @Override
  public int getItemCount() {
    return shown == null ? dcChatlist.getCnt() : shown.length;
  }

  @Override
  public long getItemId(int i) {
    return dcChatlist.getChatId(index(i));
  }

  ConversationListAdapter(
      @NonNull Context context,
      @NonNull GlideRequests glideRequests,
      @Nullable ItemClickListener clickListener) {
    super();
    this.context = new WeakReference<>(context);
    this.glideRequests = glideRequests;
    this.dcContext = DcHelper.getContext(context);
    this.dcChatlist = new DcChatlist(0, 0);
    this.inflater = LayoutInflater.from(context);
    this.clickListener = clickListener;
    setHasStableIds(true);
  }

  @NonNull
  @Override
  public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
    if (viewType == MESSAGE_TYPE_SWITCH_ARCHIVE) {
      final ConversationListItem item =
          (ConversationListItem)
              inflater.inflate(R.layout.conversation_list_item_view, parent, false);
      item.getLayoutParams().height = ViewUtil.dpToPx(54);
      item.findViewById(R.id.subject).setVisibility(View.GONE);
      item.findViewById(R.id.date).setVisibility(View.GONE);
      item.setOnClickListener(
          v -> {
            if (clickListener != null) clickListener.onSwitchToArchive();
          });

      return new ViewHolder(item);
    } else if (viewType == MESSAGE_TYPE_INBOX_ZERO) {
      return new ViewHolder(
          (ConversationListItemInboxZero)
              inflater.inflate(R.layout.conversation_list_item_inbox_zero, parent, false));
    } else {
      final ConversationListItem item =
          (ConversationListItem)
              inflater.inflate(R.layout.conversation_list_item_view, parent, false);

      item.setOnClickListener(
          view -> {
            if (clickListener != null) clickListener.onItemClick(item);
          });

      item.setOnLongClickListener(
          view -> {
            if (clickListener != null) clickListener.onItemLongClick(item);
            return true;
          });

      return new ViewHolder(item);
    }
  }

  @Override
  public void onBindViewHolder(@NonNull ViewHolder viewHolder, int i) {
    Context context = this.context.get();
    if (context == null) {
      return;
    }

    DcChat chat = dcContext.getChat(dcChatlist.getChatId(index(i)));
    DcLot summary = dcChatlist.getSummary(index(i), chat);
    viewHolder
        .getItem()
        .bind(
            DcHelper.getThreadRecord(context, summary, chat),
            dcChatlist.getMsgId(index(i)),
            summary,
            glideRequests,
            batchSet,
            batchMode);
  }

  @Override
  public int getItemViewType(int i) {
    int chatId = dcChatlist.getChatId(index(i));

    if (chatId == DcChat.DC_CHAT_ID_ARCHIVED_LINK) {
      return MESSAGE_TYPE_SWITCH_ARCHIVE;
    } else if (chatId == DcChat.DC_CHAT_ID_ALLDONE_HINT) {
      return MESSAGE_TYPE_INBOX_ZERO;
    } else {
      return MESSAGE_TYPE_THREAD;
    }
  }

  @Override
  public void selectAllThreads() {
    for (int i = 0; i < getItemCount(); i++) {
      long threadId = dcChatlist.getChatId(index(i));
      if (threadId > DcChat.DC_CHAT_ID_LAST_SPECIAL) {
        batchSet.add(threadId);
      }
    }
    notifyDataSetChanged();
  }

  interface ItemClickListener {
    void onItemClick(ConversationListItem item);

    void onItemLongClick(ConversationListItem item);

    void onSwitchToArchive();
  }

  void changeData(@Nullable DcChatlist chatlist) {
    Context context = this.context.get();
    if (context == null) {
      return;
    }
    if (chatlist == null) {
      dcChatlist = new DcChatlist(0, 0);
    } else {
      dcChatlist = chatlist;
      dcContext = DcHelper.getContext(context);
    }
    applyFilter();
    notifyDataSetChanged();
  }
}
