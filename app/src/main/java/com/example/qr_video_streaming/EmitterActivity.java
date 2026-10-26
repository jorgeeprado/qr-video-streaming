package com.example.qr_video_streaming;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.SeekBar;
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
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * EmitterActivity
 *
 * Pipeline: Cámara → Bitmap → escalar → JPEG → Base64 → QR → pantalla
 *
 * Parámetros ajustables en tiempo real:
 *  - Intervalo de captura (1, 2, 3, 4, 5 segundos)
 *  - Calidad JPEG (5–30)
 */
public class EmitterActivity extends AppCompatActivity {

    private static final String TAG = "EmitterActivity";

    // Resolución fija de salida para la imagen (px)
    private static final int IMG_WIDTH  = 64;
    private static final int IMG_HEIGHT = 64;

    // Tamaño del QR generado en pantalla (px)
    private static final int QR_SIZE = 900;

    // Intervalos disponibles en segundos (índice 0–4)
    private static final int[] INTERVALS_SEC = {1, 2, 3, 4, 5};

    // Rangos para calidad JPEG (seekbar 0-90 → calidad 5-95)
    private static final int QUALITY_OFFSET = 5;

    // ── UI ──────────────────────────────────────────────────────────────────
    private PreviewView previewView;
    private ImageView   ivQrCode;
    private TextView    tvBytes, tvBase64Len, tvFrameCount, tvQuality;
    private TextView    tvIntervalLabel, tvQualityLabel;
    private SeekBar     seekInterval, seekQuality;
    private Button      btnStartStop;

    // ── Estado ──────────────────────────────────────────────────────────────
    private final AtomicBoolean running      = new AtomicBoolean(false);
    private final AtomicInteger frameCounter = new AtomicInteger(0);

    // Última imagen capturada (bytes YUV convertidos a JPEG)
    private volatile byte[] latestImageData = null;
    // Rotación del sensor en el momento de la captura (grados)
    private volatile int latestRotation = 0;

    private int intervalMs  = 2000;  // default 2s
    private int jpegQuality = 15;    // default 15%

    // ── Threads ─────────────────────────────────────────────────────────────
    private final ExecutorService cameraExecutor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Future<?> processingTask = null;
    private final ExecutorService processingExecutor = Executors.newSingleThreadExecutor();

