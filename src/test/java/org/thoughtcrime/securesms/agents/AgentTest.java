package org.thoughtcrime.securesms.agents;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Locale;
import org.junit.Test;

public class AgentTest {

  @Test
  public void agentSurvivesStoring() {
    Agent agent = new Agent("Einkauf", "Kauft \"ein\"", Agent.Mode.ACTIVE, 5000, 20000);
    Agent read = Agent.fromJson(agent.toJson());
    assertNotNull(read);
    assertEquals("Einkauf", read.name);
    assertEquals("Kauft \"ein\"", read.purpose);
    assertEquals(Agent.Mode.ACTIVE, read.mode);
    assertEquals(5000, read.limitPerPayment);
    assertEquals(20000, read.limitPerMonth);
  }

  @Test
  public void brokenSettingsAreNoAgent() {
    assertNull(Agent.fromJson(null));
    assertNull(Agent.fromJson(""));
    assertNull(Agent.fromJson("{"));
    assertNull(Agent.fromJson("{\"purpose\":\"x\"}"));
  }

  @Test
  public void unknownModeIsTheCarefulOne() {
    assertEquals(Agent.Mode.ASK_ALWAYS, Agent.Mode.of("whatever"));
    assertEquals(Agent.Mode.ASK_ALWAYS, Agent.Mode.of(null));
    assertEquals(Agent.Mode.PAUSED, Agent.Mode.of("paused"));
  }

  @Test
  public void amounts() {
    assertEquals(6320, AgentProgram.parseEuro("63,20"));
    assertEquals(6320, AgentProgram.parseEuro("63.2 €"));
    assertEquals(5000, AgentProgram.parseEuro("50"));
    assertEquals(-1, AgentProgram.parseEuro("-5"));
    assertEquals(-1, AgentProgram.parseEuro("1.234,50"));
    assertEquals(-1, AgentProgram.parseEuro(""));
    assertEquals(-1, AgentProgram.parseEuro(null));
    assertEquals("63,20\u00a0€", AgentProgram.formatEuro(6320, Locale.GERMANY));
    assertEquals("200\u00a0€", AgentProgram.formatEuro(20000, Locale.GERMANY));
  }

  @Test
  public void textsCannotLeaveTheirString() {
    assertEquals("\"a\\\"b\\\\c\\nd\"", AgentProgram.quote("a\"b\\c\nd"));
  }

  @Test
  public void programOfAnAgent() {
    Agent agent = new Agent("Ein\"kauf", "x)\nroot = Stack([])", Agent.Mode.PAUSED, 5000, 20000);
    AgentProgram.Texts texts = new AgentProgram.Texts();
    texts.spentOfMonth = "%1$s von %2$s";
    String program = AgentProgram.build(agent, texts, Locale.GERMANY);
    // the texts of the user do not add statements
    assertEquals(7, program.split("\n").length);
    assertTrue(program.startsWith("root = Stack([status, limits, mode, manage, note]"));
    assertTrue(program.contains("$mode = \"paused\""));
    assertTrue(program.contains("CardHeader(\"Ein\\\"kauf\""));
    assertTrue(program.contains("Progress(0, 20000, \"0\u00a0€ von 200\u00a0€\")"));
    assertTrue(program.contains("@SetMode($mode)"));
  }

  @Test
  public void programWithoutAnAgent() {
    String program = AgentProgram.build(null, new AgentProgram.Texts(), Locale.GERMANY);
    assertTrue(program.startsWith("root = Stack([setup, note]"));
    assertTrue(program.contains("@EditAgent()"));
  }
}
