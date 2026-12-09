package org.thoughtcrime.securesms.agents;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;

/**
 * The model that comes with the device if it has one, another model otherwise. Which one it is, is
 * known after {@link #checkStatus}.
 */
public final class FirstUsableModel implements LocalModel {
  private final LocalModel preferred;
  private final @Nullable LocalModel other;
  private LocalModel used;

  public FirstUsableModel(@NonNull LocalModel preferred, @Nullable LocalModel other) {
    this.preferred = preferred;
    this.other = other;
    this.used = preferred;
  }

  @NonNull
  @Override
  public String name() {
    return used.name();
  }

  @Override
  public int maxPromptChars() {
    return used.maxPromptChars();
  }

  @Override
  public long downloadSize() {
    return used.downloadSize();
  }

  @Override
  public void checkStatus(@NonNull StatusListener listener) {
    preferred.checkStatus(
        status -> {
          if (status != Status.UNAVAILABLE || other == null) {
            used = preferred;
            listener.onStatus(status);
          } else {
            used = other;
            other.checkStatus(listener);
          }
        });
  }

  @Override
  public void download(@NonNull DownloadListener listener) {
    used.download(listener);
  }

  @Override
  public void answer(
      @NonNull String instruction,
      @NonNull List<LocalChat.Turn> turns,
      @NonNull AnswerListener listener) {
    used.answer(instruction, turns, listener);
  }

  @Override
  public void close() {
    preferred.close();
    if (other != null) {
      other.close();
    }
  }
}
