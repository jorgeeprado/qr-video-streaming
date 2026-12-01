package com.example.qr_video_streaming;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.drawable.BitmapDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.WindowManager;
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
import com.google.zxing.qrcode.decoder.Mode;
import com.google.zxing.qrcode.decoder.Version;

import java.io.ByteArrayOutputStream;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * EmitterActivity
 *
 * Pipeline: Cámara (RGBA) → recorte cuadrado + rotación → escalado progresivo →
 *           WebP/JPEG con la calidad máxima que cabe en el QR → Base45 → QR → pantalla
 *
 * Parámetros ajustables en tiempo real:
 *  - Intervalo entre frames
 *  - Resolución de la imagen transmitida
 *  - Versión máxima del QR (densidad): más alta = más calidad, pero más difícil de leer
 *  - Códec (WebP / JPEG)
 *
 * La calidad de compresión ya no se elige a mano: se busca (búsqueda binaria) la más alta
 * cuyo resultado cabe en el QR. Así nunca se genera un QR que no quepa o sea ilegible.
 */
public class EmitterActivity extends AppCompatActivity {

    private static final String TAG = "EmitterActivity";

    private static final int[] INTERVALS_MS = {250, 500, 1000, 2000, 3000, 5000};
    private static final int[] RESOLUTIONS  = {48, 64, 80, 96, 112, 128, 160};
    private static final int MIN_QR_VERSION = 10;   // seekQrVersion 0..30 → versión 10..40
    private static final int MIN_QUALITY = 5;
    private static final int MAX_QUALITY = 95;
    private static final int MIN_RESOLUTION = 24;

    /** Margen blanco del QR en módulos (el estándar exige 4). */
    private static final int QR_QUIET_ZONE = 4;

    // ── UI ──────────────────────────────────────────────────────────────────
    private PreviewView previewView;
    private ImageView   ivQrCode;
    private TextView    tvImageInfo, tvQrInfo, tvFrameCount, tvCompression;
    private TextView    tvIntervalLabel, tvResolutionLabel, tvQrVersionLabel;
    private SeekBar     seekInterval, seekResolution, seekQrVersion;
    private Button      btnStartStop, btnCodec;

    // ── Estado (leído desde el hilo de la cámara) ───────────────────────────
    private final AtomicBoolean running      = new AtomicBoolean(false);
    private final AtomicInteger frameCounter = new AtomicInteger(0);
    private volatile int     intervalMs   = 1000;
    private volatile int     resolution   = 96;
    private volatile int     maxQrVersion = 25;
    private volatile boolean useWebp      = true;
    private volatile long    lastEmitMs   = 0;