    // ── CameraX ─────────────────────────────────────────────────────────────
    private ProcessCameraProvider cameraProvider;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_emitter);
        bindViews();
        setupControls();
        startCamera();
    }

    // ── Bind views ──────────────────────────────────────────────────────────
    private void bindViews() {
        previewView    = findViewById(R.id.previewEmitter);
        ivQrCode       = findViewById(R.id.ivQrCode);
        tvBytes        = findViewById(R.id.tvBytes);
        tvBase64Len    = findViewById(R.id.tvBase64Len);
        tvFrameCount   = findViewById(R.id.tvFrameCount);
        tvQuality      = findViewById(R.id.tvQuality);
        tvIntervalLabel = findViewById(R.id.tvIntervalLabel);
        tvQualityLabel  = findViewById(R.id.tvQualityLabel);
        seekInterval   = findViewById(R.id.seekInterval);
        seekQuality    = findViewById(R.id.seekQuality);
        btnStartStop   = findViewById(R.id.btnStartStop);
    }

    // ── Setup controls ──────────────────────────────────────────────────────
    private void setupControls() {
        // Intervalo
        seekInterval.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                intervalMs = INTERVALS_SEC[p] * 1000;
                tvIntervalLabel.setText("Intervalo: " + INTERVALS_SEC[p] + "s");
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });

        // Calidad JPEG
        seekQuality.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                jpegQuality = p + QUALITY_OFFSET;
                tvQualityLabel.setText("Calidad JPEG: " + jpegQuality);
                // Advertir si los bytes Base64 pueden superar el límite del QR (~2953 bytes)
                String warn = jpegQuality > 50 ? " ⚠" : "";
                tvQuality.setText("Calidad: " + jpegQuality + "%  |  " + IMG_WIDTH + "×" + IMG_HEIGHT + " px" + warn);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });

        // Botón Start / Stop
        btnStartStop.setOnClickListener(v -> {
            if (running.get()) {
                stopProcessing();
            } else {
                startProcessing();
            }
        });
    }

    // ── CameraX setup ───────────────────────────────────────────────────────
    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> future =
                ProcessCameraProvider.getInstance(this);

        future.addListener(() -> {
            try {
                cameraProvider = future.get();
                bindCameraUseCases();
            } catch (ExecutionException | InterruptedException e) {
                Log.e(TAG, "Error starting camera", e);
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void bindCameraUseCases() {
        CameraSelector selector = CameraSelector.DEFAULT_BACK_CAMERA;

        Preview preview = new Preview.Builder().build();
        preview.setSurfaceProvider(previewView.getSurfaceProvider());

        // ImageAnalysis para capturar frames
        ImageAnalysis imageAnalysis = new ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build();

        imageAnalysis.setAnalyzer(cameraExecutor, image -> {
            // Guardar la rotación del sensor antes de convertir
            latestRotation = image.getImageInfo().getRotationDegrees();
            // Convertir YUV → JPEG → guardar como último frame disponible
            latestImageData = imageProxyToJpegBytes(image, jpegQuality);
            image.close();
        });

        cameraProvider.unbindAll();
        cameraProvider.bindToLifecycle(this, selector, preview, imageAnalysis);
    }

    // ── Processing loop ─────────────────────────────────────────────────────
    private void startProcessing() {
        running.set(true);
        btnStartStop.setText("⏹  DETENER");

        processingTask = processingExecutor.submit(() -> {
            while (running.get()) {
                try {
                    processAndShowQr();
                    Thread.sleep(intervalMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        });
    }

    private void stopProcessing() {
        running.set(false);
        if (processingTask != null) {
            processingTask.cancel(true);
        }
        mainHandler.post(() -> btnStartStop.setText("▶  INICIAR"));
    }

    // ── Core pipeline ────────────────────────────────────────────────────────
    /**
     * 1. Toma el último JPEG disponible de la cámara
     * 2. Lo decodifica a Bitmap, lo escala a IMG_WIDTH x IMG_HEIGHT
     * 3. Lo recomprime a JPEG con jpegQuality
     * 4. Lo codifica en Base64
     * 5. Genera un QR con ZXing
     * 6. Muestra el QR en pantalla
     */
    private void processAndShowQr() {
        byte[] rawJpeg = latestImageData;
        if (rawJpeg == null) return;

        // 1. Decode
        Bitmap original = BitmapFactory.decodeByteArray(rawJpeg, 0, rawJpeg.length);
        if (original == null) return;

        // 1b. Corregir rotación del sensor (el sensor captura en landscape)
        int rotation = latestRotation;
        Bitmap upright;
        if (rotation != 0) {
            Matrix matrix = new Matrix();
            matrix.postRotate(rotation);
            upright = Bitmap.createBitmap(original, 0, 0,
                    original.getWidth(), original.getHeight(), matrix, true);
            original.recycle();
        } else {
            upright = original;
        }

        // 1c. Escalar a resolución de transmisión
        Bitmap scaled = Bitmap.createScaledBitmap(upright, IMG_WIDTH, IMG_HEIGHT, true);
        upright.recycle();

        // 2. Compress to JPEG
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        scaled.compress(Bitmap.CompressFormat.JPEG, jpegQuality, baos);
        scaled.recycle();

        byte[] jpegBytes = baos.toByteArray();

        // 3. Encode to Base64
        String base64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP);

        // 4. Generate QR
        Bitmap qrBitmap = generateQr(base64);
        if (qrBitmap == null) return;

        // 5. Update UI
        int frameNum = frameCounter.incrementAndGet();
        final int bytes    = jpegBytes.length;
        final int b64Len   = base64.length();

        mainHandler.post(() -> {
            ivQrCode.setImageBitmap(qrBitmap);
            // Animación de pulso rápida
            ivQrCode.setAlpha(0.3f);
            ivQrCode.animate().alpha(1f).setDuration(150).start();

            tvBytes.setText("Bytes JPEG: " + bytes + " B");
            tvBase64Len.setText("Base64: " + b64Len + " chars");
            tvFrameCount.setText("Frames: " + frameNum);
        });
    }

    // ── ZXing QR generation ─────────────────────────────────────────────────
    private Bitmap generateQr(String content) {
        QRCodeWriter writer = new QRCodeWriter();
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.L);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.MARGIN, 1); // margen mínimo

        try {
            BitMatrix matrix = writer.encode(content, BarcodeFormat.QR_CODE, QR_SIZE, QR_SIZE, hints);
            int width  = matrix.getWidth();
            int height = matrix.getHeight();
            int[] pixels = new int[width * height];

            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    pixels[y * width + x] = matrix.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
                }
            }

            Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            bmp.setPixels(pixels, 0, width, 0, 0, width, height);
            return bmp;

        } catch (WriterException e) {
            Log.e(TAG, "QR generation failed: " + e.getMessage());
            return null;
        }
    }

    // ── YUV → JPEG conversion ────────────────────────────────────────────────
    /**
     * Convierte un ImageProxy (formato YUV_420_888) a JPEG byte array.
     */
    private byte[] imageProxyToJpegBytes(@NonNull ImageProxy image, int quality) {
        ImageProxy.PlaneProxy[] planes = image.getPlanes();
        ByteBuffer yBuffer  = planes[0].getBuffer();
        ByteBuffer uBuffer  = planes[1].getBuffer();
        ByteBuffer vBuffer  = planes[2].getBuffer();

        int ySize = yBuffer.remaining();
        int uSize = uBuffer.remaining();
        int vSize = vBuffer.remaining();

        byte[] nv21 = new byte[ySize + uSize + vSize];
        yBuffer.get(nv21, 0, ySize);
        // NV21: V before U
        vBuffer.get(nv21, ySize, vSize);
        uBuffer.get(nv21, ySize + vSize, uSize);

        YuvImage yuvImage = new YuvImage(nv21, ImageFormat.NV21,
                image.getWidth(), image.getHeight(), null);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        yuvImage.compressToJpeg(
                new Rect(0, 0, image.getWidth(), image.getHeight()),
                quality,
                out);
        return out.toByteArray();
    }

    // ── Lifecycle ────────────────────────────────────────────────────────────
    @Override
    protected void onDestroy() {
        super.onDestroy();
        stopProcessing();
        cameraExecutor.shutdown();
        processingExecutor.shutdown();
    }
}
