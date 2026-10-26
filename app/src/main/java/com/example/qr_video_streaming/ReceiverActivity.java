package com.example.qr_video_streaming;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.vision.barcode.BarcodeScanner;
import com.google.mlkit.vision.barcode.BarcodeScannerOptions;
import com.google.mlkit.vision.barcode.BarcodeScanning;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.common.InputImage;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * ReceiverActivity
 *
 * Pipeline inverso: CameraX → ML Kit escanea QR → Base64.decode → BitmapFactory → ImageView
 */
public class ReceiverActivity extends AppCompatActivity {

    private static final String TAG = "ReceiverActivity";

    // ── UI ──────────────────────────────────────────────────────────────────
    private PreviewView previewView;
    private ImageView   ivReceivedImage;
    private TextView    tvReceivedFrames, tvLastTimestamp, tvStatus;

    // ── Estado ──────────────────────────────────────────────────────────────
    private final AtomicBoolean isProcessingFrame = new AtomicBoolean(false);
    private final AtomicInteger framesReceived    = new AtomicInteger(0);

    // ── ML Kit ──────────────────────────────────────────────────────────────
    private BarcodeScanner barcodeScanner;

    // ── Threads ─────────────────────────────────────────────────────────────
    private final ExecutorService cameraExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final SimpleDateFormat sdf =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_receiver);
        bindViews();
        setupBarcodeScanner();
        startCamera();
    }

    // ── Bind views ──────────────────────────────────────────────────────────
    private void bindViews() {
        previewView       = findViewById(R.id.previewReceiver);
        ivReceivedImage   = findViewById(R.id.ivReceivedImage);
        tvReceivedFrames  = findViewById(R.id.tvReceivedFrames);
        tvLastTimestamp   = findViewById(R.id.tvLastTimestamp);
        tvStatus          = findViewById(R.id.tvStatus);
    }

    // ── ML Kit Barcode scanner setup ─────────────────────────────────────────
    private void setupBarcodeScanner() {
        BarcodeScannerOptions options = new BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build();
        barcodeScanner = BarcodeScanning.getClient(options);
    }

    // ── CameraX setup ───────────────────────────────────────────────────────
    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> future =
                ProcessCameraProvider.getInstance(this);

        future.addListener(() -> {
            try {
                ProcessCameraProvider provider = future.get();
                bindCameraUseCases(provider);
            } catch (ExecutionException | InterruptedException e) {
                Log.e(TAG, "Error starting camera", e);
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void bindCameraUseCases(@NonNull ProcessCameraProvider provider) {
        CameraSelector selector = CameraSelector.DEFAULT_BACK_CAMERA;

        Preview preview = new Preview.Builder().build();
        preview.setSurfaceProvider(previewView.getSurfaceProvider());

        ImageAnalysis imageAnalysis = new ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build();

        imageAnalysis.setAnalyzer(cameraExecutor, this::analyzeImage);

        provider.unbindAll();
        provider.bindToLifecycle(this, selector, preview, imageAnalysis);
    }

    // ── Core pipeline ────────────────────────────────────────────────────────
    /**
     * Análisis de cada frame de la cámara:
     * 1. Pasar a ML Kit para detectar QR
     * 2. Si hay QR, extraer el contenido
     * 3. Decodificar Base64 → byte[]
     * 4. BitmapFactory → Bitmap
     * 5. Mostrar en ImageView
     */
    @androidx.camera.core.ExperimentalGetImage
    private void analyzeImage(@NonNull ImageProxy imageProxy) {
        // Evitar procesar múltiples frames a la vez
        if (isProcessingFrame.getAndSet(true)) {
            imageProxy.close();
            return;
        }

        if (imageProxy.getImage() == null) {
            imageProxy.close();
            isProcessingFrame.set(false);
            return;
        }

        InputImage inputImage = InputImage.fromMediaImage(
                imageProxy.getImage(),
                imageProxy.getImageInfo().getRotationDegrees());

        barcodeScanner.process(inputImage)
                .addOnSuccessListener(barcodes -> {
                    handleBarcodes(barcodes);
                })
                .addOnFailureListener(e -> Log.w(TAG, "Barcode scan failed", e))
                .addOnCompleteListener(task -> {
                    imageProxy.close();
                    isProcessingFrame.set(false);
                });
    }

    private void handleBarcodes(@NonNull List<Barcode> barcodes) {
        for (Barcode barcode : barcodes) {
            String rawValue = barcode.getRawValue();
            if (rawValue == null || rawValue.isEmpty()) continue;

            // Intentar decodificar como Base64 → imagen
            Bitmap bitmap = decodeBase64ToImage(rawValue);
            if (bitmap == null) continue;

            int frameNum = framesReceived.incrementAndGet();
            String timestamp = sdf.format(new Date());
            final Bitmap finalBitmap = bitmap;

            mainHandler.post(() -> {
                // Mostrar imagen con fade in
                ivReceivedImage.setAlpha(0f);
                ivReceivedImage.setImageBitmap(finalBitmap);
                ivReceivedImage.animate().alpha(1f).setDuration(200).start();

                tvReceivedFrames.setText("Frames: " + frameNum);
                tvLastTimestamp.setText("Último: " + timestamp);
                tvStatus.setText("● QR OK");
                tvStatus.setTextColor(0xFF00FF88);
            });

            // Solo procesamos el primer QR válido del frame
            break;
        }

        // Si no había QR válido, actualizar status
        if (barcodes.isEmpty()) {
            mainHandler.post(() -> {
                tvStatus.setText("● Buscando QR...");
                tvStatus.setTextColor(0xFF00BFFF);
            });
        }
    }

    // ── Decoding ─────────────────────────────────────────────────────────────
    /**
     * Intenta decodificar un string Base64 en un Bitmap JPEG.
     * Devuelve null si el string no es una imagen válida.
     */
    private Bitmap decodeBase64ToImage(String base64String) {
        try {
            byte[] bytes = Base64.decode(base64String, Base64.NO_WRAP);
            Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            if (bmp == null) return null;

            // Escalar para mostrar mejor en pantalla (imagen original es 64×64)
            return Bitmap.createScaledBitmap(bmp, 400, 400, false);
        } catch (IllegalArgumentException e) {
            // No era Base64 válido
            return null;
        }
    }

    // ── Lifecycle ────────────────────────────────────────────────────────────
    @Override
    protected void onDestroy() {
        super.onDestroy();
        barcodeScanner.close();
        cameraExecutor.shutdown();
    }
}
