package org.thoughtcrime.securesms.agents;

import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.genai.common.DownloadCallback;
import com.google.mlkit.genai.common.FeatureStatus;
import com.google.mlkit.genai.common.GenAiException;
import com.google.mlkit.genai.prompt.Content;
import com.google.mlkit.genai.prompt.GenerateContentRequest;
import com.google.mlkit.genai.prompt.GenerateContentResponse;
import com.google.mlkit.genai.prompt.Generation;
import com.google.mlkit.genai.prompt.SystemInstruction;
import com.google.mlkit.genai.prompt.TextPart;
import com.google.mlkit.genai.prompt.java.GenerativeModelFutures;
import java.util.ArrayList;
import java.util.List;

/**
 * Gemini Nano, the model that newer devices come with. It belongs to the system (AICore), which
 * fetches it and runs it on the device; the app reaches it through ML Kit.
 *
 * <p>Only some devices have it, see <a
 * href="https://developers.google.com/ml-kit/genai">developers.google.com/ml-kit/genai</a>; on all
 * others the status is {@link Status#UNAVAILABLE}.
 */
public final class GeminiNanoModel implements LocalModel {
  private static final String TAG = GeminiNanoModel.class.getSimpleName();

  private final Handler main = new Handler(Looper.getMainLooper());
  private @Nullable GenerativeModelFutures model;
  private volatile boolean closed;

  /** Whether the library can be used at all; whether the device has the model is the status. */
  public static boolean isSupported() {
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O;
  }

  public GeminiNanoModel(@NonNull Context context) {
    if (isSupported()) {
      try {
        model = GenerativeModelFutures.from(Generation.INSTANCE.getClient());
      } catch (Exception e) {
        Log.w(TAG, "Gemini Nano cannot be used", e);
      }
    }
  }

  @NonNull
  @Override
  public String name() {
    return "Gemini Nano";
  }

  @Override
  public int maxPromptChars() {
    // question and answer share about 4000 tokens
    return 6000;
  }

  @Override
  public long downloadSize() {
    return 0;
  }

  @Override
  public void checkStatus(@NonNull StatusListener listener) {
    if (model == null) {
      post(() -> listener.onStatus(Status.UNAVAILABLE));
      return;
    }
    ListenableFuture<Integer> future = model.checkStatus();
    future.addListener(
        () -> {
          Status status = Status.UNAVAILABLE;
          try {
            switch (future.get()) {
              case FeatureStatus.AVAILABLE:
                status = Status.READY;
                break;
              case FeatureStatus.DOWNLOADING:
                status = Status.DOWNLOADING;
                break;
              case FeatureStatus.DOWNLOADABLE:
                status = Status.DOWNLOADABLE;
                break;
              default:
            }
          } catch (Exception e) {
            Log.w(TAG, "Gemini Nano is not available", e);
          }
          final Status result = status;
          post(() -> listener.onStatus(result));
        },
        Runnable::run);
  }

  @Override
  public void download(@NonNull DownloadListener listener) {
    if (model == null) {
      post(() -> listener.onError(new IllegalStateException("not available")));
      return;
    }
    final long[] total = new long[1];
    model.download(
        new DownloadCallback() {
          @Override
          public void onDownloadStarted(long bytesToDownload) {
            total[0] = bytesToDownload;
            post(() -> listener.onProgress(0, bytesToDownload));
          }

          @Override
          public void onDownloadProgress(long bytesDownloaded) {
            post(() -> listener.onProgress(bytesDownloaded, total[0]));
          }

          @Override
          public void onDownloadCompleted() {
            post(listener::onDone);
          }

          @Override
          public void onDownloadFailed(@NonNull GenAiException e) {
            post(() -> listener.onError(e));
          }
        });
  }

  @Override
  public void answer(
      @NonNull String instruction,
      @NonNull List<LocalChat.Turn> turns,
      @NonNull AnswerListener listener) {
    if (model == null) {
      post(() -> listener.onError(new IllegalStateException("not available")));
      return;
    }
    try {
      List<Content> conversation = new ArrayList<>();
      for (LocalChat.Turn turn : turns) {
        conversation.add(
            new Content.Builder()
                .role(turn.fromUser ? Content.Role.USER : Content.Role.MODEL)
                .addPart(new TextPart(turn.text))
                .build());
      }
      GenerateContentRequest.Builder request = new GenerateContentRequest.Builder(conversation);
      request.setSystemInstruction(new SystemInstruction(instruction));

      StringBuilder answer = new StringBuilder();
      ListenableFuture<GenerateContentResponse> future =
          model.generateContent(
              request.build(),
              piece -> {
                String soFar;
                synchronized (answer) {
                  soFar = answer.append(piece).toString();
                }
                post(() -> listener.onText(soFar));
              });
      future.addListener(
          () -> {
            try {
              future.get();
              String all;
              synchronized (answer) {
                all = answer.toString();
              }
              post(() -> listener.onDone(all));
            } catch (Exception e) {
              Throwable cause = e.getCause() == null ? e : e.getCause();
              post(
                  () ->
                      listener.onError(
                          cause instanceof Exception ? (Exception) cause : new Exception(cause)));
            }
          },
          Runnable::run);
    } catch (Exception e) {
      post(() -> listener.onError(e));
    }
  }

  private void post(Runnable runnable) {
    main.post(
        () -> {
          if (!closed) {
            runnable.run();
          }
        });
  }

  @Override
  public void close() {
    closed = true;
    if (model != null) {
      try {
        model.getGenerativeModel().close();
      } catch (Exception e) {
        Log.w(TAG, "Closing Gemini Nano failed", e);
      }
    }
  }
}