    private ProcessCameraProvider cameraProvider;
    private final ExecutorService cameraExecutor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_emitter);

        // Pantalla siempre encendida y al máximo brillo: el QR se lee mucho mejor.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL;
        getWindow().setAttributes(lp);

        bindViews();
        setupControls();
        startCamera();
    }

    // ── Bind views ──────────────────────────────────────────────────────────
    private void bindViews() {
        previewView       = findViewById(R.id.previewEmitter);
        ivQrCode          = findViewById(R.id.ivQrCode);
        tvImageInfo       = findViewById(R.id.tvImageInfo);
        tvQrInfo          = findViewById(R.id.tvQrInfo);
        tvFrameCount      = findViewById(R.id.tvFrameCount);
        tvCompression     = findViewById(R.id.tvCompression);
        tvIntervalLabel   = findViewById(R.id.tvIntervalLabel);
        tvResolutionLabel = findViewById(R.id.tvResolutionLabel);
        tvQrVersionLabel  = findViewById(R.id.tvQrVersionLabel);
        seekInterval      = findViewById(R.id.seekInterval);
        seekResolution    = findViewById(R.id.seekResolution);
        seekQrVersion     = findViewById(R.id.seekQrVersion);
        btnStartStop      = findViewById(R.id.btnStartStop);
        btnCodec          = findViewById(R.id.btnCodec);
    }

    // ── Setup controls ──────────────────────────────────────────────────────
    private void setupControls() {
        seekInterval.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                intervalMs = INTERVALS_MS[p];
                tvIntervalLabel.setText(String.format(Locale.US,
                        "Intervalo: %.2fs (%.1f fps)", intervalMs / 1000f, 1000f / intervalMs));
            }
        });
        seekResolution.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                resolution = RESOLUTIONS[p];
                tvResolutionLabel.setText("Resolución: " + resolution + "×" + resolution + " px");
            }
        });
        seekQrVersion.setOnSeekBarChangeListener(new SimpleSeekListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                maxQrVersion = MIN_QR_VERSION + p;
                int modules = 17 + 4 * maxQrVersion;
                int bytes = QrFrameCodec.maxPayloadBytes(alphanumericCapacity(maxQrVersion), 9999);
                String hint = maxQrVersion > 30 ? "  ⚠ difícil de leer" : "";
                tvQrVersionLabel.setText("QR máx: v" + maxQrVersion + " (" + modules + "×" + modules
                        + ") ≈ " + bytes + " B" + hint);
            }
        });

        // Refrescar etiquetas con los valores iniciales del layout
        refreshSeekLabels();

        btnCodec.setOnClickListener(v -> {
            useWebp = !useWebp;
            btnCodec.setText(useWebp ? "Códec: WebP" : "Códec: JPEG");
        });

        btnStartStop.setOnClickListener(v -> {
            if (running.get()) stopProcessing(); else startProcessing();
        });
    }

    private void refreshSeekLabels() {
        // setProgress con el mismo valor no dispara el listener: lo forzamos.
        for (SeekBar sb : new SeekBar[]{seekInterval, seekResolution, seekQrVersion}) {
            int p = sb.getProgress();
            sb.setProgress(p == 0 ? 1 : 0);
            sb.setProgress(p);
        }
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

    private void bindCameraUseCases(@NonNull ProcessCameraProvider cameraProvider) {
        Preview preview = new Preview.Builder().build();
        preview.setSurfaceProvider(previewView.getSurfaceProvider());

        // RGBA directamente: evita la conversión YUV→NV21 manual (que ignoraba el
        // rowStride/pixelStride y corrompía la imagen en muchos móviles) y la doble
        // compresión JPEG del frame completo.
        ImageAnalysis imageAnalysis = new ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build();

        imageAnalysis.setAnalyzer(cameraExecutor, image -> {
            try {
                long now = SystemClock.elapsedRealtime();
                // Sólo se procesa un frame cada intervalMs; el resto se descartan sin coste.
                if (running.get() && now - lastEmitMs >= intervalMs) {
                    lastEmitMs = now;
                    emitFrame(image);
                }
            } catch (Exception e) {
                Log.e(TAG, "Error procesando frame", e);
            } finally {
                image.close();
            }
        });

        cameraProvider.unbindAll();
        cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageAnalysis);
    }

    private void startProcessing() {
        lastEmitMs = 0;
        running.set(true);
        btnStartStop.setText("⏹  DETENER");
    }

    private void stopProcessing() {
        running.set(false);
        btnStartStop.setText("▶  INICIAR");
    }

    // ── Core pipeline ────────────────────────────────────────────────────────
    private void emitFrame(@NonNull ImageProxy image) {
        Bitmap frame = image.toBitmap();
        Bitmap small = cropRotateDownscale(frame, image.getImageInfo().getRotationDegrees(), resolution);

        // El id sólo avanza si el frame se emite (si no, el receptor contaría pérdidas falsas).
        int frameId = frameCounter.get() + 1;
        int maxBytes = QrFrameCodec.maxPayloadBytes(alphanumericCapacity(maxQrVersion), frameId);
        boolean webp = useWebp;

        Encoded enc = encodeToFit(small, maxBytes, webp);
        if (enc == null) {
            Log.w(TAG, "La imagen no cabe en el QR ni a calidad mínima");
            return;
        }

        String content = QrFrameCodec.buildFrame(frameId, enc.data);
        Bitmap qr = generateQr(content);
        if (qr == null) return;
        frameCounter.set(frameId);

        int modules = qr.getWidth() - 2 * QR_QUIET_ZONE;
        int version = (modules - 17) / 4;
        int rawBytes = enc.size * enc.size * 3;   // RGB 24 bits sin comprimir
        String imageInfo = String.format(Locale.US, "%s %d×%d q=%d · %d B",
                webp ? "WebP" : "JPEG", enc.size, enc.size, enc.quality, enc.data.length);
        String qrInfo = String.format(Locale.US, "QR v%d (%d×%d) · %d chars",
                version, modules, modules, content.length());
        float fc = rawBytes / (float) enc.data.length;
        float bpp = (8f * enc.data.length) / (enc.size * enc.size);
        float cr = (1f - enc.data.length / (float) rawBytes) * 100f;
        String compression = String.format(Locale.US,
                "FC %.1f:1 · %.2f bpp · CR %.1f%%", fc, bpp, cr);

        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            // Sin filtrado: los módulos se escalan con vecino más próximo y quedan nítidos.
            // (Antes había un fade de opacidad 0.3→1 que dejaba el QR ilegible 150 ms por frame.)
            BitmapDrawable drawable = new BitmapDrawable(getResources(), qr);
            drawable.setFilterBitmap(false);
            drawable.setAntiAlias(false);
            ivQrCode.setImageDrawable(drawable);

            tvImageInfo.setText(imageInfo);
            tvQrInfo.setText(qrInfo);
            tvCompression.setText(compression);
            tvFrameCount.setText("Frames: " + frameId);
        });
    }

    /**
     * Recorte central cuadrado (sin deformar), rotación según el sensor y reducción
     * progresiva a la mitad hasta llegar a la resolución final. Reducir de golpe 480→96
     * con bilineal sólo mira 4 píxeles y produce aliasing (ruido que además ocupa bytes).
     */
    private static Bitmap cropRotateDownscale(Bitmap src, int rotation, int target) {
        int side = Math.min(src.getWidth(), src.getHeight());
        Matrix m = new Matrix();
        m.postRotate(rotation);
        Bitmap cur = Bitmap.createBitmap(src, (src.getWidth() - side) / 2,
                (src.getHeight() - side) / 2, side, side, m, true);
        if (cur != src) src.recycle();

        while (cur.getWidth() / 2 >= target) {
            cur = replace(cur, Bitmap.createScaledBitmap(cur, cur.getWidth() / 2, cur.getHeight() / 2, true));
        }
        if (cur.getWidth() != target) {
            cur = replace(cur, Bitmap.createScaledBitmap(cur, target, target, true));
        }
        return cur;
    }

    private static Bitmap replace(Bitmap old, Bitmap next) {
        if (next != old) old.recycle();
        return next;
    }

    private static final class Encoded {
        final byte[] data; final int quality; final int size;
        Encoded(byte[] data, int quality, int size) { this.data = data; this.quality = quality; this.size = size; }
    }

    /**
     * Búsqueda binaria de la calidad más alta cuyo resultado ocupa ≤ maxBytes.
     * Si ni con calidad mínima cabe, se reduce la resolución y se reintenta.
     */
    private static Encoded encodeToFit(Bitmap bmp, int maxBytes, boolean webp) {
        Bitmap cur = bmp;
        try {
            while (true) {
                byte[] best = null;
                int bestQ = -1;
                int lo = MIN_QUALITY, hi = MAX_QUALITY;
                while (lo <= hi) {
                    int q = (lo + hi) >>> 1;
                    byte[] data = compress(cur, q, webp);
                    if (data.length <= maxBytes) { best = data; bestQ = q; lo = q + 1; }
                    else hi = q - 1;
                }
                if (best != null) return new Encoded(best, bestQ, cur.getWidth());

                int next = cur.getWidth() * 3 / 4;
                if (next < MIN_RESOLUTION) return null;
                cur = replace(cur, Bitmap.createScaledBitmap(cur, next, next, true));
            }
        } finally {
            cur.recycle();
        }
    }

    @SuppressWarnings("deprecation")
    private static byte[] compress(Bitmap bmp, int quality, boolean webp) {
        Bitmap.CompressFormat format;
        if (!webp) {
            format = Bitmap.CompressFormat.JPEG;
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            format = Bitmap.CompressFormat.WEBP_LOSSY;
        } else {
            format = Bitmap.CompressFormat.WEBP;  // con calidad < 100 es lossy
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        bmp.compress(format, quality, out);
        return out.toByteArray();
    }

    /** Caracteres alfanuméricos que caben en un QR de la versión dada con corrección L. */
    static int alphanumericCapacity(int versionNumber) {
        Version v = Version.getVersionForNumber(versionNumber);
        int dataCodewords = v.getTotalCodewords()
                - v.getECBlocksForLevel(ErrorCorrectionLevel.L).getTotalECCodewords();
        int bits = dataCodewords * 8 - 4 - Mode.ALPHANUMERIC.getCharacterCountBits(v);
        return (bits / 11) * 2 + (bits % 11 >= 6 ? 1 : 0);
    }

    // ── ZXing QR generation ─────────────────────────────────────────────────
    /** Genera el QR a 1 píxel por módulo; el ImageView lo escala sin filtrar. */
    private static Bitmap generateQr(String content) {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        // L = 7% de redundancia: la pantalla es un canal limpio, preferimos capacidad.
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.L);
        hints.put(EncodeHintType.MARGIN, QR_QUIET_ZONE);
        // Sin CHARACTER_SET: el contenido es todo alfanumérico y ZXing elige ese modo.

        try {
            BitMatrix matrix = new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints);
            int w = matrix.getWidth(), h = matrix.getHeight();
            int[] pixels = new int[w * h];
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    pixels[row + x] = matrix.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
                }
            }
            return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888);
        } catch (WriterException | IllegalArgumentException e) {
            Log.e(TAG, "QR generation failed: " + e.getMessage());
            return null;
        }
    }

    // ── Lifecycle ────────────────────────────────────────────────────────────
    @Override
    protected void onDestroy() {
        super.onDestroy();
        running.set(false);
        if (cameraProvider != null) {
            cameraProvider.unbindAll();
        }
        cameraExecutor.shutdown();
    }

    private abstract static class SimpleSeekListener implements SeekBar.OnSeekBarChangeListener {
        @Override public void onStartTrackingTouch(SeekBar s) {}
        @Override public void onStopTrackingTouch(SeekBar s) {}
    }
}
