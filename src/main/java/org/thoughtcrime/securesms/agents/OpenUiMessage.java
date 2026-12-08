package org.thoughtcrime.securesms.agents;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds a program in OpenUI Lang in the text of a message, as an agent sends it: the whole text, a
 * fenced block of code within prose, or a stored message with the markers of the message protocol
 * of OpenUI Lang 1.0.
 */
public final class OpenUiMessage {
  private static final String MARKER_CONTENT = "]]>openui:content";
  private static final String MARKER_CONTEXT = "]]>openui:context";
  private static final String MARKER_END = "]]>openui:end";

  /** A fenced block of code, with an optional name of the language. */
  private static final Pattern FENCE =
      Pattern.compile(
          "(?ms)^[ \\t]*```[ \\t]*([A-Za-z0-9_-]*)[ \\t]*\\r?\\n(.*?)^[ \\t]*```[ \\t]*$");

  /** The entry statement: every program this app renders has one. */
  private static final Pattern ROOT = Pattern.compile("(?m)^[ \\t]*root[ \\t]*=[ \\t]*\\S");

  /** The text around the program, may be empty. */
  public final @NonNull String prose;

  public final @NonNull String program;

  private OpenUiMessage(@NonNull String prose, @NonNull String program) {
    this.prose = prose.trim();
    this.program = program.trim();
  }

  private static boolean isProgram(@NonNull String text) {
    return ROOT.matcher(text).find();
  }

  /** The extension of files with a program. */
  public static final String FILE_EXTENSION = ".openui";

  /** Larger files are not read: a screen is a few kilobytes. */
  private static final long MAX_FILE_SIZE = 256 * 1024;

  /**
   * Returns the program of an attached file whose name ends with {@link #FILE_EXTENSION}.
   *
   * @param text the text of the message, shown above the program
   * @return null if the file is not a program or cannot be read
   */
  public static @Nullable OpenUiMessage ofFile(
      @Nullable String filename, @Nullable String path, @Nullable String text) {
    if (filename == null
        || path == null
        || !filename.toLowerCase(java.util.Locale.ROOT).endsWith(FILE_EXTENSION)) {
      return null;
    }
    java.io.File file = new java.io.File(path);
    if (!file.isFile() || file.length() > MAX_FILE_SIZE) {
      return null;
    }
    try (java.io.InputStream in = new java.io.FileInputStream(file)) {
      java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int read;
      while ((read = in.read(buffer)) > 0) {
        out.write(buffer, 0, read);
      }
      String content = new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
      OpenUiMessage found = find(content);
      // the file is the program; a file with prose around a program is taken apart as a message
      String program = found != null ? found.program : content;
      if (program.trim().isEmpty()) {
        return null;
      }
      return new OpenUiMessage(text == null ? "" : text, program);
    } catch (java.io.IOException e) {
      return null;
    }
  }

  /** Returns the program of the text and the prose around it, null if there is no program. */
  public static @Nullable OpenUiMessage find(@Nullable String text) {
    if (text == null || text.length() < 8 || !text.contains("root")) {
      return null;
    }
    // stored messages: the last section of content counts, host data and the end are dropped
    int content = text.lastIndexOf(MARKER_CONTENT);
    if (content >= 0) {
      text = text.substring(content + MARKER_CONTENT.length());
    }
    for (String marker : new String[] {MARKER_CONTEXT, MARKER_END}) {
      int index = text.indexOf(marker);
      if (index >= 0) {
        text = text.substring(0, index);
      }
    }

    Matcher fence = FENCE.matcher(text);
    while (fence.find()) {
      if (isProgram(fence.group(2))) {
        String prose = text.substring(0, fence.start()) + text.substring(fence.end());
        return new OpenUiMessage(prose, fence.group(2));
      }
    }
    // without a fence, the program starts at its first statement and takes the rest
    Matcher statement =
        Pattern.compile("(?m)^[ \\t]*[$A-Za-z_][A-Za-z0-9_]*[ \\t]*=[ \\t]*\\S").matcher(text);
    if (isProgram(text) && statement.find()) {
      return new OpenUiMessage(
          text.substring(0, statement.start()), text.substring(statement.start()));
    }
    return null;
  }
}
