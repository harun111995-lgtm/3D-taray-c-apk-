package com.tarayici

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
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
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.sqrt

class MainActivity : ComponentActivity() {

    private lateinit var statusText: TextView
    private lateinit var guideText: TextView
    private lateinit var startButton: Button
    private lateinit var saveButton: Button
    private lateinit var filesButton: Button
    private lateinit var glSurfaceView: GLSurfaceView

    private var arSession: Session? = null
    private var installRequested = false
    private var isScanning = false
    private var arSupported = false
    private var cameraTextureId: Int = -1
    private var displayRotation: Int = 0
    private var viewportWidth: Int = 0
    private var viewportHeight: Int = 0

    // Çoklu kare derinlik biriktirme (stabilizasyon)
    private val gridCols = 96
    private val gridRows = 96
    private val depthSum = FloatArray(gridCols * gridRows)
    private val depthCount = IntArray(gridCols * gridRows)
    @Volatile private var accumulatedFrames = 0

    // Hareket ve kapsama yönlendirmesi (4 bölge: sol, sağ, üst, alt)
    private var hasOriginPose = false
    private var originX = 0f
    private var originY = 0f
    private var originZ = 0f
    private var lastPoseX = 0f
    private var lastPoseY = 0f
    private var lastPoseZ = 0f
    private var coveredLeft = false
    private var coveredRight = false
    private var coveredUp = false
    private var coveredDown = false
    private var lastGuideUpdateMs = 0L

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
            setRenderer(CameraBackgroundRenderer())
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }

        val topPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#990D1114"))
            setPadding(32, 28, 32, 20)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }

        statusText = TextView(this).apply {
            text = "Kamera ve AR kontrol ediliyor..."
            setTextColor(Color.WHITE)
            textSize = 14f
        }

        guideText = TextView(this).apply {
            text = "Başlat'a basıp nesnenin etrafında yavaşça hareket edin"
            setTextColor(Color.parseColor("#7CE8D8"))
            textSize = 15f
            setPadding(0, 8, 0, 0)
        }

        topPanel.addView(statusText)
        topPanel.addView(guideText)

        val controlsBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(20, 18, 20, 26)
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
                marginEnd = 10
            }
            setOnClickListener { toggleScanning() }
        }

        saveButton = Button(this).apply {
            text = "Kaydet"
            isEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = 10
                marginEnd = 10
            }
            setOnClickListener { saveCurrentScan() }
        }

        filesButton = Button(this).apply {
            text = "Dosyalar"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = 10
            }
            setOnClickListener { showSavedFilesDialog() }
        }

        controlsBar.addView(startButton)
        controlsBar.addView(saveButton)
        controlsBar.addView(filesButton)

        root.addView(glSurfaceView)
        root.addView(topPanel)
        root.addView(controlsBar)
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topPanel.setPadding(32, systemBars.top + 22, 32, 18)
            controlsBar.setPadding(20, 18, 20, systemBars.bottom + 24)
            insets
        }

        if (hasCameraPermission()) {
            initArSessionIfPossible()
        } else {
            requestCameraPermission()
        }
    }

    private fun toggleScanning() {
        if (!hasCameraPermission()) {
            requestCameraPermission()
            return
        }
        if (arSession == null) {
            initArSessionIfPossible()
        }
        val session = arSession
        if (session == null) {
            Toast.makeText(this, "Bu cihazda ARCore oturumu açılamadı", Toast.LENGTH_SHORT).show()
            return
        }

        isScanning = !isScanning
        if (isScanning) {
            resetScanAccumulators()
            if (cameraTextureId > 0) {
                session.setCameraTextureName(cameraTextureId)
            }
            if (viewportWidth > 0 && viewportHeight > 0) {
                session.setDisplayGeometry(displayRotation, viewportWidth, viewportHeight)
            }
            resumeArSession()
            startButton.text = "Durdur"
            statusText.text = "Canlı tarama aktif • Stabilizasyon açık"
            guideText.text = "Sabit tutarak başlayın, ardından sola doğru yavaşça ilerleyin"
        } else {
            session.pause()
            startButton.text = "Başlat"
            statusText.text = "Duraklatıldı • Biriken kare: $accumulatedFrames"
            guideText.text = "Kaydet'e basarak yumuşatılmış OBJ + STL oluşturabilirsiniz"
        }
    }

    private fun resetScanAccumulators() {
        depthSum.fill(0f)
        depthCount.fill(0)
        accumulatedFrames = 0
        hasOriginPose = false
        coveredLeft = false
        coveredRight = false
        coveredUp = false
        coveredDown = false
    }

    private fun saveCurrentScan() {
        saveButton.isEnabled = false
        statusText.text = "Yumuşatılmış OBJ ve STL oluşturuluyor..."

        val hasAccumulated = accumulatedFrames > 0
        if (hasAccumulated) {
            val sumCopy = depthSum.copyOf()
            val countCopy = depthCount.copyOf()
            Thread {
                val exported = exportMeshFromAccumulated(sumCopy, countCopy)
                runOnUiThread {
                    saveButton.isEnabled = true
                    if (exported != null) {
                        statusText.text = "Kaydedildi: ${exported.first.name}"
                        guideText.text = "Dosyalar bölümünden 3D önizlemeyi açabilirsiniz"
                        Toast.makeText(
                            this@MainActivity,
                            "OBJ + STL hazır (${accumulatedFrames} kare)",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }.start()
        } else {
            captureScreenBitmap { bitmap ->
                Thread {
                    val exported = exportMeshFromBitmap(bitmap)
                    bitmap?.recycle()
                    runOnUiThread {
                        saveButton.isEnabled = true
                        if (exported != null) {
                            statusText.text = "Kaydedildi (kabartma): ${exported.first.name}"
                            guideText.text = "Dosyalar bölümünden 3D önizlemeyi açabilirsiniz"
                            Toast.makeText(
                                this@MainActivity,
                                "OBJ + STL hazır: ${exported.first.name}",
                                Toast.LENGTH_LONG
                            ).show()
                        } else {
                            statusText.text = "Görüntü alınamadı, önce Başlat'a basın"
                        }
                    }
                }.start()
            }
        }
    }

    private fun getScansDir(): File = File(getExternalFilesDir(null), "scans").apply { mkdirs() }

    private fun showSavedFilesDialog() {
        val dir = getScansDir()
        val files = dir.listFiles { f ->
            f.isFile && (f.name.endsWith(".obj", true) || f.name.endsWith(".stl", true))
        }?.sortedByDescending { it.lastModified() } ?: emptyList()

        if (files.isEmpty()) {
            Toast.makeText(this, "Henüz kayıtlı OBJ/STL dosyası yok", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = files.map { f ->
            val kb = (f.length() / 1024L).coerceAtLeast(1L)
            "${f.name}  (${kb} KB)"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Kayıtlı 3D Dosyalar (${files.size})")
            .setItems(labels) { _, which ->
                val selected = files[which]
                showFileActionsDialog(selected)
            }
            .setNegativeButton("Kapat", null)
            .show()
    }

    private fun showFileActionsDialog(file: File) {
        val options = arrayOf("Uygulama İçinde 3D Aç", "Paylaş / Dışa Aktar", "Dosyayı Sil")
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openInApp3DViewer(file)
                    1 -> shareFile(file)
                    2 -> {
                        if (file.delete()) {
                            Toast.makeText(this, "Silindi: ${file.name}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            .setNegativeButton("İptal", null)
            .show()
    }

    private fun openInApp3DViewer(file: File) {
        val vertices = try {
            if (file.name.endsWith(".obj", true)) {
                parseObjTriangles(file)
            } else {
                parseAsciiStlTriangles(file)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Dosya okunamadı: ${e.message}", Toast.LENGTH_SHORT).show()
            return
        }

        if (vertices.isEmpty()) {
            Toast.makeText(this, "Modelde geçerli 3D geometri bulunamadı", Toast.LENGTH_SHORT).show()
            return
        }

        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0C1116"))
        }

        val viewer = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.55f).toInt()
            )
            val renderer = ModelPreviewRenderer(vertices)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY

            var prevX = 0f
            var prevY = 0f
            setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.x - prevX
                        val dy = event.y - prevY
                        renderer.rotY += dx * 0.45f
                        renderer.rotX += dy * 0.45f
                    }
                }
                prevX = event.x
                prevY = event.y
                true
            }
        }

        val hint = TextView(this).apply {
            text = "Döndürmek için sürükleyin • ${vertices.size / 9} üçgen"
            setTextColor(Color.parseColor("#AEECE2"))
            textSize = 13f
            setPadding(24, 16, 24, 16)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            )
        }

        container.addView(viewer)
        container.addView(hint)

        val dialog = AlertDialog.Builder(this)
            .setTitle(file.name)
            .setView(container)
            .setPositiveButton("Kapat", null)
            .setNeutralButton("Paylaş") { _, _ -> shareFile(file) }
            .create()

        dialog.setOnDismissListener { viewer.onPause() }
        dialog.show()
    }

    private fun shareFile(file: File) {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_SUBJECT, file.name)
                putExtra(Intent.EXTRA_TEXT, "3D Tarayıcı çıktısı: ${file.name}\nKonum:${file.absolutePath}")
            }
            startActivity(Intent.createChooser(intent, "3D Dosyayı Paylaş"))
        } catch (_: Exception) {
            Toast.makeText(this, "Dosya konumu: ${file.absolutePath}", Toast.LENGTH_LONG).show()
        }
    }

    private fun parseObjTriangles(file: File): FloatArray {
        val verts = ArrayList<FloatArray>()
        val tris = ArrayList<Float>()
        file.forEachLine { line ->
            val t = line.trim()
            if (t.startsWith("v ")) {
                val p = t.split(Regex("\\s+"))
                if (p.size >= 4) {
                    verts.add(floatArrayOf(p[1].toFloat(), p[2].toFloat(), p[3].toFloat()))
                }
            } else if (t.startsWith("f ")) {
                val p = t.split(Regex("\\s+"))
                if (p.size >= 4) {
                    val i1 = p[1].substringBefore("/").toInt() - 1
                    val i2 = p[2].substringBefore("/").toInt() - 1
                    val i3 = p[3].substringBefore("/").toInt() - 1
                    if (i1 in verts.indices && i2 in verts.indices && i3 in verts.indices) {
                        for (i in listOf(i1, i2, i3)) {
                            tris.add(verts[i][0]); tris.add(verts[i][1]); tris.add(verts[i][2])
                        }
                    }
                }
            }
        }
        return normalizeCenterScale(tris.toFloatArray())
    }

    private fun parseAsciiStlTriangles(file: File): FloatArray {
        val tris = ArrayList<Float>()
        file.forEachLine { line ->
            val t = line.trim()
            if (t.startsWith("vertex ")) {
                val p = t.split(Regex("\\s+"))
                if (p.size >= 4) {
                    tris.add(p[1].toFloat())
                    tris.add(p[2].toFloat())
                    tris.add(p[3].toFloat())
                }
            }
        }
        return normalizeCenterScale(tris.toFloatArray())
    }

    private fun normalizeCenterScale(data: FloatArray): FloatArray {
        if (data.isEmpty()) return data
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        var i = 0
        while (i + 2 < data.size) {
            val x = data[i]; val y = data[i + 1]; val z = data[i + 2]
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
            i += 3
        }
        val cx = (minX + maxX) * 0.5f
        val cy = (minY + maxY) * 0.5f
        val cz = (minZ + maxZ) * 0.5f
        val span = maxOf(maxX - minX, maxY - minY, maxZ - minZ).coerceAtLeast(1e-4f)
        val scale = 1.6f / span
        val out = FloatArray(data.size)
        i = 0
        while (i + 2 < data.size) {
            out[i] = (data[i] - cx) * scale
            out[i + 1] = (data[i + 1] - cy) * scale
            out[i + 2] = (data[i + 2] - cz) * scale
            i += 3
        }
        return out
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
                ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
                    installRequested = true
                    statusText.text = "Google Play Hizmetleri (AR) kurulumu istendi..."
                    return
                }
                ArCoreApk.InstallStatus.INSTALLED -> Unit
            }

            val session = Session(this)
            val config = Config(session).apply {
                updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                focusMode = Config.FocusMode.AUTO
                if (session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
                    depthMode = Config.DepthMode.AUTOMATIC
                }
            }
            session.configure(config)
            if (cameraTextureId > 0) {
                session.setCameraTextureName(cameraTextureId)
            }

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

    private fun captureScreenBitmap(onDone: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            onDone(null)
            return
        }
        val width = glSurfaceView.width
        val height = glSurfaceView.height
        if (width <= 0 || height <= 0) {
            onDone(null)
            return
        }

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val thread = HandlerThread("PixelCopyThread").apply { start() }
        val handler = Handler(thread.looper)

        PixelCopy.request(glSurfaceView, bitmap, { result ->
            thread.quitSafely()
            if (result != PixelCopy.SUCCESS) {
                bitmap.recycle()
                runOnUiThread { onDone(null) }
                return@request
            }
            runOnUiThread { onDone(bitmap) }
        }, handler)
    }

    private fun smoothHeightMap(heightMap: FloatArray, cols: Int, rows: Int, passes: Int = 2): FloatArray {
        var current = heightMap.copyOf()
        val next = FloatArray(current.size)
        repeat(passes) {
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    var sum = 0f
                    var wSum = 0f
                    for (dr in -1..1) {
                        val nr = r + dr
                        if (nr !in 0 until rows) continue
                        for (dc in -1..1) {
                            val nc = c + dc
                            if (nc !in 0 until cols) continue
                            val w = if (dr
