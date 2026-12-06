package org.thoughtcrime.securesms.keys;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.Image;
import android.util.Log;
import android.util.Size;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shows the picture of the camera and looks for the machine readable zone of a passport in it,
 * until the data needed to read the chip are found, see {@link PassportMrz}.
 *
 * <p>The text is recognised on the device by ML Kit; the pictures are neither stored nor sent
 * anywhere. The model is provided by Google Play services, which download it when the app is
 * installed or when it is needed first; until then, or without Google Play services, recognition
 * fails and the listener is told to fall back to manual input.
 */
public final class PassportMrzScanner {
  private static final String TAG = PassportMrzScanner.class.getSimpleName();

  /** Enough to read the small letters without slowing down the recognition. */
  private static final Size RESOLUTION = new Size(1280, 720);

  public interface Listener {
    /** Called once on the main thread when the data were found; the camera is stopped. */
    void onMrzFound(@NonNull PassportAccessKey key);

    /** Called on the main thread if the camera cannot be used. */
    void onScannerError(@NonNull Exception e);
  }

  private final AppCompatActivity activity;
  private final ViewGroup container;
  private final Listener listener;
  private final ExecutorService executor = Executors.newSingleThreadExecutor();
  private final TextRecognizer recognizer =
      TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);

  private @Nullable ProcessCameraProvider cameraProvider;
  private @Nullable PreviewView previewView;
  private boolean running;

  /** Pictures in a row for which the recognition failed, e.g. because the model is missing. */
  private int failures;

  /** After this many failures in a row, scanning is given up. */
  private static final int MAX_FAILURES = 20;

  /** Whether this build can scan and the device has a camera. */
  public static boolean isAvailable(@NonNull Context context) {
    return context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY);
  }

  /**
   * @param container the picture of the camera is shown in this view while scanning
   */
  public PassportMrzScanner(
      @NonNull AppCompatActivity activity,
      @NonNull ViewGroup container,
      @NonNull Listener listener) {
    this.activity = activity;
    this.container = container;
    this.listener = listener;
  }

  /** Starts the camera; the permission must have been granted. To be called on the main thread. */
  public void start() {
    if (running) {
      return;
    }
    running = true;
    failures = 0;
    PreviewView view = new PreviewView(activity);
    view.setScaleType(PreviewView.ScaleType.FILL_CENTER);
    container.removeAllViews();
    container.addView(
        view,
        new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    previewView = view;

    ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(activity);
    future.addListener(
        () -> {
          if (!running || activity.isFinishing() || activity.isDestroyed()) {
            return;
          }
          try {
            ProcessCameraProvider provider = future.get();
            cameraProvider = provider;

            Preview preview = new Preview.Builder().build();
            preview.setSurfaceProvider(view.getSurfaceProvider());

            ImageAnalysis analysis =
                new ImageAnalysis.Builder()
                    .setResolutionSelector(
                        new ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                new ResolutionStrategy(
                                    RESOLUTION,
                                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                            .build())
                    // recognition is slower than the camera: always look at the newest picture
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build();
            analysis.setAnalyzer(executor, this::analyze);

            provider.unbindAll();
            provider.bindToLifecycle(
                activity, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis);
          } catch (Exception e) {
            Log.w(TAG, "Cannot start camera", e);
            stop();
            listener.onScannerError(e);
          }
        },
        ContextCompat.getMainExecutor(activity));
  }

  /** Stops the camera and removes its picture. To be called on the main thread. */
  public void stop() {
    running = false;
    if (cameraProvider != null) {
      cameraProvider.unbindAll();
      cameraProvider = null;
    }
    if (previewView != null) {
      container.removeView(previewView);
      previewView = null;
    }
  }

  /** Stops the camera and frees the text recognition; the scanner cannot be used afterwards. */
  public void close() {
    stop();
    executor.shutdown();
    recognizer.close();
  }

  @OptIn(markerClass = ExperimentalGetImage.class)
  private void analyze(@NonNull ImageProxy imageProxy) {
    Image image = imageProxy.getImage();
    if (image == null) {
      imageProxy.close();
      return;
    }
    InputImage input =
        InputImage.fromMediaImage(image, imageProxy.getImageInfo().getRotationDegrees());
    recognizer
        .process(input)
        // called on the main thread
        .addOnSuccessListener(
            text -> {
              failures = 0;
              PassportAccessKey key = PassportMrz.findAccessKey(text.getText());
              if (key != null && running) {
                stop();
                listener.onMrzFound(key);
              }
            })
        .addOnFailureListener(
            e -> {
              Log.w(TAG, "Text recognition failed", e);
              if (running && ++failures >= MAX_FAILURES) {
                stop();
                listener.onScannerError(e);
              }
            })
        // the next picture is delivered only after this one is closed
        .addOnCompleteListener(task -> imageProxy.close());
  }
}
