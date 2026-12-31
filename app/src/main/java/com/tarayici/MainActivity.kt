package com.tarayici

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.opengl.GLES20
import android.opengl.GLSurfaceView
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
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class MainActivity : ComponentActivity() {

    private lateinit var statusText: TextView
    private lateinit var startButton: Button
    private lateinit var saveButton: Button
    private lateinit var glSurfaceView: GLSurfaceView

    private var arSession: Session? = null
    private var installRequested = false
    private var isScanning = false
    private var arSupported = false
    private var lastFrameTimestampNs: Long = 0L

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                initArSessionIfPossible()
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

        glSurfaceView = GLSurfaceView(this).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(2)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setRenderer(object : GLSurfaceView.Renderer {
                override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
                    GLES20.glClearColor(0.06f, 0.08f, 0.10f, 1.0f)
                }

                override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
                    GLES20.glViewport(0, 0, width, height)
                    arSession?.setDisplayGeometry(
                        display?.rotation ?: 0,
                        width,
                        height
                    )
                }

                override fun onDrawFrame(gl: GL10?) {
                    GLES20.glClear(GLES20.glClearColor(0.06f, 0.08f, 0.10f, 1.0f).let {
                        GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT
                    })

                    val session = arSession ?: return
                    if (!isScanning) return

                    try {
                        val frame = session.update()
                        lastFrameTimestampNs = frame.timestamp
                    } catch (_: Exception) {
                        // Geçici kare/izleme hatalarında oturumu düşürme
                    }
                }
            })
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }

        statusText = TextView(this).apply {
            text = "Kamera ve AR kontrol ediliyor..."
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
                if (arSession == null) {
                    initArSessionIfPossible()
                }
                if (arSession == null) {
                    Toast.makeText(
                        this@MainActivity,
                        "Bu cihazda ARCore oturumu açılamadı",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }

                isScanning = !isScanning
                if (isScanning) {
                    resumeArSession()
                    startButton.text = "Durdur"
                    statusText.text = "AR oturumu aktif (tarama sürüyor)"
                } else {
                    arSession?.pause()
                    startButton.text = "Başlat"
                    statusText.text = "AR oturumu duraklatıldı"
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
                val outFile = saveScanSnapshot()
                Toast.makeText(
                    this@MainActivity,
                    "Kayıt alındı: ${outFile.name}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        controlsBar.addView(startButton)
        controlsBar.addView(saveButton)

        root.addView(glSurfaceView)
        root.addView(statusText)
        root.addView(controlsBar)
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            statusText.setPadding(36, systemBars.top + 28, 36, 24)
            controlsBar.setPadding(28, 20, 28, systemBars.bottom + 28)
            insets
        }

        if (hasCameraPermission()) {
            initArSessionIfPossible()
        } else {
            requestCameraPermission()
        }
    }

    override fun onResume() {
        super.onResume()
        glSurfaceView.onResume()
        if (hasCameraPermission() && arSession == null) {
            initArSessionIfPossible()
        }
        if (isScanning) {
            resumeArSession()
        }
    }

    override fun onPause() {
        if (isScanning) {
            arSession?.pause()
        }
        glSurfaceView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        arSession?.close()
        arSession = null
        super.onDestroy()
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

    private fun initArSessionIfPossible() {
        try {
            when (ArCoreApk.getInstance().requestInstall(this, !installRequested)) {
                ArCoreApk.InstallBehavior.INSTALL_REQUESTED -> {
                    installRequested = true
                    statusText.text = "Google Play Hizmetleri (AR) kurulumu istendi..."
                    return
                }
                ArCoreApk.InstallBehavior.INSTALLED -> Unit
            }

            val session = Session(this)
            val config = Config(session).apply {
                updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                focusMode = Config.FocusMode.AUTO
            }
            session.configure(config)

            arSession = session
            arSupported = true
            saveButton.isEnabled = true
            statusText.text = "AR oturumu hazır • Başlat'a bas"
        } catch (_: UnavailableUserDeclinedInstallationException) {
            statusText.text = "ARCore kurulumu reddedildi."
        } catch (_: UnavailableArcoreNotInstalledException) {
            statusText.text = "ARCore yüklü değil."
        } catch (_: UnavailableApkTooOldException) {
            statusText.text = "ARCore sürümü eski, güncelleyin."
        } catch (_: UnavailableSdkTooOldException) {
            statusText.text = "Android SDK sürümü ARCore için eski."
        } catch (_: UnavailableDeviceNotCompatibleException) {
            arSupported = false
            saveButton.isEnabled = false
            statusText.text = "Bu cihaz ARCore desteklemiyor."
        } catch (e: Exception) {
            statusText.text = "AR oturumu açılamadı: ${e.javaClass.simpleName}"
        }
    }

    private fun resumeArSession() {
        try {
            arSession?.resume()
        } catch (e: Exception) {
            isScanning = false
            startButton.text = "Başlat"
            statusText.text = "AR devam ettirilemedi: ${e.javaClass.simpleName}"
        }
    }

    private fun saveScanSnapshot(): File {
        val dir = File(getExternalFilesDir(null), "scans").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "scan_$stamp.txt")
        file.writeText(
            "timestamp_ns=$lastFrameTimestampNs\nar_supported=$arSupported\nscanning=$isScanning\n"
        )
        return file
    }
}
