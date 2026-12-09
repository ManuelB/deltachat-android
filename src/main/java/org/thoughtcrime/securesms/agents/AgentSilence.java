package org.thoughtcrime.securesms.agents;

/**
 * Decides when the chat with the agent offers the model on the device: a message of the user that
 * nobody answered.
 *
 * <p>The app cannot know whether an agent reads the mailbox at all, so silence is all there is to
 * go by. The offer is made late enough for an agent that has to think, and it goes away as soon as
 * an answer arrives.
 */
public final class AgentSilence {
  /** How long an agent may take before the model on the device is offered. */
  public static final long PATIENCE_MS = 30_000;

  /** There is nothing to offer: the last message is no unanswered question of the user. */
  public static final long NEVER = -1;

  private AgentSilence() {}

  /**
   * @param writtenHere whether the last message of the chat was written on this device. An agent
   *     writes from the address of the user, so its answers are outgoing messages as well; but they
   *     were received, and what the user wrote here was not.
   * @param question whether that message is a plain text the user typed: no file, no forwarded or
   *     saved message, no note of the app
   * @param sentAtMs when that message was written
   * @return after how many milliseconds the offer is due; 0 if it is due, {@link #NEVER} if the
   *     last message needs no answer
   */
  public static long offerDueIn(boolean writtenHere, boolean question, long sentAtMs, long nowMs) {
    if (!writtenHere || !question) {
      return NEVER;
    }
    long waited = nowMs - sentAtMs;
    if (waited < 0) {
      // the clock was set back: wait as for a message written just now
      return PATIENCE_MS;
    }
    return Math.max(0, PATIENCE_MS - waited);
  }
}
