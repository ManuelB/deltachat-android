package org.thoughtcrime.securesms.agents;

import androidx.annotation.NonNull;
import java.util.List;

/**
 * A language model that runs on the device. Nothing the user writes to it leaves the device.
 *
 * <p>All listeners are called on the main thread, and not after {@link #close}. See {@code
 * LocalModels} for the model of a build.
 */
public interface LocalModel {
  enum Status {
    /** The device cannot run the model. */
    UNAVAILABLE,
    /** The device can run the model, but has to fetch it first, see {@link #download}. */
    DOWNLOADABLE,
    /** The model is being fetched. */
    DOWNLOADING,
    /** The model answers. */
    READY
  }

  interface StatusListener {
    void onStatus(@NonNull Status status);
  }

  interface DownloadListener {
    /**
     * @param bytes how much is there
     * @param total how much it will be, 0 if unknown
     */
    void onProgress(long bytes, long total);

    void onDone();

    void onError(@NonNull Exception e);
  }

  interface AnswerListener {
    /** Called while the model writes, with the whole answer so far. */
    void onText(@NonNull String answerSoFar);

    void onDone(@NonNull String answer);

    void onError(@NonNull Exception e);
  }

  /** The name of the model as the user knows it, e.g. "Gemini Nano". */
  @NonNull
  String name();

  /** How much of a conversation the model can read, see {@link LocalChat#recent}. */
  int maxPromptChars();

  /** How much has to be fetched before the model answers, in bytes; 0 if unknown. */
  long downloadSize();

  void checkStatus(@NonNull StatusListener listener);

  /** Fetches the model; only useful if the status is {@link Status#DOWNLOADABLE}. */
  void download(@NonNull DownloadListener listener);

  /**
   * Lets the model answer the last question of the conversation; one answer at a time.
   *
   * @param instruction what the model is told before the conversation
   * @param turns the conversation: it begins with the user and ends with the question to answer
   */
  void answer(
      @NonNull String instruction,
      @NonNull List<LocalChat.Turn> turns,
      @NonNull AnswerListener listener);

  /** Frees the model. Listeners are not called any more. */
  void close();
}
