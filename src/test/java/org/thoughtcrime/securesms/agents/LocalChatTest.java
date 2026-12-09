package org.thoughtcrime.securesms.agents;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class LocalChatTest {

  @Test
  public void offerWaitsForTheAgent() {
    long sent = 1_000_000;
    assertEquals(AgentSilence.PATIENCE_MS, AgentSilence.offerDueIn(true, true, sent, sent));
    assertEquals(
        AgentSilence.PATIENCE_MS - 10_000,
        AgentSilence.offerDueIn(true, true, sent, sent + 10_000));
    assertEquals(0, AgentSilence.offerDueIn(true, true, sent, sent + AgentSilence.PATIENCE_MS));
    assertEquals(0, AgentSilence.offerDueIn(true, true, sent, sent + 86_400_000));
  }

  @Test
  public void noOfferWithoutAnUnansweredQuestion() {
    long sent = 1_000_000;
    long later = sent + 86_400_000;
    // the agent answered
    assertEquals(AgentSilence.NEVER, AgentSilence.offerDueIn(false, true, sent, later));
    // a file, a saved message, a note of the app
    assertEquals(AgentSilence.NEVER, AgentSilence.offerDueIn(true, false, sent, later));
  }

  @Test
  public void clockSetBackWaitsAgain() {
    assertEquals(
        AgentSilence.PATIENCE_MS, AgentSilence.offerDueIn(true, true, 2_000_000, 1_000_000));
  }

  @Test
  public void conversationSurvivesStoring() {
    LocalChat chat = new LocalChat();
    chat.addQuestion("Was ist \"eID\"?");
    chat.addAnswer("Der Online-Ausweis.\nZweite Zeile.");
    LocalChat read = LocalChat.fromJson(chat.toJson());
    assertEquals(2, read.turns().size());
    assertTrue(read.turns().get(0).fromUser);
    assertEquals("Was ist \"eID\"?", read.turns().get(0).text);
    assertFalse(read.turns().get(1).fromUser);
    assertEquals("Der Online-Ausweis.\nZweite Zeile.", read.turns().get(1).text);
    assertFalse(read.awaitsAnswer());
  }

  @Test
  public void brokenStoreIsAnEmptyConversation() {
    assertTrue(LocalChat.fromJson(null).isEmpty());
    assertTrue(LocalChat.fromJson("").isEmpty());
    assertTrue(LocalChat.fromJson("[{").isEmpty());
    assertTrue(LocalChat.fromJson("{\"text\":\"x\"}").isEmpty());
  }

  @Test
  public void oldTurnsAreDropped() {
    LocalChat chat = new LocalChat();
    for (int i = 0; i < LocalChat.MAX_TURNS + 10; i++) {
      chat.addQuestion("q" + i);
    }
    assertEquals(LocalChat.MAX_TURNS, chat.turns().size());
    assertEquals("q10", chat.turns().get(0).text);
  }

  @Test
  public void modelReadsTheWholeShortConversation() {
    LocalChat chat = new LocalChat();
    chat.addQuestion("Hallo");
    chat.addAnswer("Guten Tag");
    chat.addQuestion("Wie spät ist es?");
    assertTrue(chat.awaitsAnswer());
    assertEquals(3, chat.recent(1000).size());
    assertEquals("Hallo", chat.recent(1000).get(0).text);
  }

  @Test
  public void modelReadsTheEndOfALongConversation() {
    LocalChat chat = new LocalChat();
    chat.addQuestion("eins");
    chat.addAnswer("zwei");
    chat.addQuestion("drei");
    chat.addAnswer("vier");
    chat.addQuestion("fünf");
    // "drei", "vier" and "fünf" fit
    List<LocalChat.Turn> recent = chat.recent(12);
    assertEquals(3, recent.size());
    assertEquals("drei", recent.get(0).text);
    // "vier" and "fünf" fit, but a conversation begins with the user
    recent = chat.recent(8);
    assertEquals(1, recent.size());
    assertEquals("fünf", recent.get(0).text);
    assertTrue(recent.get(0).fromUser);
  }

  @Test
  public void aQuestionTooLongAloneIsCut() {
    LocalChat chat = new LocalChat();
    chat.addQuestion("abcdefghijklmnopqrstuvwxyz");
    List<LocalChat.Turn> recent = chat.recent(10);
    assertEquals(1, recent.size());
    assertEquals("abcdefghij", recent.get(0).text);
  }
}
