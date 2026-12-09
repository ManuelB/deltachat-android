package org.thoughtcrime.securesms.agents;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The conversation with the model on the device: what the user asked and what the model answered.
 *
 * <p>It never leaves the device: it is no chat of the messenger, it is neither sent nor synced, and
 * the agent that reads the mailbox does not see it.
 */
public final class LocalChat {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** Older turns are dropped: the model cannot read that much anyway. */
  static final int MAX_TURNS = 100;

  public static final class Turn {
    public final boolean fromUser;
    public final @NonNull String text;

    Turn(boolean fromUser, @NonNull String text) {
      this.fromUser = fromUser;
      this.text = text;
    }
  }

  private final List<Turn> turns = new ArrayList<>();

  public @NonNull List<Turn> turns() {
    return Collections.unmodifiableList(turns);
  }

  public boolean isEmpty() {
    return turns.isEmpty();
  }

  public void addQuestion(@NonNull String text) {
    add(true, text);
  }

  public void addAnswer(@NonNull String text) {
    add(false, text);
  }

  public void clear() {
    turns.clear();
  }

  /** Whether the last turn is a question the model has not answered. */
  public boolean awaitsAnswer() {
    return !turns.isEmpty() && turns.get(turns.size() - 1).fromUser;
  }

  private void add(boolean fromUser, String text) {
    turns.add(new Turn(fromUser, text));
    while (turns.size() > MAX_TURNS) {
      turns.remove(0);
    }
  }

  /**
   * The end of the conversation, as much as a model can read: whole turns, starting with a question
   * of the user and ending with the last one.
   *
   * <p>The last question is always part of it, cut at its end if it alone is too long.
   *
   * @param maxChars how long the texts may be together; models read a limited number of tokens
   */
  public @NonNull List<Turn> recent(int maxChars) {
    List<Turn> recent = new ArrayList<>();
    int budget = maxChars;
    for (int i = turns.size() - 1; i >= 0; i--) {
      Turn turn = turns.get(i);
      if (turn.text.length() > budget) {
        if (recent.isEmpty()) {
          // the question itself: better a part of it than nothing
          recent.add(new Turn(turn.fromUser, turn.text.substring(0, Math.max(0, budget))));
        }
        break;
      }
      budget -= turn.text.length();
      recent.add(0, turn);
    }
    // a conversation begins with the user
    while (recent.size() > 1 && !recent.get(0).fromUser) {
      recent.remove(0);
    }
    return recent;
  }

  public @NonNull String toJson() {
    ArrayNode array = MAPPER.createArrayNode();
    for (Turn turn : turns) {
      ObjectNode node = array.addObject();
      node.put("user", turn.fromUser);
      node.put("text", turn.text);
    }
    return array.toString();
  }

  /** Reads what {@link #toJson()} wrote; an empty conversation if it cannot be read. */
  public static @NonNull LocalChat fromJson(@Nullable String json) {
    LocalChat chat = new LocalChat();
    if (json == null || json.isEmpty()) {
      return chat;
    }
    try {
      JsonNode array = MAPPER.readTree(json);
      if (array != null && array.isArray()) {
        for (JsonNode node : array) {
          String text = node.path("text").asText("");
          if (!text.isEmpty()) {
            chat.add(node.path("user").asBoolean(false), text);
          }
        }
      }
    } catch (Exception e) {
      chat.clear();
    }
    return chat;
  }
}
