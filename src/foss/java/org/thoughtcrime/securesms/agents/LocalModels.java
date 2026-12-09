package org.thoughtcrime.securesms.agents;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The language model on the device for builds without Google Play services: Gemma, which the app
 * runs itself. See the variant of this class for builds with Google Play services.
 */
public final class LocalModels {
  private LocalModels() {}

  /** The model of this build, null if the device cannot run it. */
  public static @Nullable LocalModel create(@NonNull Context context) {
    return GemmaModel.isSupported(context) ? new GemmaModel(context) : null;
  }

  /** Runs the action on the main thread if this device can run a model. */
  public static void whenUsable(@NonNull Context context, @NonNull Runnable action) {
    if (GemmaModel.isSupported(context)) {
      action.run();
    }
  }
}
