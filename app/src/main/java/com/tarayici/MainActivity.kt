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
    private var depthModeActive = false
    private var cameraTextureId: Int = -1
    private var displayRotation: Int = 0
    private var viewportWidth: Int = 0
    private var viewportHeight: Int = 0

    // Xiaomi 17T (ARCore Depth / yazılım derinliği) için 128x128 ızgara
    private val gridCols = 128
    private val gridRows = 128
    private val depthSum = FloatArray(gridCols * gridRows)
    private val depthCount = IntArray(gridCols * gridRows)
    @Volatile private var accumulatedFrames = 0

    // Hareket ve kapsama yönlendirmesi (sol, sağ, üst, alt)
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
            setBackgroundColor(Color.parseColor("#AA0D1114"))
            setPadding(32, 28, 32, 20)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }

        statusText = TextView(this).apply {
            text = "Xiaomi 17T • Kamera ve AR kontrol ediliyor..."
            setTextColor(Color.WHITE)
            textSize = 14f
        }

        guideText = TextView(this).apply {
            text = "Başlat'a basıp nesneyi 30-70 cm mesafeden yavaşça tara"
            setTextColor(Color.parseColor("#4CE0D2"))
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
            statusText.text = if (depthModeActive) {
                "Xiaomi 17T • AR Depth aktif"
            } else {
                "Xiaomi 17T • Kabartma/Fallback aktif"
            }
            guideText.text = "Dokulu zeminde nesneye 30-70 cm yaklaşıp sola ilerleyin"
        } else {
            session.pause()
            startButton.text = "Başlat"
            statusText.text = "Duraklatıldı • Biriken kare: $accumulatedFrames"
            guideText.text = "Kaydet'e basarak temizlenmiş OBJ + STL üretin"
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
        statusText.text = "Sarkıt/dikit filtreli OBJ ve STL oluşturuluyor..."

        val framesSnapshot = accumulatedFrames
        if (framesSnapshot > 0) {
            val sumCopy = depthSum.copyOf()
            val countCopy = depthCount.copyOf()
            Thread {
                val exported = exportMeshFromAccumulated(sumCopy, countCopy)
                runOnUiThread {
                    saveButton.isEnabled = true
                    if (exported != null) {
                        val (objFile, stlFile) = exported
                        statusText.text = "Kaydedildi: ${objFile.name}"
                        guideText.text = "Dosyalar → 3D Aç ile gölgeli önizleyebilirsiniz"
                        Toast.makeText(
                            this@MainActivity,
                            "OBJ + STL hazır ($framesSnapshot kare): ${stlFile.name}",
                            Toast.LENGTH_LONG
                        ).show()
                    } else {
                        statusText.text = "Yeterli tutarlı derinlik karesi oluşmadı (daha fazla kare toplayın)"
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
                            val (objFile, _) = exported
                            statusText.text = "Kaydedildi (kabartma): ${objFile.name}"
                            guideText.text = "Dosyalar → 3D Aç ile gölgeli önizleyebilirsiniz"
                            Toast.makeText(
                                this@MainActivity,
                                "OBJ + STL hazır: ${objFile.name}",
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
            .setItems(labels) { _, which -> showFileActionsDialog(files[which]) }
            .setNegativeButton("Kapat", null)
            .show()
    }

    private fun showFileActionsDialog(file: File) {
        val options = arrayOf("Uygulama İçinde Gölgeli 3D Aç", "Paylaş / Dışa Aktar", "Dosyayı Sil")
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> openInApp3DViewer(file)
                    1 -> shareFile(file)
                    2 -> if (file.delete()) {
                        Toast.makeText(this, "Silindi: ${file.name}", Toast.LENGTH_SHORT).show()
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

        val renderer = ModelPreviewRenderer(vertices)
        val viewer = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.heightPixels * 0.58f).toInt()
            )
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY

            var prevX = 0f
            var prevY = 0f
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_MOVE) {
                    renderer.rotY += (event.x - prevX) * 0.5f
                    renderer.rotX += (event.y - prevY) * 0.5f
                }
                prevX = event.x
                prevY = event.y
                true
            }
        }

        val hint = TextView(this).apply {
            text = "Gölgeli 3D • Sürükleyerek döndürün • ${vertices.size / 9} üçgen"
            setTextColor(Color.parseColor("#4CE0D2"))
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
                putExtra(Intent.EXTRA_TEXT, "3D Tarayıcı çıktısı: ${file.name}\nKonum: ${file.absolutePath}")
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
        val scale = 1.7f / span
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
                    depthModeActive = true
                } else {
                    depthModeActive = false
                }
            }
            session.configure(config)
            if (cameraTextureId > 0) {
                session.setCameraTextureName(cameraTextureId)
            }

            arSession = session
            arSupported = true
            saveButton.isEnabled = true
            statusText.text = if (depthModeActive) {
                "Xiaomi 17T • AR Depth hazır"
            } else {
                "Xiaomi 17T • Kabartma mod hazır"
            }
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
                            val w = if (dr == 0 && dc == 0) 4f else if (dr == 0 || dc == 0) 2f else 1f
                            sum += current[nr * cols + nc] * w
                            wSum += w
                        }
                    }
                    next[r * cols + c] = sum / wSum
                }
            }
            current = next.copyOf()
        }
        return current
    }

    private fun median3x3(src: FloatArray, cols: Int, rows: Int): FloatArray {
        val out = FloatArray(src.size)
        val win = FloatArray(9)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                var n = 0
                for (dr in -1..1) {
                    val nr = r + dr
                    if (nr !in 0 until rows) continue
                    for (dc in -1..1) {
                        val nc = c + dc
                        if (nc !in 0 until cols) continue
                        win[n++] = src[nr * cols + nc]
                    }
                }
                win.sort(0, n)
                out[r * cols + c] = win[n / 2]
            }
        }
        return out
    }

    private fun exportMeshFromAccumulated(sum: FloatArray, count: IntArray): Pair<File, File>? {
        val minSamples = 3
        val avgMap = FloatArray(gridCols * gridRows) { Float.NaN }
        val validSamples = ArrayList<Float>(count.size / 4)

        for (i in sum.indices) {
            if (count[i] >= minSamples) {
                val v = sum[i] / count[i]
                avgMap[i] = v
                validSamples.add(v)
            }
        }
        if (validSamples.size < 64) return null

        validSamples.sort()
        val floorZ = validSamples[validSamples.size / 2]

        val rowFloor = FloatArray(gridRows) { floorZ }
        val rowBuf = ArrayList<Float>(gridCols)
        for (r in 0 until gridRows) {
            rowBuf.clear()
            val base = r * gridCols
            for (c in 0 until gridCols) {
                val v = avgMap[base + c]
                if (!v.isNaN() && abs(v - floorZ) < 0.35f) {
                    rowBuf.add(v)
                }
            }
            if (rowBuf.size >= 8) {
                rowBuf.sort()
                rowFloor[r] = rowBuf[rowBuf.size / 2]
            }
        }

        val relief = FloatArray(gridCols * gridRows)
        for (r in 0 until gridRows) {
            val base = r * gridCols
            val refZ = rowFloor[r]
            for (c in 0 until gridCols) {
                val v = avgMap[base + c]
                if (v.isNaN()) {
                    relief[base + c] = 0f
                } else {
                    val delta = (refZ - v).coerceIn(-0.10f, 0.14f)
                    relief[base + c] = if (abs(delta) < 0.008f) 0f else delta
                }
            }
        }

        val medianFiltered = median3x3(relief, gridCols, gridRows)
        val smoothed = smoothHeightMap(medianFiltered, gridCols, gridRows, passes = 2)
        return writeObjAndStl(smoothed)
    }

    private fun exportMeshFromBitmap(bitmap: Bitmap?): Pair<File, File>? {
        if (bitmap == null) return null
        val bw = bitmap.width
        val bh = bitmap.height
        val rawHeights = FloatArray(gridCols * gridRows)
        val lumaList = ArrayList<Float>(gridCols * gridRows)
        for (r in 0 until gridRows) {
            val sy = ((r.toFloat() / (gridRows - 1)) * (bh - 1)).toInt()
            for (c in 0 until gridCols) {
                val sx = ((c.toFloat() / (gridCols - 1)) * (bw - 1)).toInt()
                val px = bitmap.getPixel(sx, sy)
                val luma = (0.299f * Color.red(px) + 0.587f * Color.green(px) + 0.114f * Color.blue(px)) / 255f
                rawHeights[r * gridCols + c] = luma
                lumaList.add(luma)
            }
        }
        lumaList.sort()
        val medianLuma = lumaList[lumaList.size / 2]
        for (i in rawHeights.indices) {
            rawHeights[i] = ((rawHeights[i] - medianLuma) * 0.25f).coerceIn(-0.08f, 0.12f)
        }
        val medianFiltered = median3x3(rawHeights, gridCols, gridRows)
        val smoothed = smoothHeightMap(medianFiltered, gridCols, gridRows, passes = 2)
        return writeObjAndStl(smoothed)
    }

    private fun writeObjAndStl(heights: FloatArray): Pair<File, File> {
        val outDir = getScansDir()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val objFile = File(outDir, "scan_$stamp.obj")
        val stlFile = File(outDir, "scan_$stamp.stl")

        val objBuilder = StringBuilder("# 3D Tarayici Xiaomi 17T Filtered OBJ\n")
        val stlBuilder = StringBuilder("solid scan\n")

        val verts = Array(gridRows * gridCols) { FloatArray(3) }
        for (r in 0 until gridRows) {
            for (c in 0 until gridCols) {
                val idx = r * gridCols + c
                val x = (c - gridCols / 2f) * 0.012f
                val y = (gridRows / 2f - r) * 0.012f
                val z = heights[idx]
                verts[idx][0] = x
                verts[idx][1] = y
                verts[idx][2] = z
                objBuilder.append("v $x $y $z\n")
            }
        }

        fun vIdx(r: Int, c: Int) = r * gridCols + c + 1

        for (r in 0 until gridRows - 1) {
            for (c in 0 until gridCols - 1) {
                val i1 = vIdx(r, c)
                val i2 = vIdx(r, c + 1)
                val i3 = vIdx(r + 1, c + 1)
                val i4 = vIdx(r + 1, c)
                objBuilder.append("f $i1 $i2 $i3\nf $i1 $i3 $i4\n")

                val p1 = verts[r * gridCols + c]
                val p2 = verts[r * gridCols + (c + 1)]
                val p3 = verts[(r + 1) * gridCols + (c + 1)]
                val p4 = verts[(r + 1) * gridCols + c]
                appendStlTriangle(stlBuilder, p1, p2, p3)
                appendStlTriangle(stlBuilder, p1, p3, p4)
            }
        }

        stlBuilder.append("endsolid scan\n")
        objFile.writeText(objBuilder.toString())
        stlFile.writeText(stlBuilder.toString())
        return objFile to stlFile
    }

    private fun appendStlTriangle(sb: StringBuilder, a: FloatArray, b: FloatArray, c: FloatArray) {
        val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
        val vx = c[0] - a[0]; val vy = c[1] - a[1]; val vz = c[2] - a[2]
        var nx = uy * vz - uz * vy
        var ny = uz * vx - ux * vz
        var nz = ux * vy - uy * vx
        val len = sqrt((nx * nx + ny * ny + nz * nz).toDouble()).toFloat().coerceAtLeast(1e-6f)
        nx /= len; ny /= len; nz /= len
        sb.append("  facet normal $nx $ny $nz\n    outer loop\n")
        sb.append("      vertex ${a[0]} ${a[1]} ${a[2]}\n")
        sb.append("      vertex ${b[0]} ${b[1]} ${b[2]}\n")
        sb.append("      vertex ${c[0]} ${c[1]} ${c[2]}\n")
        sb.append("    endloop\n  endfacet\n")
    }

    private fun updateScanGuidance(poseX: Float, poseY: Float, poseZ: Float, trackingOk: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastGuideUpdateMs < 350L) return
        lastGuideUpdateMs = now

        if (!trackingOk) {
            runOnUiThread {
                guideText.text = "Yüzey takibi zayıf • Zemine desen/ışık ekleyin ve yavaşlayın"
            }
            return
        }

        if (!hasOriginPose) {
            originX = poseX; originY = poseY; originZ = poseZ
            lastPoseX = poseX; lastPoseY = poseY; lastPoseZ = poseZ
            hasOriginPose = true
            return
        }

        val stepDist = sqrt(
            (poseX - lastPoseX) * (poseX - lastPoseX) +
                (poseY - lastPoseY) * (poseY - lastPoseY) +
                (poseZ - lastPoseZ) * (poseZ - lastPoseZ)
        )
        lastPoseX = poseX; lastPoseY = poseY; lastPoseZ = poseZ

        val dx = poseX - originX
        val dy = poseY - originY
        if (dx < -0.14f) coveredLeft = true
        if (dx > 0.14f) coveredRight = true
        if (dy > 0.10f) coveredUp = true
        if (dy < -0.10f) coveredDown = true

        val doneCount = listOf(coveredLeft, coveredRight, coveredUp, coveredDown).count { it }
        val message = when {
            stepDist > 0.12f -> "Çok hızlı hareket ediyorsun, biraz yavaşla"
            !coveredLeft -> "Sol tarafa doğru biraz ilerle ($doneCount/4 açı)"
            !coveredRight -> "Şimdi sağ tarafa geç, bu kısmı henüz çekmedin ($doneCount/4 açı)"
            !coveredUp -> "Biraz yukarı çıkıp üst açıyı tara ($doneCount/4 açı)"
            !coveredDown -> "Biraz aşağı inip alt kısmı tamamla ($doneCount/4 açı)"
            else -> "4 açı tamamlandı • Kaydet'e basabilirsiniz ($accumulatedFrames kare)"
        }

        runOnUiThread {
            statusText.text = "Canlı tarama • Toplanan kare: $accumulatedFrames"
            guideText.text = message
        }
    }

    private inner class CameraBackgroundRenderer : GLSurfaceView.Renderer {
        private var programId = 0
        private var posHandle = 0
        private var texHandle = 0
        private var samplerHandle = 0

        private val quadCoords = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        private val quadTexCoords = floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)

        private val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(quadCoords.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(quadCoords); position(0)
            }
        private val texCoordBuffer: FloatBuffer = ByteBuffer.allocateDirect(quadTexCoords.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(quadTexCoords); position(0)
            }

        private val vertexShader = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = aTexCoord;
            }
        """.trimIndent()

        private val fragmentShader = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES sTexture;
            void main() {
                gl_FragColor = texture2D(sTexture, vTexCoord);
            }
        """.trimIndent()

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            val textures = IntArray(1)
            GLES20.glGenTextures(1, textures, 0)
            cameraTextureId = textures[0]

            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)

            programId = createProgram(vertexShader, fragmentShader)
            posHandle = GLES20.glGetAttribLocation(programId, "aPosition")
            texHandle = GLES20.glGetAttribLocation(programId, "aTexCoord")
            samplerHandle = GLES20.glGetUniformLocation(programId, "sTexture")

            arSession?.setCameraTextureName(cameraTextureId)
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            viewportWidth = width
            viewportHeight = height
            @Suppress("DEPRECATION")
            displayRotation = windowManager.defaultDisplay?.rotation ?: 0
            GLES20.glViewport(0, 0, width, height)
            arSession?.setDisplayGeometry(displayRotation, width, height)
        }

        override fun onDrawFrame(gl: GL10?) {
            GLES20.glClearColor(0.06f, 0.08f, 0.10f, 1.0f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)

            val session = arSession ?: return
            if (!isScanning) return

            try {
                val frame = session.update()
                val cam = frame.camera
                val pose = cam.pose
                updateScanGuidance(pose.tx(), pose.ty(), pose.tz(), cam.trackingState == TrackingState.TRACKING)

                val depthImage = try {
                    frame.acquireRawDepthImage16Bits()
                } catch (_: Exception) {
                    try {
                        frame.acquireDepthImage16Bits()
                    } catch (_: Exception) {
                        null
                    }
                }

                if (depthImage != null) {
                    val plane = depthImage.planes[0]
                    val shortBuf = plane.buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
                    val dw = depthImage.width
                    val dh = depthImage.height
                    val arr = ShortArray(shortBuf.remaining())
                    shortBuf.get(arr)
                    depthImage.close()

                    for (r in 0 until gridRows) {
                        val sy = ((r.toFloat() / (gridRows - 1)) * (dh - 1)).toInt()
                        for (c in 0 until gridCols) {
                            val sx = ((c.toFloat() / (gridCols - 1)) * (dw - 1)).toInt()
                            val rawMm = arr[sy * dw + sx].toInt() and 0xFFFF
                            if (rawMm in 250..2500) {
                                val idx = r * gridCols + c
                                depthSum[idx] += rawMm / 1000f
                                depthCount[idx]++
                            }
                        }
                    }
                    accumulatedFrames++
                }
            } catch (_: Exception) {
                return
            }

            GLES20.glUseProgram(programId)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
            GLES20.glUniform1i(samplerHandle, 0)

            GLES20.glEnableVertexAttribArray(posHandle)
            GLES20.glVertexAttribPointer(posHandle, 2, GLES20.GL_FLOAT, false, 0, vertexBuffer)

            GLES20.glEnableVertexAttribArray(texHandle)
            GLES20.glVertexAttribPointer(texHandle, 2, GLES20.GL_FLOAT, false, 0, texCoordBuffer)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

            GLES20.glDisableVertexAttribArray(posHandle)
            GLES20.glDisableVertexAttribArray(texHandle)
        }
    }

    private inner class ModelPreviewRenderer(triangles: FloatArray) : GLSurfaceView.Renderer {
        @Volatile var rotX = 28f
        @Volatile var rotY = 30f

        private val vertexCount = triangles.size / 3
        private val shadedData = buildShadedVertexData(triangles)
        private val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(shadedData.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(shadedData); position(0)
            }

        private val mvpMatrix = FloatArray(16)
        private val projMatrix = FloatArray(16)
        private val viewMatrix = FloatArray(16)
        private val modelMatrix = FloatArray(16)
        private val tempMatrix = FloatArray(16)

        private var programId = 0
        private var posHandle = 0
        private var normalHandle = 0
        private var mvpHandle = 0
        private var lightDirHandle = 0
        private var colorHandle = 0

        private val vs = """
            uniform mat4 uMVPMatrix;
            attribute vec4 aPosition;
            attribute vec3 aNormal;
            varying vec3 vNormal;
            void main() {
                gl_Position = uMVPMatrix * aPosition;
                vNormal = aNormal;
            }
        """.trimIndent()

        private val fs = """
            precision mediump float;
            varying vec3 vNormal;
            uniform vec3 uLightDir;
            uniform vec4 uColor;
            void main() {
                vec3 n = normalize(vNormal);
                float diff = max(dot(n, normalize(uLightDir)), 0.0);
                float backDiff = max(dot(-n, normalize(uLightDir)), 0.0) * 0.25;
                float lighting = 0.24 + diff * 0.72 + backDiff;
                gl_FragColor = vec4(uColor.rgb * lighting, uColor.a);
            }
        """.trimIndent()

        private fun buildShadedVertexData(tris: FloatArray): FloatArray {
            val out = FloatArray(tris.size * 2)
            var i = 0
            var o = 0
            while (i + 8 < tris.size) {
                val ax = tris[i]; val ay = tris[i + 1]; val az = tris[i + 2]
                val bx = tris[i + 3]; val by = tris[i + 4]; val bz = tris[i + 5]
                val cx = tris[i + 6]; val cy = tris[i + 7]; val cz = tris[i + 8]

                val ux = bx - ax; val uy = by - ay; val uz = bz - az
                val vx = cx - ax; val vy = cy - ay; val vz = cz - az
                var nx = uy * vz - uz * vy
                var ny = uz * vx - ux * vz
                var nz = ux * vy - uy * vx
                val len = sqrt((nx * nx + ny * ny + nz * nz).toDouble()).toFloat().coerceAtLeast(1e-6f)
                nx /= len; ny /= len; nz /= len

                val pts = floatArrayOf(ax, ay, az, bx, by, bz, cx, cy, cz)
                for (p in 0 until 3) {
                    out[o++] = pts[p * 3]; out[o++] = pts[p * 3 + 1]; out[o++] = pts[p * 3 + 2]
                    out[o++] = nx; out[o++] = ny; out[o++] = nz
                }
                i += 9
            }
            return out
        }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            GLES20.glClearColor(0.05f, 0.08f, 0.11f, 1.0f)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            programId = createProgram(vs, fs)
            posHandle = GLES20.glGetAttribLocation(programId, "aPosition")
            normalHandle = GLES20.glGetAttribLocation(programId, "aNormal")
            mvpHandle = GLES20.glGetUniformLocation(programId, "uMVPMatrix")
            lightDirHandle = GLES20.glGetUniformLocation(programId, "uLightDir")
            colorHandle = GLES20.glGetUniformLocation(programId, "uColor")
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES20.glViewport(0, 0, width, height)
            val ratio = width.toFloat() / height.coerceAtLeast(1).toFloat()
            Matrix.frustumM(projMatrix, 0, -ratio, ratio, -1f, 1f, 1f, 10f)
        }

        override fun onDrawFrame(gl: GL10?) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            Matrix.setLookAtM(viewMatrix, 0, 0f, 0f, 3.1f, 0f, 0f, 0f, 0f, 1f, 0f)
            Matrix.setIdentityM(modelMatrix, 0)
            Matrix.rotateM(modelMatrix, 0, rotX, 1f, 0f, 0f)
            Matrix.rotateM(modelMatrix, 0, rotY, 0f, 1f, 0f)
            Matrix.multiplyMM(tempMatrix, 0, viewMatrix, 0, modelMatrix, 0)
            Matrix.multiplyMM(mvpMatrix, 0, projMatrix, 0, tempMatrix, 0)

            GLES20.glUseProgram(programId)
            GLES20.glUniformMatrix4fv(mvpHandle, 1, false, mvpMatrix, 0)
            GLES20.glUniform3f(lightDirHandle, 0.55f, 0.72f, 0.65f)
            GLES20.glUniform4f(colorHandle, 0.22f, 0.84f, 0.78f, 1.0f)

            val stride = 6 * 4
            vertexBuffer.position(0)
            GLES20.glEnableVertexAttribArray(posHandle)
            GLES20.glVertexAttribPointer(posHandle, 3, GLES20.GL_FLOAT, false, stride, vertexBuffer)

            vertexBuffer.position(3)
            GLES20.glEnableVertexAttribArray(normalHandle)
            GLES20.glVertexAttribPointer(normalHandle, 3, GLES20.GL_FLOAT, false, stride, vertexBuffer)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertexCount)

            GLES20.glDisableVertexAttribArray(posHandle)
            GLES20.glDisableVertexAttribArray(normalHandle)
        }
    }

    private fun createProgram(vsSource: String, fsSource: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vsSource)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fsSource)
        return GLES20.glCreateProgram().also { prog ->
            GLES20.glAttachShader(prog, vs)
            GLES20.glAttachShader(prog, fs)
            GLES20.glLinkProgram(prog)
        }
    }

    private fun compileShader(type: Int, source: String): Int {
        return GLES20.glCreateShader(type).also { shader ->
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
        }
    }
}
