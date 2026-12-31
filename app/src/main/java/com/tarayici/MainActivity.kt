package com.tarayici

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.ar.core.ArCoreApk

class MainActivity : ComponentActivity() {

    private lateinit var statusText: TextView
    private lateinit var startButton: Button
    private lateinit var saveButton: Button
    private var isScanning = false

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                checkArAvailabilityAndReady()
            } else {
                statusText.text = "Kamera izni verilmedi. Ayarlardan izin açın."
                Toast.makeText(this, "Kamera izni gerekli", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)

        val root = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#101418"))
        }

        val previewPlaceholder = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.parseColor("#182026"))
        }

        statusText = TextView(this).apply {
            text = "Kamera kontrol ediliyor..."
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(36, 36, 36, 36)
        }

        val controlsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(28, 20, 28, 28)
            setBackgroundColor(Color.parseColor("#CC0D1114"))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }

        startButton = Button(this).apply {
            text = "Başlat"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 16
            }
            setOnClickListener {
                if (!hasCameraPermission()) {
                    requestCameraPermission()
                    return@setOnClickListener
                }
                isScanning = !isScanning
                startButton.text = if (isScanning) "Durdur" else "Başlat"
                statusText.text = if (isScanning) {
                    "Tarama aktif (kamera/AR oturumunu bağlayın)"
                } else {
                    "Tarama duraklatıldı"
                }
            }
        }

        saveButton = Button(this).apply {
            text = "Kaydet"
            isEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = 16
            }
            setOnClickListener {
                Toast.makeText(this@MainActivity, "Kaydetme kancası hazır", Toast.LENGTH_SHORT).show()
            }
        }

        controlsBar.addView(startButton)
        controlsBar.addView(saveButton)

        root.addView(previewPlaceholder)
        root.addView(statusText)
        root.addView(controlsBar)
        setContentView(root)

        // Alt sistem tuşları ve çentik boşluklarını butonların üstüne taşı
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            statusText.setPadding(36, systemBars.top + 28, 36, 24)
            controlsBar.setPadding(28, 20, 28, systemBars.bottom + 28)
            insets
        }

        ensureCameraFlow()
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestCameraPermission() {
        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun ensureCameraFlow() {
        if (hasCameraPermission()) {
            checkArAvailabilityAndReady()
        } else {
            requestCameraPermission()
        }
    }

    private fun checkArAvailabilityAndReady() {
        val availability = ArCoreApk.getInstance().checkAvailability(this)
        statusText.text = if (availability.isSupported) {
            "Kamera izni tamam • ARCore destekleniyor"
        } else {
            "Kamera izni tamam • Bu cihazda ARCore yok (standart mod)"
        }
        saveButton.isEnabled = true
    }
}
