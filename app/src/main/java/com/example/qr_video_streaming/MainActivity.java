package com.example.qr_video_streaming;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.button.MaterialButton;

public class MainActivity extends AppCompatActivity {

    private Class<?> pendingTargetActivity;

    private final ActivityResultLauncher<String> requestPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), isGranted -> {
                if (isGranted) {
                    if (pendingTargetActivity != null) {
                        startActivity(new Intent(MainActivity.this, pendingTargetActivity));
                        pendingTargetActivity = null;
                    }
                } else {
                    Toast.makeText(this, "Se requiere permiso de cámara para continuar", Toast.LENGTH_SHORT).show();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        MaterialButton btnEmisor = findViewById(R.id.btnEmisor);
        MaterialButton btnReceptor = findViewById(R.id.btnReceptor);

        btnEmisor.setOnClickListener(v -> launchMode(EmisorActivity.class));
        btnReceptor.setOnClickListener(v -> launchMode(ReceptorActivity.class));
    }

    private void launchMode(Class<?> targetActivity) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            startActivity(new Intent(this, targetActivity));
        } else {
            pendingTargetActivity = targetActivity;
            requestPermissionLauncher.launch(Manifest.permission.CAMERA);
        }
    }
}