package org.thoughtcrime.securesms.agents;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class OpenUiMessageTest {

  @Test
  public void plainTextIsNoProgram() {
    assertNull(OpenUiMessage.find(null));
    assertNull(OpenUiMessage.find("Hallo"));
    assertNull(OpenUiMessage.find("The root = of all evil"));
    assertNull(OpenUiMessage.find("x = 5\ny = Stack([x])"));
    assertNull(OpenUiMessage.find("```\nls -la /root\n```"));
  }

  @Test
  public void wholeTextIsAProgram() {
    OpenUiMessage message = OpenUiMessage.find("root = Stack([a])\na = TextContent(\"Hi\")");
    assertNotNull(message);
    assertEquals("", message.prose);
    assertEquals("root = Stack([a])\na = TextContent(\"Hi\")", message.program);
  }

  @Test
  public void programAfterProse() {
    OpenUiMessage message =
        OpenUiMessage.find(
            "Hier ist die Übersicht:\n\n$open = false\nroot = Stack([a])\na = Tag(\"x\")");
    assertNotNull(message);
    assertEquals("Hier ist die Übersicht:", message.prose);
    assertEquals("$open = false\nroot = Stack([a])\na = Tag(\"x\")", message.program);
  }

  @Test
  public void fencedProgramWithinProse() {
    OpenUiMessage message =
        OpenUiMessage.find(
            "Bitte sehr:\n```openui\nroot = Stack([a])\na = Tag(\"x\")\n```\nNoch Fragen?");
    assertNotNull(message);
    assertEquals("Bitte sehr:\n\nNoch Fragen?", message.prose);
    assertEquals("root = Stack([a])\na = Tag(\"x\")", message.program);
  }

  @Test
  public void storedMessageWithMarkers() {
    OpenUiMessage message =
        OpenUiMessage.find(
            "]]>openui:content\nold\n]]>openui:content\nroot = Stack([])\n]]>openui:context\n{\"formState\":{}}\n]]>openui:end");
    assertNotNull(message);
    assertEquals("", message.prose);
    assertEquals("root = Stack([])", message.program);
  }

  @Test
  public void attachedFile() throws Exception {
    java.io.File file = java.io.File.createTempFile("dashboard", ".openui");
    try {
      java.nio.file.Files.write(
          file.toPath(), "// Finanzen\nroot = Stack([a])\na = Tag(\"ü\")\n".getBytes("UTF-8"));
      OpenUiMessage message = OpenUiMessage.ofFile("Dash.OpenUI", file.getPath(), "Bitte sehr");
      assertNotNull(message);
      assertEquals("Bitte sehr", message.prose);
      assertEquals("root = Stack([a])\na = Tag(\"ü\")", message.program);

      assertNull(OpenUiMessage.ofFile("notes.txt", file.getPath(), ""));
      assertNull(OpenUiMessage.ofFile("gone.openui", file.getPath() + ".missing", ""));
      assertNull(OpenUiMessage.ofFile(null, null, null));
    } finally {
      //noinspection ResultOfMethodCallIgnored
      file.delete();
    }
  }
}
