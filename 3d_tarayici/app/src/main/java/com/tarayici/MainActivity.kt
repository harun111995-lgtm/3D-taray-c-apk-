package com.tarayici

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.opengl.GLES11Ext
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import com.google.ar.core.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.*

data class V(val x: Int, val y: Int, val z: Int)
class Cell { var n = 0; var r = 0; var g = 0; var b = 0 }

class MainActivity : Activity(), GLSurfaceView.Renderer {
  private val size = 0.004f      // voksel: 4 mm
  private val radius = 0.20f     // merkezden taranan alan: 20 cm
  private var session: Session? = null
  private lateinit var view: GLSurfaceView
  private lateinit var info: TextView
  private val voxels = HashMap<V, Cell>()
  private val hits = Array(2) { IntArray(12) }
  private lateinit var ring: Ring
  private var center: FloatArray? = null
  private var floorY = 0f
  private var lastDepth = 0L
  @Volatile private var start = false
  private var tex = 0; private var prog = 0; private var w = 1; private var h = 1
  private fun buf(vararg f: Float) = ByteBuffer.allocateDirect(f.size * 4)
    .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(f); position(0) }
  private val quad: FloatBuffer = buf(-1f,-1f, 1f,-1f, -1f,1f, 1f,1f)
  private val uv: FloatBuffer = buf(*FloatArray(8))

  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    view = GLSurfaceView(this).apply { setEGLContextClientVersion(2); setRenderer(this@MainActivity) }
    info = TextView(this).apply { textSize = 22f; setTextColor(-1); setBackgroundColor(0x99000000.toInt()); gravity = Gravity.CENTER; setPadding(24,24,24,24) }
    window.addFlags(128) // ekran açık kalsın
    ring = Ring(this, hits)
    val bar = LinearLayout(this)
    fun button(t: String, f: () -> Unit) = bar.addView(Button(this).apply { text = t; setOnClickListener { f() } }, LinearLayout.LayoutParams(0, -2, 1f))
    button("Başlat") { start = true }
    button("OBJ kaydet") { view.queueEvent { save() } }
    button("Dosyalar") { startActivity(Intent(this, FilesActivity::class.java)) }
    button("Çiz / Yaz") { startActivity(Intent(this, DrawActivity::class.java)) }
    setContentView(fit(FrameLayout(this).apply {
      addView(view)
      addView(info, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
      addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
      addView(ring, FrameLayout.LayoutParams(320, 320, Gravity.END or Gravity.CENTER_VERTICAL))
    }))
  }

  override fun onResume() {
    super.onResume()
    if (checkSelfPermission(Manifest.permission.CAMERA) != 0) { requestPermissions(arrayOf(Manifest.permission.CAMERA), 1); return }
    try {
      if (session == null) {
        if (ArCoreApk.getInstance().requestInstall(this, true) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) return
        session = Session(this).also { s -> s.configure(s.config.apply {
          depthMode = Config.DepthMode.RAW_DEPTH_ONLY
          focusMode = Config.FocusMode.AUTO
        }) }
      }
      session!!.resume(); view.onResume()
    } catch (e: Exception) { info.text = "ARCore başlatılamadı: $e" }
  }
  override fun onPause() { super.onPause(); view.onPause(); session?.pause() }

  private fun say(t: String) = runOnUiThread { info.text = t }

  override fun onSurfaceCreated(g: GL10?, c: EGLConfig?) {
    val t = IntArray(1); glGenTextures(1, t, 0); tex = t[0]
    glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
    fun sh(type: Int, src: String) = glCreateShader(type).also { glShaderSource(it, src); glCompileShader(it) }
    prog = glCreateProgram()
    glAttachShader(prog, sh(GL_VERTEX_SHADER, "attribute vec4 p;attribute vec2 t;varying vec2 v;void main(){gl_Position=p;v=t;}"))
    glAttachShader(prog, sh(GL_FRAGMENT_SHADER, "#extension GL_OES_EGL_image_external : require\nprecision mediump float;uniform samplerExternalOES s;varying vec2 v;void main(){gl_FragColor=texture2D(s,v);}"))
    glLinkProgram(prog)
  }
  override fun onSurfaceChanged(g: GL10?, width: Int, height: Int) { w = width; h = height; glViewport(0, 0, w, h) }

  override fun onDrawFrame(g: GL10?) {
    val s = session ?: return
    try {
      s.setCameraTextureName(tex); s.setDisplayGeometry(0, w, h)
      val f = s.update()
      quad.position(0); uv.position(0)
      f.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad, Coordinates2d.TEXTURE_NORMALIZED, uv)
      quad.position(0); uv.position(0)
      glUseProgram(prog)
      val p = glGetAttribLocation(prog, "p"); val t = glGetAttribLocation(prog, "t")
      glVertexAttribPointer(p, 2, GL_FLOAT, false, 0, quad); glVertexAttribPointer(t, 2, GL_FLOAT, false, 0, uv)
      glEnableVertexAttribArray(p); glEnableVertexAttribArray(t)
      glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
      scan(s, f)
    } catch (_: Exception) { }
  }

  private fun scan(s: Session, f: Frame) {
    val cam = f.camera
    if (cam.trackingState != TrackingState.TRACKING) return say("Telefonu yavaşça hareket ettirin")
    if (start) {
      val hit = f.hitTest(w / 2f, h / 2f).firstOrNull() ?: return say("Nesneyi ortalayın, telefonu sağa sola gezdirin")
      val c = hit.hitPose.translation
      center = c; start = false; voxels.clear(); hits.forEach { it.fill(0) }
      floorY = s.getAllTrackables(Plane::class.java)
        .filter { it.type == Plane.Type.HORIZONTAL_UPWARD_FACING && it.centerPose.ty() < c[1] - 0.01f }
        .maxOfOrNull { it.centerPose.ty() } ?: (c[1] - 0.15f)
    }
    val c = center ?: return say("Nesneyi ekranın ortasına alıp Başlat'a basın")
    val pose = cam.pose
    val dx = pose.tx() - c[0]; val dy = pose.ty() - c[1]; val dz = pose.tz() - c[2]
    val d = sqrt(dx*dx + dy*dy + dz*dz)
    val z = pose.zAxis
    if (d < 0.25f) return say("UZAKLAŞIN (${(d*100).toInt()} cm)")
    if (d > 0.70f) return say("YAKLAŞIN (${(d*100).toInt()} cm)")
    if ((z[0]*dx + z[1]*dy + z[2]*dz) / d < 0.92f) return say("Kamerayı nesneye çevirin")

    val a = ((Math.toDegrees(atan2(dx, dz).toDouble()) + 360) % 360 / 30).toInt() % 12
    val level = if (asin(dy / d) < 0.6f) 0 else 1
    if (collect(f, c)) hits[level][a]++
    ring.now = level * 12 + a; ring.postInvalidate()

    val total = hits.sumOf { h -> h.sumOf { min(it, 3) } }
    val row = if (hits[level].all { it >= 3 }) 1 - level else level
    val miss = (0..11).filter { hits[row][it] < 3 }.minByOrNull { min((it - a + 12) % 12, (a - it + 12) % 12) }
    val dir = when {
      miss == null -> "Tarama tamam, OBJ kaydedin"
      row > level -> "YUKARI kaldırıp yukarıdan bakın"
      row < level -> "AŞAĞI indirip yandan bakın"
      miss == a -> if (hits[row][a] > 0) "Zayıf bölge: sabit tutup hafifçe oynatın" else "Sabit tutun"
      (miss - a + 12) % 12 <= 6 -> "SAĞA dönün →"
      else -> "← SOLA dönün"
    }
    say("$dir\n%${total * 100 / 72} · ${(d*100).toInt()} cm")
  }

  private fun collect(f: Frame, c: FloatArray): Boolean = try {
    f.acquireRawDepthImage16Bits().use { depth -> f.acquireRawDepthConfidenceImage().use { conf ->
      if (depth.timestamp == lastDepth) return@use false
      lastDepth = depth.timestamp
      val dp = depth.planes[0]; val cp = conf.planes[0]
      val db = dp.buffer.order(ByteOrder.nativeOrder())
      val k = f.camera.textureIntrinsics
      val sx = depth.width.toFloat() / k.imageDimensions[0]; val sy = depth.height.toFloat() / k.imageDimensions[1]
      var n = 0
      val m0 = floatArrayOf(0f,0f, 1f,0f, 0f,1f); val out = FloatArray(6)
      f.transformCoordinates2d(Coordinates2d.TEXTURE_NORMALIZED, m0, Coordinates2d.IMAGE_PIXELS, out)
      val img = f.acquireCameraImage()
      try {
      for (v in 0 until depth.height) for (u in 0 until depth.width) {
        if ((cp.buffer.get(v * cp.rowStride + u * cp.pixelStride).toInt() and 255) < 150) continue
        val m = (db.getShort(v * dp.rowStride + u * dp.pixelStride).toInt() and 0xffff) / 1000f
        if (m <= 0f || m > 1f) continue
        val q = f.camera.pose.transformPoint(floatArrayOf(
          m * (u - k.principalPoint[0] * sx) / (k.focalLength[0] * sx),
          m * (k.principalPoint[1] * sy - v) / (k.focalLength[1] * sy), -m))
        if (q[1] < floorY + 0.008f || hypot(hypot(q[0]-c[0], q[1]-c[1]), q[2]-c[2]) > radius) continue
        val key = V(floor(q[0]/size).toInt(), floor(q[1]/size).toInt(), floor(q[2]/size).toInt())
        val un = (u + 0.5f) / depth.width; val vn = (v + 0.5f) / depth.height
        val ix = (out[0] + (out[2]-out[0])*un + (out[4]-out[0])*vn).toInt().coerceIn(0, img.width-1)
        val iy = (out[1] + (out[3]-out[1])*un + (out[5]-out[1])*vn).toInt().coerceIn(0, img.height-1)
        fun px(i: Int, x: Int, y: Int) = img.planes[i].let { it.buffer.get(y*it.rowStride + x*it.pixelStride).toInt() and 255 }
        val l = px(0, ix, iy); val cb = px(1, ix/2, iy/2) - 128; val cr = px(2, ix/2, iy/2) - 128
        val cell = voxels.getOrPut(key) { Cell() }
        cell.n++; n++
        cell.r += (l + 1.402f*cr).toInt().coerceIn(0,255)
        cell.g += (l - 0.344f*cb - 0.714f*cr).toInt().coerceIn(0,255)
        cell.b += (l + 1.772f*cb).toInt().coerceIn(0,255)
      }
      } finally { img.close() }
      n > 50
    } }
  } catch (_: Exception) { false }

  private fun save() {
    val c = center ?: return
    val solid = voxels.filterValues { it.n >= 3 }.keys
    if (solid.isEmpty()) return say("Henüz veri yok")
    // yön (3 sayı) + yüzün 4 köşesi
    val faces = listOf("100 100 110 111 101", "-100 000 001 011 010", "010 010 011 111 110",
      "0-10 000 100 101 001", "001 001 101 111 011", "00-1 000 010 110 100").map { line ->
      line.split(" ").map { p -> Regex("-?\\d").findAll(p).map { it.value.toInt() }.toList() } }
    val ids = HashMap<V, Int>(); val vs = StringBuilder(); val fs = StringBuilder()
    for (b in solid) for (face in faces) {
      val n = face[0]
      if (V(b.x+n[0], b.y+n[1], b.z+n[2]) in solid) continue
      fs.append("f")
      for (o in face.drop(1)) {
        val p = V(b.x+o[0], b.y+o[1], b.z+o[2])
        fs.append(" ").append(ids.getOrPut(p) {
          val k = voxels.getValue(b); val q = k.n * 255f
          vs.append("v ${(p.x*size - c[0])*1000} ${-(p.z*size - c[2])*1000} ${(p.y*size - floorY)*1000} ${k.r/q} ${k.g/q} ${k.b/q}\n"); ids.size + 1 })
      }
      fs.append("\n")
    }
    saveObj(this, "tarama", vs.toString() + fs)
    runOnUiThread { Toast.makeText(this, "İndirilenler klasörüne kaydedildi", Toast.LENGTH_LONG).show() }
  }
}
