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

public class LiveCameraActivity extends AppCompatActivity {
    private PreviewView previewView;
    private FaceTrackingOverlay trackingOverlay;
    private TextView statusText;
    private ImageView referenceThumb;
    private ExecutorService cameraExecutor;
    private com.google.mlkit.vision.face.FaceDetector detector;
    private ActivityResultLauncher<String> photoPicker;
    private volatile boolean processing = false;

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
                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());
                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build();
                analysis.setAnalyzer(cameraExecutor, imageProxy -> {
                    if (processing) { imageProxy.close(); return; }
                    if (imageProxy.getImage() == null) { imageProxy.close(); return; }
                    processing = true;
                    InputImage image = InputImage.fromMediaImage(imageProxy.getImage(), imageProxy.getImageInfo().getRotationDegrees());
                    detector.process(image)
                            .addOnSuccessListener(faces -> runOnUiThread(() -> {
                                List<FaceTrackingOverlay.FaceMark> marks = new ArrayList<>();
                                for (Face face : faces) {
                                    marks.add(new FaceTrackingOverlay.FaceMark(face.getBoundingBox(),
                                            face.getSmilingProbability(), face.getLeftEyeOpenProbability(),
                                            face.getRightEyeOpenProbability(), face.getHeadEulerAngleY()));
                                }
                                trackingOverlay.setFaces(marks, imageProxy.getWidth(), imageProxy.getHeight());
                                statusText.setText(faces.isEmpty() ? "Looking for a face…" :
                                        faces.size() + " face tracked • live landmarks active");
                            }))
                            .addOnFailureListener(e -> runOnUiThread(() -> statusText.setText("Face tracking error: " + e.getMessage())))
                            .addOnCompleteListener(task -> { processing = false; imageProxy.close(); });
                });
                provider.unbindAll();
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis);
            } catch (Exception e) {
                statusText.setText("Could not start camera: " + e.getMessage());
            }
        }, ContextCompat.getMainExecutor(this));
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (detector != null) detector.close();
        if (cameraExecutor != null) cameraExecutor.shutdown();
    }
}