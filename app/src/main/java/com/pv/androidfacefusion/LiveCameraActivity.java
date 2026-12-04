package com.pv.androidfacefusion;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.android.material.button.MaterialButton;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.face.Face;
import com.google.mlkit.vision.face.FaceDetection;
import com.google.mlkit.vision.face.FaceDetectorOptions;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class LiveCameraActivity extends AppCompatActivity {
    private static final long METRICS_INTERVAL_MS = 1000L;

    private PreviewView previewView;
    private FaceTrackingOverlay trackingOverlay;
    private TextView statusText;
    private ImageView referenceThumb;
    private ExecutorService cameraExecutor;
    private com.google.mlkit.vision.face.FaceDetector detector;
    private ActivityResultLauncher<String> photoPicker;
    private volatile boolean processing = false;

    // Updated only by the single camera analysis executor.
    private long metricsWindowStartMs;
    private int framesInWindow;
    private long inferenceTimeTotalMs;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_live_camera);
        previewView = findViewById(R.id.livePreview);
        trackingOverlay = findViewById(R.id.faceOverlay);
        statusText = findViewById(R.id.liveStatus);
        referenceThumb = findViewById(R.id.referenceThumb);
        MaterialButton choose = findViewById(R.id.chooseReference);
        MaterialButton back = findViewById(R.id.liveBack);
        cameraExecutor = Executors.newSingleThreadExecutor();
        metricsWindowStartMs = SystemClock.elapsedRealtime();

        FaceDetectorOptions options = new FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .enableTracking()
                .build();
        detector = FaceDetection.getClient(options);

        photoPicker = registerForActivityResult(new ActivityResultContracts.GetContent(), uri -> {
            if (uri == null) return;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                Bitmap bitmap = BitmapFactory.decodeStream(in);
                if (bitmap != null) {
                    Bitmap previous = referenceThumb.getDrawable() instanceof android.graphics.drawable.BitmapDrawable
                            ? ((android.graphics.drawable.BitmapDrawable) referenceThumb.getDrawable()).getBitmap()
                            : null;
                    referenceThumb.setImageBitmap(bitmap);
                    if (previous != null && previous != bitmap && !previous.isRecycled()) previous.recycle();
                }
            } catch (Exception e) {
                Toast.makeText(this, "Could not open that photo", Toast.LENGTH_SHORT).show();
            }
        });
        choose.setOnClickListener(v -> photoPicker.launch("image/*"));
        back.setOnClickListener(v -> finish());

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) startCamera();
        else requestPermissions(new String[]{Manifest.permission.CAMERA}, 71);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == 71 && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startCamera();
        else statusText.setText("Camera permission is required for live tracking.");
    }

    @SuppressLint("UnsafeOptInUsageError")
    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                ProcessCameraProvider provider = future.get();
                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());
                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build();
                analysis.setAnalyzer(cameraExecutor, imageProxy -> {
                    if (processing) { imageProxy.close(); return; }
                    if (imageProxy.getImage() == null) { imageProxy.close(); return; }

                    // Capture all proxy metadata before async inference; the proxy is closed on completion.
                    final int frameWidth = imageProxy.getWidth();
                    final int frameHeight = imageProxy.getHeight();
                    final int rotation = imageProxy.getImageInfo().getRotationDegrees();
                    final long inferenceStartMs = SystemClock.elapsedRealtime();
                    processing = true;

                    try {
                        InputImage image = InputImage.fromMediaImage(imageProxy.getImage(), rotation);
                        detector.process(image)
                                .addOnSuccessListener(faces -> {
                                    long inferenceMs = SystemClock.elapsedRealtime() - inferenceStartMs;
                                    updatePerformanceMetrics(faces.size(), inferenceMs, frameWidth, frameHeight, faces);
                                })
                                .addOnFailureListener(e -> runOnUiThread(() ->
                                        statusText.setText("Face tracking error: " + e.getMessage())))
                                .addOnCompleteListener(task -> {
                                    processing = false;
                                    imageProxy.close();
                                });
                    } catch (Exception e) {
                        processing = false;
                        imageProxy.close();
                        runOnUiThread(() -> statusText.setText("Camera frame error: " + e.getMessage()));
                    }
                });
                provider.unbindAll();
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis);
            } catch (Exception e) {
                statusText.setText("Could not start camera: " + e.getMessage());
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void updatePerformanceMetrics(int faceCount, long inferenceMs, int frameWidth,
                                          int frameHeight, List<Face> faces) {
        framesInWindow++;
        inferenceTimeTotalMs += inferenceMs;
        long now = SystemClock.elapsedRealtime();
        long elapsed = now - metricsWindowStartMs;
        if (elapsed < METRICS_INTERVAL_MS) return;

        final float fps = framesInWindow * 1000f / Math.max(1L, elapsed);
        final long averageInferenceMs = inferenceTimeTotalMs / Math.max(1, framesInWindow);
        final String status = faceCount == 0 ? "Looking for a face…" : faceCount + " face(s) tracked";
        final List<FaceTrackingOverlay.FaceMark> marks = new ArrayList<>();
        for (Face face : faces) {
            marks.add(new FaceTrackingOverlay.FaceMark(face.getBoundingBox(),
                    face.getSmilingProbability(), face.getLeftEyeOpenProbability(),
                    face.getRightEyeOpenProbability(), face.getHeadEulerAngleY()));
        }

        framesInWindow = 0;
        inferenceTimeTotalMs = 0L;
        metricsWindowStartMs = now;

        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            trackingOverlay.setFaces(marks, frameWidth, frameHeight);
            statusText.setText(status + " • " + String.format(java.util.Locale.US,
                    "%.1f FPS • %d ms avg", fps, averageInferenceMs));
        });
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (detector != null) detector.close();
        if (cameraExecutor != null) cameraExecutor.shutdown();
        if (referenceThumb != null && referenceThumb.getDrawable() instanceof android.graphics.drawable.BitmapDrawable) {
            Bitmap bitmap = ((android.graphics.drawable.BitmapDrawable) referenceThumb.getDrawable()).getBitmap();
            if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
        }
    }
}
