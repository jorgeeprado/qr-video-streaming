package com.example.qr_video_streaming;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.os.Bundle;
import android.util.Base64;
import android.util.Log;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class EmisorActivity extends AppCompatActivity {

    private static final String TAG = "EmisorActivity";

    private ImageView ivQrOutput;
    private TextView tvEmisorStatus;

    private ExecutorService cameraExecutor;
    private final MultiFormatWriter multiFormatWriter = new MultiFormatWriter();

    private long lastFrameTime = 0;
    private int frameCount = 0;
    private int currentFps = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_emisor);

        ivQrOutput = findViewById(R.id.ivQrOutput);
        tvEmisorStatus = findViewById(R.id.tvEmisorStatus);

        cameraExecutor = Executors.newSingleThreadExecutor();

        startCamera();
    }

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> cameraProviderFuture =
                ProcessCameraProvider.getInstance(this);

        cameraProviderFuture.addListener(() -> {
            try {
                ProcessCameraProvider cameraProvider = cameraProviderFuture.get();

                ImageAnalysis imageAnalysis = new ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build();

                imageAnalysis.setAnalyzer(cameraExecutor, new ImageAnalysis.Analyzer() {
                    @Override
                    public void analyze(@NonNull ImageProxy image) {
                        processImageProxy(image);
                    }
                });

                CameraSelector cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA;

                cameraProvider.unbindAll();
                cameraProvider.bindToLifecycle(
                        EmisorActivity.this,
                        cameraSelector,
                        imageAnalysis
                );

                runOnUiThread(() -> tvEmisorStatus.setText("Transmitiendo video vía QR..."));

            } catch (Exception e) {
                Log.e(TAG, "Error iniciando la cámara en EmisorActivity", e);
                runOnUiThread(() -> tvEmisorStatus.setText("Error al iniciar la cámara: " + e.getMessage()));
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void processImageProxy(ImageProxy image) {
        try {
            // Convertir ImageProxy a Bitmap
            Bitmap originalBitmap = image.toBitmap();

            // Rotar si es necesario
            int rotationDegrees = image.getImageInfo().getRotationDegrees();
            if (rotationDegrees != 0) {
                Matrix matrix = new Matrix();
                matrix.postRotate(rotationDegrees);
                originalBitmap = Bitmap.createBitmap(
                        originalBitmap, 0, 0,
                        originalBitmap.getWidth(), originalBitmap.getHeight(),
                        matrix, true
                );
            }

            // Redimensionar el bitmap a baja resolución (p. ej. 80x80) para reducir tamaño
            int targetWidth = 80;
            int targetHeight = 80;
            Bitmap scaledBitmap = Bitmap.createScaledBitmap(originalBitmap, targetWidth, targetHeight, true);

            // Comprimir a JPEG
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 35, baos);
            byte[] imageBytes = baos.toByteArray();

            // Codificar a Base64
            String base64Image = Base64.encodeToString(imageBytes, Base64.NO_WRAP);

            // Crear mapa de hints para ZXing
            Map<EncodeHintType, Object> hints = new HashMap<>();
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.L);
            hints.put(EncodeHintType.CHARACTER_SET, "ISO-8859-1");

            // Generar QR
            BitMatrix bitMatrix = multiFormatWriter.encode(
                    base64Image,
                    BarcodeFormat.QR_CODE,
                    600,
                    600,
                    hints
            );

            Bitmap qrBitmap = createBitmap(bitMatrix);

            // Calcular FPS
            long now = System.currentTimeMillis();
            frameCount++;
            if (now - lastFrameTime >= 1000) {
                currentFps = frameCount;
                frameCount = 0;
                lastFrameTime = now;
            }

            final int fpsToShow = currentFps;
            final int payloadSize = base64Image.length();

            runOnUiThread(() -> {
                ivQrOutput.setImageBitmap(qrBitmap);
                tvEmisorStatus.setText(String.format(java.util.Locale.getDefault(),
                        "Transmitiendo | FPS: %d | Tamaño Payload: %d bytes", fpsToShow, payloadSize));
            });

        } catch (Exception e) {
            Log.e(TAG, "Error procesando el fotograma para generar QR", e);
        } finally {
            image.close();
        }
    }

    private Bitmap createBitmap(BitMatrix matrix) {
        int width = matrix.getWidth();
        int height = matrix.getHeight();
        int[] pixels = new int[width * height];
        for (int y = 0; y < height; y++) {
            int offset = y * width;
            for (int x = 0; x < width; x++) {
                pixels[offset + x] = matrix.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
            }
        }
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
        return bitmap;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (cameraExecutor != null) {
            cameraExecutor.shutdown();
        }
    }
}