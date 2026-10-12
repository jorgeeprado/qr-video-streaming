package com.example.qr_video_streaming;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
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
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ReceptorActivity extends AppCompatActivity {

    private static final String TAG = "ReceptorActivity";

    private PreviewView previewView;
    private ImageView ivStreamResult;
    private TextView tvReceptorStatus;

    private ExecutorService cameraExecutor;
    private final MultiFormatReader qrReader = new MultiFormatReader();

    private long lastFrameTime = 0;
    private int frameCount = 0;
    private int currentFps = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_receptor);

        previewView = findViewById(R.id.previewView);
        ivStreamResult = findViewById(R.id.ivStreamResult);
        tvReceptorStatus = findViewById(R.id.tvReceptorStatus);

        // Configurar hints para el lector de QR de ZXing
        Map<DecodeHintType, Object> hints = new HashMap<>();
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.CHARACTER_SET, "ISO-8859-1");
        qrReader.setHints(hints);

        cameraExecutor = Executors.newSingleThreadExecutor();

        startCamera();
    }

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> cameraProviderFuture =
                ProcessCameraProvider.getInstance(this);

        cameraProviderFuture.addListener(() -> {
            try {
                ProcessCameraProvider cameraProvider = cameraProviderFuture.get();

                Preview preview = new Preview.Builder().build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());

                ImageAnalysis imageAnalysis = new ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build();

                imageAnalysis.setAnalyzer(cameraExecutor, new ImageAnalysis.Analyzer() {
                    @Override
                    public void analyze(@NonNull ImageProxy image) {
                        processScanFrame(image);
                    }
                });

                CameraSelector cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA;

                cameraProvider.unbindAll();
                cameraProvider.bindToLifecycle(
                        ReceptorActivity.this,
                        cameraSelector,
                        preview,
                        imageAnalysis
                );

                runOnUiThread(() -> tvReceptorStatus.setText("Escaneando QR del emisor..."));

            } catch (Exception e) {
                Log.e(TAG, "Error iniciando la cámara en ReceptorActivity", e);
                runOnUiThread(() -> tvReceptorStatus.setText("Error al iniciar la cámara: " + e.getMessage()));
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void processScanFrame(ImageProxy image) {
        try {
            // Extraer plano Y de la imagen en formato YUV_420_888
            ImageProxy.PlaneProxy[] planes = image.getPlanes();
            ByteBuffer yBuffer = planes[0].getBuffer();
            int ySize = yBuffer.remaining();

            byte[] yData = new byte[ySize];
            yBuffer.get(yData);

            int width = image.getWidth();
            int height = image.getHeight();

            PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(
                    yData, width, height, 0, 0, width, height, false
            );

            BinaryBitmap binaryBitmap = new BinaryBitmap(new HybridBinarizer(source));

            Result result = null;
            try {
                result = qrReader.decodeWithState(binaryBitmap);
            } catch (Exception ignored) {
                // No se detectó un QR válido en este fotograma
            } finally {
                qrReader.reset();
            }

            if (result != null && result.getText() != null) {
                String base64Image = result.getText();
                byte[] decodedBytes = Base64.decode(base64Image, Base64.NO_WRAP);
                Bitmap reconstructedBitmap = BitmapFactory.decodeByteArray(decodedBytes, 0, decodedBytes.length);

                if (reconstructedBitmap != null) {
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
                        ivStreamResult.setImageBitmap(reconstructedBitmap);
                        tvReceptorStatus.setText(String.format(Locale.getDefault(),
                                "Recepción activa | FPS: %d | Payload: %d bytes", fpsToShow, payloadSize));
                    });
                }
            }

        } catch (Exception e) {
            Log.e(TAG, "Error procesando el fotograma escaneado", e);
        } finally {
            image.close();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (cameraExecutor != null) {
            cameraExecutor.shutdown();
        }
    }
}