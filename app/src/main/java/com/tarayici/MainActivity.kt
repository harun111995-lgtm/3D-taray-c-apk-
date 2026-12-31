package com.tarayici

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Gravity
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
import kotlin.math.sqrt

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
    private var cameraTextureId: Int = -1
    private var displayRotation: Int = 0
    private var viewportWidth: Int = 0
    private var viewportHeight: Int = 0

    // Son yakalanan ARCore derinlik karesi
    @Volatile private var lastDepthData: ShortArray? = null
    @Volatile private var lastDepthWidth: Int = 0
    @Volatile private var lastDepthHeight: Int = 0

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

        statusText = TextView(this).apply {
            text = "Kamera ve AR kontrol ediliyor..."
            setTextColor(Color.WHITE)
            textSize = 15f
            setBackgroundColor(Color.parseColor("#880D1114"))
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
                val session = arSession
                if (session == null) {
                    Toast.makeText(
                        this@MainActivity,
                        "Bu cihazda ARCore oturumu açılamadı",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }

                isScanning = !isScanning
                if (isScanning) {
                    if (cameraTextureId > 0) {
                        session.setCameraTextureName(cameraTextureId)
                    }
                    if (viewportWidth > 0 && viewportHeight > 0) {
                        session.setDisplayGeometry(displayRotation, viewportWidth, viewportHeight)
                    }
                    resumeArSession()
                    startButton.text = "Durdur"
                    statusText.text = "Canlı kamera / AR aktif"
                } else {
                    session.pause()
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
                saveButton.isEnabled = false
                statusText.text = "OBJ ve STL oluşturuluyor..."

                val depthCopy = lastDepthData?.copyOf()
                val dw = lastDepthWidth
                val dh = lastDepthHeight

                if (depthCopy != null && dw > 0 && dh > 0) {
                    Thread {
                        val exported = exportMeshFiles(depthCopy, dw, dh, null)
                        runOnUiThread {
                            saveButton.isEnabled = true
                            if (exported != null) {
                                statusText.text = "Kaydedildi: ${exported.first.name} / ${exported.second.name}"
                                Toast.makeText(
                                    this@MainActivity,
                                    "OBJ + STL hazır: ${exported.first.name}",
                                    Toast.LENGTH_LONG
                                ).show()
                            } else {
                                statusText.text = "Kayıt oluşturulamadı"
                            }
                        }
                    }.start()
                } else {
                    captureScreenBitmap { bitmap ->
                        Thread {
                            val exported = exportMeshFiles(null, 0, 0, bitmap)
                            bitmap?.recycle()
                            runOnUiThread {
                                saveButton.isEnabled = true
                                if (exported != null) {
                                    statusText.text = "Kaydedildi: ${exported.first.name} / ${exported.second.name}"
                                    Toast.makeText(
                                        this@MainActivity,
                                        "OBJ + STL hazır (kabartma): ${exported.first.name}",
                                        Toast.LENGTH_LONG
                                    ).show()
                                } else {
                                    statusText.text = "Kayıt için görüntü alınamadı"
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Önce Başlat ile kamerayı açın",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }.start()
                    }
                }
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

    private fun exportMeshFiles(
        depthShortBuffer: ShortArray?,
        width: Int,
        height: Int,
        fallbackBitmap: Bitmap?
    ): Pair<File, File>? {
        val outDir = File(getExternalFilesDir(null), "scans").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val objFile = File(outDir, "scan_$stamp.obj")
        val stlFile = File(outDir, "scan_$stamp.stl")

        val cols = 64
        val rows = 64
        val vertices = Array(rows) { FloatArray(cols * 3) }

        if (depthShortBuffer != null && width > 0 && height > 0) {
            for (r in 0 until rows) {
                val sy = ((r.toFloat() / (rows - 1)) * (height - 1)).toInt()
                for (c in 0 until cols) {
                    val sx = ((c.toFloat() / (cols - 1)) * (width - 1)).toInt()
                    val rawMm = depthShortBuffer[sy * width + sx].toInt() and 0xFFFF
                    val zMeters = if (rawMm in 100..5000) rawMm / 1000f else 1.5f
                    val x = (c - cols / 2f) * 0.02f
                    val y = (rows / 2f - r) * 0.02f
                    val idx = c * 3
                    vertices[r][idx] = x
                    vertices[r][idx + 1] = y
                    vertices[r][idx + 2] = -zMeters
                }
            }
        } else if (fallbackBitmap != null) {
            val bw = fallbackBitmap.width
            val bh = fallbackBitmap.height
            for (r in 0 until rows) {
                val sy = ((r.toFloat() / (rows - 1)) * (bh - 1)).toInt()
                for (c in 0 until cols) {
                    val sx = ((c.toFloat() / (cols - 1)) * (bw - 1)).toInt()
                    val px = fallbackBitmap.getPixel(sx, sy)
                    val luma = (0.299f * Color.red(px) +
                        0.587f * Color.green(px) +
                        0.114f * Color.blue(px)) / 255f
                    val x = (c - cols / 2f) * 0.02f
                    val y = (rows / 2f - r) * 0.02f
                    val z = luma * 0.15f
                    val idx = c * 3
                    vertices[r][idx] = x
                    vertices[r][idx + 1] = y
                    vertices[r][idx + 2] = z
                }
            }
        } else {
            return null
        }

        val objBuilder = StringBuilder("# 3D Tarayici OBJ\n")
        val stlBuilder = StringBuilder("solid scan\n")

        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val idx = c * 3
                objBuilder.append("v ${vertices[r][idx]} ${vertices[r][idx + 1]} ${vertices[r][idx + 2]}\n")
            }
        }

        fun vIdx(r: Int, c: Int) = r * cols + c + 1

        for (r in 0 until rows - 1) {
            for (c in 0 until cols - 1) {
                val i1 = vIdx(r, c)
                val i2 = vIdx(r, c + 1)
                val i3 = vIdx(r + 1, c + 1)
                val i4 = vIdx(r + 1, c)
                objBuilder.append("f $i1 $i2 $i3\nf $i1 $i3 $i4\n")

                val p1 = floatArrayOf(vertices[r][c * 3], vertices[r][c * 3 + 1], vertices[r][c * 3 + 2])
                val p2 = floatArrayOf(vertices[r][(c + 1) * 3], vertices[r][(c + 1) * 3 + 1], vertices[r][(c + 1) * 3 + 2])
                val p3 = floatArrayOf(vertices[r + 1][(c + 1) * 3], vertices[r + 1][(c + 1) * 3 + 1], vertices[r + 1][(c + 1) * 3 + 2])
                val p4 = floatArrayOf(vertices[r + 1][c * 3], vertices[r + 1][c * 3 + 1], vertices[r + 1][c * 3 + 2])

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

    private inner class CameraBackgroundRenderer : GLSurfaceView.Renderer {
        private var programId = 0
        private var posHandle = 0
        private var texHandle = 0
        private var samplerHandle = 0

        private val quadCoords = floatArrayOf(
            -1f, -1f,
             1f, -1f,
            -1f,  1f,
             1f,  1f
        )
        private val quadTexCoords = floatArrayOf(
            0f, 1f,
            1f, 1f,
            0f, 0f,
            1f, 0f
        )

        private val vertexBuffer: FloatBuffer = ByteBuffer.allocateDirect(quadCoords.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(quadCoords)
                position(0)
            }
        private val texCoordBuffer: FloatBuffer = ByteBuffer.allocateDirect(quadTexCoords.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(quadTexCoords)
                position(0)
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
                lastFrameTimestampNs = frame.timestamp

                try {
                    val depthImage = frame.acquireDepthImage16Bits()
                    val plane = depthImage.planes[0]
                    val shortBuf = plane.buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
                    val arr = ShortArray(shortBuf.remaining())
                    shortBuf.get(arr)
                    lastDepthWidth = depthImage.width
                    lastDepthHeight = depthImage.height
                    lastDepthData = arr
                    depthImage.close()
                } catch (_: Exception) {
                    // Cihazda derinlik verisi hazır değilse PixelCopy fallback kullanılır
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
}
