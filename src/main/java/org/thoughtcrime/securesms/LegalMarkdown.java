package org.thoughtcrime.securesms;

import androidx.annotation.NonNull;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns the Markdown of the privacy policy and of the terms of service into HTML. It knows what
 * these texts use: headings, paragraphs, lists with "- ", a line break after a backslash at the end
 * of a line, bold text and links.
 */
public final class LegalMarkdown {
  private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)\\]\\(([^)\\s]+)\\)");
  private static final Pattern BOLD = Pattern.compile("\\*\\*([^*]+)\\*\\*");

  private LegalMarkdown() {}

  public static @NonNull String toHtml(@NonNull String markdown) {
    StringBuilder html = new StringBuilder();
    StringBuilder block = new StringBuilder();
    // what is open: "" for nothing, "p" for a paragraph, "li" for an item of a list
    String open = "";
    boolean inList = false;
    for (String line : (markdown + "\n").split("\n", -1)) {
      String trimmed = line.trim();
      boolean item = trimmed.startsWith("- ");
      boolean heading = trimmed.startsWith("#");
      boolean continues = !trimmed.isEmpty() && !item && !heading && !open.isEmpty();
      if (!continues) {
        // the block ends
        if (!open.isEmpty()) {
          html.append('<').append(open).append('>').append(inline(block.toString()));
          html.append("</").append(open).append(">\n");
          block.setLength(0);
          open = "";
        }
        if (inList && !item) {
          html.append("</ul>\n");
          inList = false;
        }
      }
      if (trimmed.isEmpty()) {
        continue;
      }
      if (heading) {
        int level = 0;
        while (level < trimmed.length() && trimmed.charAt(level) == '#') {
          level++;
        }
        level = Math.min(level, 6);
        html.append("<h").append(level).append('>');
        html.append(inline(trimmed.substring(level).trim()));
        html.append("</h").append(level).append(">\n");
      } else if (item) {
        if (!inList) {
          html.append("<ul>\n");
          inList = true;
        }
        open = "li";
        block.append(trimmed.substring(2));
      } else {
        if (open.isEmpty()) {
          open = "p";
        } else {
          block.append('\n');
        }
        block.append(trimmed);
      }
    }
    return html.toString();
  }

  /** The text of a block: escaped, with line breaks, bold text and links. */
  private static String inline(String text) {
    String escaped =
        text.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("\\\n", "<br>")
            .replace('\n', ' ');
    if (escaped.endsWith("\\")) {
      escaped = escaped.substring(0, escaped.length() - 1);
    }
    Matcher link = LINK.matcher(escaped);
    StringBuffer out = new StringBuffer();
    while (link.find()) {
      String url = link.group(2);
      // only addresses of the web, of mail and the other text; nothing that could run
      boolean allowed =
          url.startsWith("https://") || url.startsWith("mailto:") || url.matches("[a-z-]+\\.md");
      link.appendReplacement(
          out,
          Matcher.quoteReplacement(
              allowed ? "<a href=\"" + url + "\">" + link.group(1) + "</a>" : link.group(1)));
    }
    link.appendTail(out);
    return BOLD.matcher(out.toString()).replaceAll("<b>$1</b>");
  }
}
