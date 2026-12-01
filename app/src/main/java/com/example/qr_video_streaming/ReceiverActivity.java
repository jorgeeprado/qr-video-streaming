package com.example.qr_video_streaming;

import android.annotation.SuppressLint;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.Image;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.FocusMeteringAction;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.MeteringPoint;
import androidx.camera.core.Preview;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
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
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ReceiverActivity
 *
 * Pipeline inverso: CameraX (alta resolución) → ML Kit escanea QR → parseo del frame
 * (id + CRC) → Base45.decode → BitmapFactory (WebP/JPEG) → ImageView
 */
public class ReceiverActivity extends AppCompatActivity {

    private static final String TAG = "ReceiverActivity";

    /**
     * Resolución de análisis. La de por defecto (640×480) deja 2-3 px por módulo con un
     * QR denso y ML Kit falla a menudo; a ~1600×1200 cada módulo ocupa 5-8 px.
     * (Tamaño expresado en la orientación del sensor, apaisado.)
     */
    private static final Size ANALYSIS_SIZE = new Size(1600, 1200);

    private enum Status { SEARCHING, OK, INVALID }

    // ── UI ──────────────────────────────────────────────────────────────────
    private PreviewView previewView;
    private ImageView   ivReceivedImage;
    private TextView    tvReceivedFrames, tvLastTimestamp, tvStatus, tvReceivedInfo;

    // ── Estado (sólo se toca desde analysisExecutor) ────────────────────────
    private final AtomicBoolean isProcessingFrame = new AtomicBoolean(false);
    private int   lastFrameId   = -1;
    private int   framesShown   = 0;
    private int   framesLost    = 0;
    private long  lastFrameTime = 0;
    private float smoothedFps   = 0f;
    private Status status       = null;

    private BarcodeScanner barcodeScanner;
    private ProcessCameraProvider cameraProvider;
    private Camera camera;

