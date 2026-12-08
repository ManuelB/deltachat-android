package org.thoughtcrime.securesms.agents;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The AI agent of a profile: what it is for and how much it may spend without asking.
 *
 * <p>The agent is a set of rules so far: nothing in the app acts or pays on its own.
 */
public final class Agent {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  public enum Mode {
    /** Pays up to the limits without asking. */
    ACTIVE("active"),
    /** Asks before every payment. */
    ASK_ALWAYS("ask"),
    /** Does nothing. */
    PAUSED("paused");

    public final String id;

    Mode(String id) {
      this.id = id;
    }

    /** The mode with the ID; the careful one for an unknown ID. */
    public static @NonNull Mode of(@Nullable String id) {
      for (Mode mode : values()) {
        if (mode.id.equals(id)) {
          return mode;
        }
      }
      return ASK_ALWAYS;
    }
  }

  public final @NonNull String name;
  public final @NonNull String purpose;
  public final @NonNull Mode mode;

  /** The most the agent may pay at once without asking, in cents. */
  public final long limitPerPayment;

  /** The most the agent may pay in a month, in cents. */
  public final long limitPerMonth;

  public Agent(
      @NonNull String name,
      @NonNull String purpose,
      @NonNull Mode mode,
      long limitPerPayment,
      long limitPerMonth) {
    this.name = name;
    this.purpose = purpose;
    this.mode = mode;
    this.limitPerPayment = Math.max(0, limitPerPayment);
    this.limitPerMonth = Math.max(0, limitPerMonth);
  }

  public @NonNull Agent withMode(@NonNull Mode newMode) {
    return new Agent(name, purpose, newMode, limitPerPayment, limitPerMonth);
  }

  public @NonNull String toJson() {
    ObjectNode node = MAPPER.createObjectNode();
    node.put("name", name);
    node.put("purpose", purpose);
    node.put("mode", mode.id);
    node.put("limitPerPayment", limitPerPayment);
    node.put("limitPerMonth", limitPerMonth);
    return node.toString();
  }

  /** Reads what {@link #toJson()} wrote; null if there is nothing or it cannot be read. */
  public static @Nullable Agent fromJson(@Nullable String json) {
    if (json == null || json.isEmpty()) {
      return null;
    }
    try {
      JsonNode node = MAPPER.readTree(json);
      String name = node.path("name").asText("");
      if (name.isEmpty()) {
        return null;
      }
      return new Agent(
          name,
          node.path("purpose").asText(""),
          Mode.of(node.path("mode").asText()),
          node.path("limitPerPayment").asLong(0),
          node.path("limitPerMonth").asLong(0));
    } catch (Exception e) {
      return null;
    }
  }
}
