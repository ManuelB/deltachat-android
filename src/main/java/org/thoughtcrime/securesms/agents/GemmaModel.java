package org.thoughtcrime.securesms.agents;

import android.app.ActivityManager;
import android.app.DownloadManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.text.format.Formatter;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.google.ai.edge.litertlm.Backend;
import com.google.ai.edge.litertlm.Content;
import com.google.ai.edge.litertlm.Contents;
import com.google.ai.edge.litertlm.Conversation;
import com.google.ai.edge.litertlm.ConversationConfig;
import com.google.ai.edge.litertlm.Engine;
import com.google.ai.edge.litertlm.EngineConfig;
import com.google.ai.edge.litertlm.Message;
import com.google.ai.edge.litertlm.MessageCallback;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.thoughtcrime.securesms.R;
import org.thoughtcrime.securesms.util.Hex;

/**
 * Gemma 4 of Google, run on the device by LiteRT-LM. For devices without a model of their own, see
 * {@code LocalModels}.
 *
 * <p>The app does not contain the model: it is 2.6 GB. It is fetched once, when the user asks for
 * it, from the place Google's documentation names, and checked against the checksum below. Fetching
 * tells that server only that someone fetches the file. After that the model works without network.
 */
public final class GemmaModel implements LocalModel {
  private static final String TAG = GemmaModel.class.getSimpleName();

  private static final String NAME = "Gemma 4";
  private static final String FILE = "gemma-4-E2B-it.litertlm";

  /** A fixed revision: the file cannot change without the checksum below telling. */
  private static final String URL =
      "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/"
          + "2e12bfd869b2962984f97a1f2a26807316d534cc/"
          + FILE;

  private static final long SIZE = 2_588_147_712L;
  private static final String SHA256 =
      "181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c";

  /** The model takes about 2 GB of memory; devices with less than 6 GB would close other apps. */
  private static final long MIN_MEMORY = 5_000_000_000L;

  /** What shall stay free on the device after the model was fetched. */
  private static final long SPARE_SPACE = 500_000_000L;

  private static final String PREFS = "local_model";
  private static final String PREF_DOWNLOAD_ID = "gemma_download_id";

  private final Context context;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final ExecutorService executor = Executors.newSingleThreadExecutor();
  private volatile boolean closed;
  private @Nullable Engine engine; // only used on the executor

  /** The conversation the model is answering in. */
  private volatile @Nullable Conversation conversation;

  public GemmaModel(@NonNull Context context) {
    this.context = context.getApplicationContext();
  }

