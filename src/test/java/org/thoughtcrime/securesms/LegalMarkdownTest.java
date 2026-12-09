package org.thoughtcrime.securesms;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;

public class LegalMarkdownTest {
  @Test
  public void headingsParagraphsAndLists() {
    String html =
        LegalMarkdown.toHtml(
            "# Title\n\nLast updated\n\n## 1. Who\n\nfirst line\nsecond line\n\n"
                + "- one\n  more\n- **two** & <three>\n\nafter");
    assertEquals(
        "<h1>Title</h1>\n<p>Last updated</p>\n<h2>1. Who</h2>\n<p>first line second line</p>\n"
            + "<ul>\n<li>one more</li>\n<li><b>two</b> &amp; &lt;three&gt;</li>\n</ul>\n"
            + "<p>after</p>\n",
        html);
  }

  @Test
  public void lineBreaksAndLinks() {
    assertEquals(
        "<p>Company<br>Street 1<br>Town</p>\n",
        LegalMarkdown.toHtml("Company\\\nStreet 1\\\nTown\n"));
    assertEquals(
        "<p>see the <a href=\"privacy-policy.md\">privacy policy</a> and"
            + " <a href=\"https://example.org/a\">this</a>, not that</p>\n",
        LegalMarkdown.toHtml(
            "see the [privacy policy](privacy-policy.md) and [this](https://example.org/a),"
                + " not [that](javascript:alert)"));
  }

  /** The texts of the repository use nothing the converter does not know. */
  @Test
  public void textsOfTheRepository() throws Exception {
    for (String name : new String[] {"privacy-policy.md", "terms-of-service.md"}) {
      File file = new File(name);
      assertTrue(file.getAbsolutePath(), file.isFile());
      String html =
          LegalMarkdown.toHtml(
              new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
      assertTrue(name, html.startsWith("<h1>"));
      String text = html.replaceAll("<[^>]+>", "");
      assertFalse(name + " has Markdown left", text.matches("(?s).*(\\*\\*|\\]\\(|\\\\|^#).*"));
      // no provider of an exchange is named: the app says which one it hands over to
      assertFalse(name, text.toLowerCase().matches("(?s).*(moonpay|transak).*"));
    }
  }
}
