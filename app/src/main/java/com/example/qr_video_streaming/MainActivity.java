package com.example.qr_video_streaming;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

public class MainActivity extends AppCompatActivity {

    private static final String KEY_PENDING_ACTIVITY = "pending_activity";

    private final ActivityResultLauncher<String> cameraPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    launchPendingActivity();
                } else {
                    pendingActivity = null;
                    Toast.makeText(this, "Permiso de cámara necesario", Toast.LENGTH_LONG).show();
                }
            });

    // Cuál activity lanzar tras pedir permiso
    private Class<?> pendingActivity = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        if (savedInstanceState != null) {
            String className = savedInstanceState.getString(KEY_PENDING_ACTIVITY);
            if (className != null) {
                try {
                    pendingActivity = Class.forName(className);
                } catch (ClassNotFoundException ignored) {
                    pendingActivity = null;
                }
            }
        }

        // Botón EMISOR
        findViewById(R.id.cardEmitter).setOnClickListener(v -> {
            pendingActivity = EmitterActivity.class;
            checkCameraAndLaunch();
        });

        // Botón RECEPTOR
        findViewById(R.id.cardReceiver).setOnClickListener(v -> {
            pendingActivity = ReceiverActivity.class;
            checkCameraAndLaunch();
        });
    }

    private void checkCameraAndLaunch() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            launchPendingActivity();
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA);
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (pendingActivity != null) {
            outState.putString(KEY_PENDING_ACTIVITY, pendingActivity.getName());
        }
    }

    private void launchPendingActivity() {
        if (pendingActivity != null) {
            Class<?> target = pendingActivity;
            pendingActivity = null;
            startActivity(new Intent(this, target));
        }
    }
}