  /** Whether the device can run the model: a 64-bit processor, enough memory, a place for it. */
  public static boolean isSupported(@NonNull Context context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N || !Process.is64Bit()) {
      return false;
    }
    List<String> abis = Arrays.asList(Build.SUPPORTED_64_BIT_ABIS);
    if (!abis.contains("arm64-v8a") && !abis.contains("x86_64")) {
      return false;
    }
    ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
    ActivityManager manager = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
    if (manager == null) {
      return false;
    }
    manager.getMemoryInfo(memory);
    return memory.totalMem >= MIN_MEMORY && context.getExternalFilesDir(null) != null;
  }

  @NonNull
  @Override
  public String name() {
    return NAME;
  }

  @Override
  public int maxPromptChars() {
    // about 2000 tokens: more makes a phone think for a long time before the first word
    return 6000;
  }

  @Override
  public long downloadSize() {
    return SIZE;
  }

  private File modelFile() {
    return new File(context.getExternalFilesDir(null), FILE);
  }

  /** What is being fetched; it gets the name of the model once it is complete and checked. */
  private File partFile() {
    return new File(context.getExternalFilesDir(null), FILE + ".part");
  }

  private SharedPreferences prefs() {
    return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
  }

  @Override
  public void checkStatus(@NonNull StatusListener listener) {
    executor.execute(
        () -> {
          Status status = status();
          post(() -> listener.onStatus(status));
        });
  }

  private Status status() {
    if (!isSupported(context)) {
      return Status.UNAVAILABLE;
    }
    if (modelFile().length() == SIZE) {
      return Status.READY;
    }
    int state = downloadState(null);
    if (state == DownloadManager.STATUS_FAILED || state == 0) {
      return Status.DOWNLOADABLE;
    }
    // also if the file is there but not checked yet: following the download checks it
    return Status.DOWNLOADING;
  }

  /**
   * @param progress gets how many bytes are there, if not null
   * @return a state of {@link DownloadManager}, 0 if nothing is being fetched
   */
  private int downloadState(@Nullable long[] progress) {
    long id = prefs().getLong(PREF_DOWNLOAD_ID, -1);
    DownloadManager manager = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
    if (id == -1 || manager == null) {
      return 0;
    }
    try (Cursor cursor = manager.query(new DownloadManager.Query().setFilterById(id))) {
      if (cursor == null || !cursor.moveToFirst()) {
        return 0;
      }
      if (progress != null) {
        progress[0] =
            cursor.getLong(
                cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
      }
      return cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
    }
  }

  @Override
  public void download(@NonNull DownloadListener listener) {
    executor.execute(
        () -> {
          try {
            if (modelFile().length() == SIZE) {
              post(listener::onDone);
              return;
            }
            int state = downloadState(null);
            if (state == 0 || state == DownloadManager.STATUS_FAILED) {
              long free = modelFile().getParentFile().getUsableSpace();
              if (free < SIZE + SPARE_SPACE) {
                throw new java.io.IOException(
                    context.getString(
                        R.string.eid_local_model_no_space,
                        Formatter.formatShortFileSize(context, SIZE + SPARE_SPACE),
                        Formatter.formatShortFileSize(context, free)));
              }
              startDownload();
            }
            main.post(() -> followDownload(listener));
          } catch (Exception e) {
            post(() -> listener.onError(e));
          }
        });
  }

  private void startDownload() {
    DownloadManager manager = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
    if (manager == null) {
      throw new IllegalStateException("no download manager");
    }
    forgetDownload(manager);
    DownloadManager.Request request =
        new DownloadManager.Request(Uri.parse(URL))
            .setTitle(NAME)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
            .setDestinationInExternalFilesDir(context, null, partFile().getName());
    prefs().edit().putLong(PREF_DOWNLOAD_ID, manager.enqueue(request)).apply();
  }

  private void forgetDownload(DownloadManager manager) {
    long id = prefs().getLong(PREF_DOWNLOAD_ID, -1);
    if (id != -1) {
      manager.remove(id); // also deletes what it fetched
      prefs().edit().remove(PREF_DOWNLOAD_ID).apply();
    }
    //noinspection ResultOfMethodCallIgnored
    partFile().delete();
  }

  /** Looks every second how far the download is, until it is complete or failed. */
  private void followDownload(DownloadListener listener) {
    if (closed) {
      return;
    }
    executor.execute(
        () -> {
          try {
            long[] progress = new long[1];
            int state = downloadState(progress);
            if (state == DownloadManager.STATUS_SUCCESSFUL) {
              acceptDownload();
              post(listener::onDone);
            } else if (state == DownloadManager.STATUS_FAILED || state == 0) {
              throw new java.io.IOException("download failed");
            } else {
              post(() -> listener.onProgress(progress[0], SIZE));
              main.postDelayed(() -> followDownload(listener), 1000);
            }
          } catch (Exception e) {
            Log.w(TAG, "Fetching the model failed", e);
            post(() -> listener.onError(e));
          }
        });
  }

  /** Takes what was fetched as the model if it is the file that was expected. */
  private void acceptDownload() throws Exception {
    File part = partFile();
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    try (InputStream in = new FileInputStream(part)) {
      byte[] buffer = new byte[1 << 20];
      int read;
      while ((read = in.read(buffer)) > 0) {
        digest.update(buffer, 0, read);
      }
    }
    DownloadManager manager = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
    if (part.length() != SIZE || !SHA256.equalsIgnoreCase(Hex.toStringCondensed(digest.digest()))) {
      forgetDownload(manager);
      throw new java.io.IOException("the file is not the expected model");
    }
    if (!part.renameTo(modelFile())) {
      throw new java.io.IOException("cannot store the model");
    }
    // the download manager shall not delete the file with its record
    prefs().edit().remove(PREF_DOWNLOAD_ID).apply();
  }

  @Override
  public void answer(
      @NonNull String instruction,
      @NonNull List<LocalChat.Turn> turns,
      @NonNull AnswerListener listener) {
    executor.execute(
        () -> {
          try {
            if (closed || turns.isEmpty()) {
              return;
            }
            if (engine == null) {
              // the processor: slower than the graphics chip on some devices, but works on all
              Engine newEngine =
                  new Engine(new EngineConfig(modelFile().getAbsolutePath(), new Backend.CPU()));
              newEngine.initialize();
              engine = newEngine;
            }
            List<Message> before = new ArrayList<>();
            for (LocalChat.Turn turn : turns.subList(0, turns.size() - 1)) {
              before.add(
                  turn.fromUser
                      ? Message.Companion.user(turn.text)
                      : Message.Companion.model(turn.text));
            }
            closeConversation();
            Conversation newConversation =
                engine.createConversation(
                    new ConversationConfig(Contents.Companion.of(instruction), before));
            conversation = newConversation;
            StringBuilder answer = new StringBuilder();
            newConversation.sendMessageAsync(
                turns.get(turns.size() - 1).text,
                new MessageCallback() {
                  @Override
                  public void onMessage(@NonNull Message message) {
                    // the model writes piece by piece
                    for (Content content : message.getContents().getContents()) {
                      if (content instanceof Content.Text) {
                        answer.append(((Content.Text) content).getText());
                      }
                    }
                    String soFar = answer.toString();
                    post(() -> listener.onText(soFar));
                  }

                  @Override
                  public void onDone() {
                    String all = answer.toString();
                    post(() -> listener.onDone(all));
                    onExecutor(GemmaModel.this::closeConversation);
                  }

                  @Override
                  public void onError(@NonNull Throwable throwable) {
                    post(() -> listener.onError(new Exception(throwable)));
                    onExecutor(GemmaModel.this::closeConversation);
                  }
                });
          } catch (Throwable e) {
            Log.w(TAG, "The model did not answer", e);
            post(() -> listener.onError(e instanceof Exception ? (Exception) e : new Exception(e)));
          }
        });
  }

  private void closeConversation() {
    Conversation old = conversation;
    conversation = null;
    if (old != null) {
      try {
        old.close();
      } catch (Exception e) {
        Log.w(TAG, "Closing the conversation failed", e);
      }
    }
  }

  private void onExecutor(Runnable runnable) {
    try {
      executor.execute(runnable);
    } catch (java.util.concurrent.RejectedExecutionException e) {
      // closed: the conversation was closed with the model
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
    Conversation answering = conversation;
    if (answering != null) {
      try {
        answering.cancelProcess();
      } catch (Exception e) {
        Log.w(TAG, "Stopping the model failed", e);
      }
    }
    executor.execute(
        () -> {
          closeConversation();
          if (engine != null) {
            try {
              engine.close();
            } catch (Exception e) {
              Log.w(TAG, "Closing the model failed", e);
            }
            engine = null;
          }
        });
    executor.shutdown();
  }
}
