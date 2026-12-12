package com.pv.androidfacefusion;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class LiveCameraActivity extends AppCompatActivity {
    private PreviewView previewView;
    private FaceTrackingOverlay trackingOverlay;
    private TextView statusText;
    private ImageView referenceThumb;
    private ExecutorService cameraExecutor;
    private com.google.mlkit.vision.face.FaceDetector detector;
    private ActivityResultLauncher<String> photoPicker;
    private volatile boolean processing = false;
    private volatile boolean destroyed = false;
    private final Object frameLifecycleLock = new Object();
    private boolean acceptingFrames = true;
    private final AtomicInteger activeFrames = new AtomicInteger(0);
    private final AtomicBoolean detectorClosed = new AtomicBoolean(false);

    private void finishFrame(androidx.camera.core.ImageProxy imageProxy) {
        try {
            imageProxy.close();
        } finally {
            synchronized (frameLifecycleLock) {
                processing = false;
                int remaining = activeFrames.decrementAndGet();
                if (!acceptingFrames && remaining == 0) closeDetectorOnce();
            }
        }
    }

    private void closeDetectorOnce() {
        if (detector != null && detectorClosed.compareAndSet(false, true)) detector.close();
    }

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
                if (bitmap != null) referenceThumb.setImageBitmap(bitmap);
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
                // The provider future may complete after this Activity has been destroyed.
                // Do not create or bind camera use cases for a dead lifecycle.
                if (destroyed || isFinishing() || isDestroyed()) return;
                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());
                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build();
                analysis.setAnalyzer(cameraExecutor, imageProxy -> {
                    synchronized (frameLifecycleLock) {
                        if (!acceptingFrames || processing) {
                            imageProxy.close();
                            return;
                        }
                        processing = true;
                        activeFrames.incrementAndGet();
                    }
                    // Read every ImageProxy field inside the guarded preparation block.
                    // Even metadata access can fail if the camera invalidates a frame;
                    // finishFrame must still close it and release the in-flight count.
                    final int frameWidth;
                    final int frameHeight;
                    final InputImage image;
                    try {
                        android.media.Image mediaImage = imageProxy.getImage();
                        if (mediaImage == null) {
                            finishFrame(imageProxy);
                            return;
                        }
                        frameWidth = imageProxy.getWidth();
                        frameHeight = imageProxy.getHeight();
                        image = InputImage.fromMediaImage(mediaImage, imageProxy.getImageInfo().getRotationDegrees());
                    } catch (RuntimeException frameError) {
                        finishFrame(imageProxy);
                        if (!destroyed) runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed()) statusText.setText("Could not prepare camera frame: " + frameError.getMessage());
                        });
                        return;
                    }
                    try {
                        detector.process(image)
                            .addOnSuccessListener(faces -> {
                                if (destroyed) return;
                                runOnUiThread(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                List<FaceTrackingOverlay.FaceMark> marks = new ArrayList<>();
                                for (Face face : faces) {
                                    marks.add(new FaceTrackingOverlay.FaceMark(face.getBoundingBox(),
                                            face.getSmilingProbability(), face.getLeftEyeOpenProbability(),
                                            face.getRightEyeOpenProbability(), face.getHeadEulerAngleY()));
                                }
                                trackingOverlay.setFaces(marks, frameWidth, frameHeight);
                                statusText.setText(faces.isEmpty() ? "Looking for a face…" :
                                        faces.size() + " face tracked • live landmarks active");
                            });
                            })
                            .addOnFailureListener(e -> {
                                if (!destroyed) runOnUiThread(() -> {
                                    if (!isFinishing() && !isDestroyed()) statusText.setText("Face tracking error: " + e.getMessage());
                                });
                            })
                            .addOnCompleteListener(task -> finishFrame(imageProxy));
                    } catch (RuntimeException detectorError) {
                        finishFrame(imageProxy);
                        if (!destroyed) runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed()) statusText.setText("Could not start face analysis: " + detectorError.getMessage());
                        });
                    }
                });
                if (destroyed || isFinishing() || isDestroyed()) {
                    analysis.clearAnalyzer();
                    return;
                }
                provider.unbindAll();
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis);
            } catch (Exception e) {
                if (!destroyed && !isFinishing() && !isDestroyed()) {
                    statusText.setText("Could not start camera: " + e.getMessage());
                }
            }
        }, ContextCompat.getMainExecutor(this));
    }

    @Override protected void onDestroy() {
        synchronized (frameLifecycleLock) {
            acceptingFrames = false;
            destroyed = true;
            if (activeFrames.get() == 0) closeDetectorOnce();
        }
        if (cameraExecutor != null) cameraExecutor.shutdown();
        super.onDestroy();
    }
}