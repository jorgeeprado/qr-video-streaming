package com.example.qr_video_streaming;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

public class MainActivity extends AppCompatActivity {

    private final ActivityResultLauncher<String> cameraPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) {
                    launchPendingActivity();
                } else {
                    Toast.makeText(this, "Permiso de cámara necesario", Toast.LENGTH_LONG).show();
                }
            });

    // Cuál activity lanzar tras pedir permiso
    private Class<?> pendingActivity = null;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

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

    private void launchPendingActivity() {
        if (pendingActivity != null) {
            startActivity(new Intent(this, pendingActivity));
        }
    }
}