    // DiscardPolicy evita RejectedExecutionException si ML Kit completa un frame tras shutdown().
    private final ExecutorService analysisExecutor = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<>(),
            new ThreadPoolExecutor.DiscardPolicy());

    private final SimpleDateFormat sdf = new SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_receiver);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        bindViews();
        setupBarcodeScanner();
        setupTapToFocus();
        startCamera();
    }

    private void bindViews() {
        previewView      = findViewById(R.id.previewReceiver);
        ivReceivedImage  = findViewById(R.id.ivReceivedImage);
        tvReceivedFrames = findViewById(R.id.tvReceivedFrames);
        tvLastTimestamp  = findViewById(R.id.tvLastTimestamp);
        tvStatus         = findViewById(R.id.tvStatus);
        tvReceivedInfo   = findViewById(R.id.tvReceivedInfo);
    }

    private void setupBarcodeScanner() {
        BarcodeScannerOptions options = new BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build();
        barcodeScanner = BarcodeScanning.getClient(options);
    }

    /** Tocar la vista previa enfoca en ese punto (útil al acercarse a la pantalla emisora). */
    @SuppressLint("ClickableViewAccessibility")
    private void setupTapToFocus() {
        previewView.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_UP && camera != null) {
                MeteringPoint point = previewView.getMeteringPointFactory()
                        .createPoint(event.getX(), event.getY());
                camera.getCameraControl().startFocusAndMetering(
                        new FocusMeteringAction.Builder(point)
                                .setAutoCancelDuration(3, TimeUnit.SECONDS)
                                .build());
            }
            return true;
        });
    }

    // ── CameraX setup ───────────────────────────────────────────────────────
    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                ProcessCameraProvider provider = future.get();
                if (isFinishing() || isDestroyed()) return;
                cameraProvider = provider;
                bindCameraUseCases(provider);
            } catch (ExecutionException | InterruptedException e) {
                Log.e(TAG, "Error starting camera", e);
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void bindCameraUseCases(@NonNull ProcessCameraProvider provider) {
        Preview preview = new Preview.Builder().build();
        preview.setSurfaceProvider(previewView.getSurfaceProvider());

        ResolutionSelector resolutionSelector = new ResolutionSelector.Builder()
                .setResolutionStrategy(new ResolutionStrategy(ANALYSIS_SIZE,
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                .build();

        ImageAnalysis imageAnalysis = new ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build();
        imageAnalysis.setAnalyzer(analysisExecutor, this::analyzeImage);

        provider.unbindAll();
        camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageAnalysis);
    }

    // ── Core pipeline ────────────────────────────────────────────────────────
    @androidx.camera.core.ExperimentalGetImage
    private void analyzeImage(@NonNull ImageProxy imageProxy) {
        if (isFinishing() || isDestroyed() || isProcessingFrame.getAndSet(true)) {
            imageProxy.close();
            return;
        }
        Image mediaImage = imageProxy.getImage();
        if (mediaImage == null) {
            imageProxy.close();
            isProcessingFrame.set(false);
            return;
        }

        InputImage inputImage = InputImage.fromMediaImage(
                mediaImage, imageProxy.getImageInfo().getRotationDegrees());

        // Los listeners corren en analysisExecutor (no en el hilo principal) y en orden.
        barcodeScanner.process(inputImage)
                .addOnSuccessListener(analysisExecutor, this::handleBarcodes)
                .addOnFailureListener(analysisExecutor, e -> Log.w(TAG, "Barcode scan failed", e))
                .addOnCompleteListener(analysisExecutor, task -> {
                    imageProxy.close();
                    isProcessingFrame.set(false);
                });
    }

    private void handleBarcodes(@NonNull List<Barcode> barcodes) {
        if (barcodes.isEmpty()) {
            setStatus(Status.SEARCHING);
            return;
        }

        for (Barcode barcode : barcodes) {
            QrFrameCodec.Frame frame = QrFrameCodec.parseFrame(barcode.getRawValue());
            if (frame == null) continue;  // QR ajeno o corrupto (CRC no coincide)

            setStatus(Status.OK);
            // La cámara ve el mismo QR muchas veces: sólo se procesa cuando cambia.
            if (frame.id == lastFrameId) return;

            Bitmap bitmap = BitmapFactory.decodeByteArray(frame.payload, 0, frame.payload.length);
            if (bitmap == null) continue;

            if (lastFrameId >= 0 && frame.id > lastFrameId) {
                framesLost += frame.id - lastFrameId - 1;
            } else if (frame.id < lastFrameId) {
                framesLost = 0;   // el emisor se ha reiniciado
                framesShown = 0;
                lastFrameTime = 0;
                smoothedFps = 0f;
            }
            lastFrameId = frame.id;
            framesShown++;

            long now = SystemClock.elapsedRealtime();
            if (lastFrameTime > 0) {
                float instant = 1000f / Math.max(1, now - lastFrameTime);
                smoothedFps = smoothedFps == 0f ? instant : (0.3f * instant + 0.7f * smoothedFps);
            }
            lastFrameTime = now;

            int total = framesShown + framesLost;
            float pct = total > 0 ? (100f * framesShown / total) : 100f;
            String framesText = String.format(Locale.US,
                    "Frames: %d · Perdidos: %d (%.0f%%)", framesShown, framesLost, pct);
            String timeText = "Último: " + sdf.format(new Date());
            String infoText = String.format(Locale.US, "#%d · %d×%d · %d B · %.1f fps",
                    frame.id, bitmap.getWidth(), bitmap.getHeight(), frame.payload.length, smoothedFps);

            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                // El ImageView escala con filtrado bilineal; no hace falta crear un
                // bitmap de 512×512 en cada frame.
                ivReceivedImage.setImageBitmap(bitmap);
                tvReceivedFrames.setText(framesText);
                tvLastTimestamp.setText(timeText);
                tvReceivedInfo.setText(infoText);
            });
            return;
        }
        setStatus(Status.INVALID);
    }

    /** Sólo toca la UI cuando el estado cambia (antes se posteaba en cada frame). */
    private void setStatus(Status newStatus) {
        if (newStatus == status) return;
        status = newStatus;
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            switch (newStatus) {
                case OK:
                    tvStatus.setText("● QR OK");
                    tvStatus.setTextColor(0xFF00FF88);
                    break;
                case INVALID:
                    tvStatus.setText("● QR no válido");
                    tvStatus.setTextColor(0xFFFFAA00);
                    break;
                default:
                    tvStatus.setText("● Buscando QR...");
                    tvStatus.setTextColor(0xFF00BFFF);
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (cameraProvider != null) {
            cameraProvider.unbindAll();
        }
        if (barcodeScanner != null) {
            analysisExecutor.execute(barcodeScanner::close);
        }
        analysisExecutor.shutdown();
    }
}
