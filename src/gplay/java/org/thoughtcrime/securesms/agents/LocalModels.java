package org.thoughtcrime.securesms.agents;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The language model on the device: Gemini Nano where the device comes with it, otherwise Gemma,
 * which the app runs itself. See the variant of this class for builds without Google Play services.
 */
public final class LocalModels {
  /** Whether the device has Gemini Nano; null until that is known. */
  private static @Nullable Boolean hasNano;

  private LocalModels() {}

  /** The model of this build, null if the device cannot run one. */
  public static @Nullable LocalModel create(@NonNull Context context) {
    LocalModel gemma = GemmaModel.isSupported(context) ? new GemmaModel(context) : null;
    if (!GeminiNanoModel.isSupported()) {
      return gemma;
    }
    return new FirstUsableModel(new GeminiNanoModel(context), gemma);
  }

  /** Runs the action on the main thread if this device can run a model. */
  public static void whenUsable(@NonNull Context context, @NonNull Runnable action) {
    if (GemmaModel.isSupported(context) || Boolean.TRUE.equals(hasNano)) {
      action.run();
      return;
    }
    if (hasNano != null || !GeminiNanoModel.isSupported()) {
      return;
    }
    LocalModel nano = new GeminiNanoModel(context);
    nano.checkStatus(
        status -> {
          hasNano = status != LocalModel.Status.UNAVAILABLE;
          nano.close();
          if (hasNano) {
            action.run();
          }
        });
  }
}
