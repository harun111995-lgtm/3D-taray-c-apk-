package com.tarayici

import android.app.*
import android.content.*
import android.graphics.*
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore.Downloads
import android.view.*
import android.widget.*
import kotlin.math.*

// Düğmeler sistem çubuklarının altında kalmasın
fun <T : View> fit(v: T): T = v.apply {
  setOnApplyWindowInsetsListener { view, i ->
    @Suppress("DEPRECATION")
    view.setPadding(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
    i
  }
}

fun saveObj(c: Activity, name: String, text: String) {
  val v = ContentValues().apply {
    put(Downloads.DISPLAY_NAME, "${name}_${System.currentTimeMillis()}.obj")
    put(Downloads.MIME_TYPE, "application/octet-stream")
  }
  val u = c.contentResolver.insert(Downloads.EXTERNAL_CONTENT_URI, v) ?: return
  c.contentResolver.openOutputStream(u)?.use { it.write(text.toByteArray()) }
  c.runOnUiThread { Toast.makeText(c, "İndirilenler'e kaydedildi", Toast.LENGTH_LONG).show() }
}

// Açı haritası: iç halka yandan, dış halka üstten. Kırmızı eksik, sarı zayıf, yeşil tamam
class Ring(c: Context, private val hits: Array<IntArray>) : View(c) {
  var now = 0
  private val p = Paint(1)
  override fun onDraw(cv: Canvas) {
    for (l in 0..1) for (a in 0..11) {
      val t = Math.toRadians(a * 30.0 + 15); val r = width * (if (l == 0) 0.25f else 0.43f)
      val x = width / 2 + r * sin(t).toFloat(); val y = height / 2 + r * cos(t).toFloat()
      if (now == l * 12 + a) { p.color = Color.WHITE; cv.drawCircle(x, y, 20f, p) }
      p.color = when { hits[l][a] == 0 -> Color.RED; hits[l][a] < 3 -> Color.YELLOW; else -> Color.GREEN }
      cv.drawCircle(x, y, 13f, p)
    }
  }
}

class Viewer(c: Context, private val pts: List<FloatArray>) : View(c) {
  private var yaw = 0.5f; private var pitch = 1.1f
  private val p = Paint()
  private val mid = FloatArray(3) { i -> if (pts.isEmpty()) 0f else (pts.minOf { it[i] } + pts.maxOf { it[i] }) / 2 }
  private val span = (pts.maxOfOrNull { q -> (0..2).maxOf { abs(q[it] - mid[it]) } } ?: 1f).coerceAtLeast(1f)
  private var lx = 0f; private var ly = 0f
  override fun onTouchEvent(e: MotionEvent): Boolean {
    if (e.action == MotionEvent.ACTION_MOVE) { yaw += (e.x - lx) / 200; pitch += (e.y - ly) / 200; invalidate() }
    lx = e.x; ly = e.y; return true
  }
  override fun onDraw(cv: Canvas) {
    cv.drawColor(Color.DKGRAY)
    val s = width * 0.4f / span
    pts.map { q ->
      val x = q[0]-mid[0]; val y = q[1]-mid[1]; val z = q[2]-mid[2]
      val a = x*cos(yaw) - y*sin(yaw); val b = x*sin(yaw) + y*cos(yaw)
      floatArrayOf(a, z*sin(pitch) + b*cos(pitch), b*sin(pitch) - z*cos(pitch), q[3], q[4], q[5])
    }.sortedByDescending { it[2] }.forEach {
      p.color = Color.rgb(it[3], it[4], it[5])
      cv.drawCircle(width/2 + it[0]*s, height/2 - it[1]*s, 6f, p)
    }
  }
}

class FilesActivity : Activity() {
  override fun onCreate(b: Bundle?) { super.onCreate(b); list() }
  private fun list() {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    contentResolver.query(Downloads.EXTERNAL_CONTENT_URI, arrayOf(Downloads._ID, Downloads.DISPLAY_NAME),
      "${Downloads.DISPLAY_NAME} LIKE '%.obj'", null, "${Downloads._ID} DESC")?.use {
      while (it.moveToNext()) {
        val u = ContentUris.withAppendedId(Downloads.EXTERNAL_CONTENT_URI, it.getLong(0))
        val n = it.getString(1)
        box.addView(Button(this).apply { text = n; setOnClickListener {
          AlertDialog.Builder(this@FilesActivity).setTitle(n)
            .setPositiveButton("Görüntüle") { _, _ -> show(u) }
            .setNegativeButton("Sil") { _, _ -> contentResolver.delete(u, null, null); list() }.show()
        } })
      }
    }
    setContentView(fit(ScrollView(this).apply { addView(box) }))
  }
  private fun show(u: Uri) {
    val all = contentResolver.openInputStream(u)!!.bufferedReader().useLines { l ->
      l.filter { it.startsWith("v ") }.map { line ->
        val t = line.split(" ").drop(1).map { it.toFloat() }
        floatArrayOf(t[0], t[1], t[2], (t.getOrElse(3) { 0.8f }) * 255, (t.getOrElse(4) { 0.8f }) * 255, (t.getOrElse(5) { 0.8f }) * 255)
      }.toList() }
    val step = all.size / 20000 + 1
    Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar).apply {
      setContentView(fit(FrameLayout(this@FilesActivity).apply { addView(Viewer(context, all.filterIndexed { i, _ -> i % step == 0 })) }))
    }.show()
  }
}

class Pad(c: Context) : View(c) {
  val bmp: Bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
  private val cv = Canvas(bmp)
  private val pen = Paint(1).apply { color = Color.BLACK; strokeWidth = 10f; strokeCap = Paint.Cap.ROUND; textSize = 70f; textAlign = Paint.Align.CENTER }
  private var lx = 0f; private var ly = 0f
  private fun side() = min(width, height).toFloat()
  override fun onDraw(c: Canvas) { c.drawBitmap(bmp, null, RectF(0f, 0f, side(), side()), null) }
  override fun onTouchEvent(e: MotionEvent): Boolean {
    val x = e.x * 400 / side(); val y = e.y * 400 / side()
    if (e.action == MotionEvent.ACTION_DOWN) cv.drawPoint(x, y, pen) else cv.drawLine(lx, ly, x, y, pen)
    lx = x; ly = y; invalidate(); return true
  }
  fun write(t: String) { cv.drawText(t, 200f, 220f, pen); invalidate() }
  fun clear() { bmp.eraseColor(Color.WHITE); invalidate() }
}

class DrawActivity : Activity() {
  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    val pad = Pad(this)
    val word = EditText(this).apply { hint = "Yazı" }
    val wide = EditText(this).apply { hint = "Genişlik (mm)"; setText("100"); inputType = 2 }
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun button(t: String, f: () -> Unit) = box.addView(Button(this).apply { text = t; setOnClickListener { f() } })
    box.addView(word); box.addView(wide)
    button("Yazıyı ekle") { pad.write(word.text.toString()) }
    button("Temizle") { pad.clear() }
    fun make(litho: Boolean) = saveObj(this, if (litho) "litofan" else "kabartma",
      relief(pad.bmp, wide.text.toString().toFloatOrNull() ?: 100f, litho))
    button("Kabartma OBJ (yükseltilmiş)") { make(false) }
    button("Litofan OBJ (çizgiler kalın)") { make(true) }
    box.addView(pad, LinearLayout.LayoutParams(-1, 0, 1f))
    setContentView(fit(box))
  }

  // Kapalı (su geçirmez) yükseklik haritası, ölçüler mm
  private fun relief(b: Bitmap, mm: Float, litho: Boolean): String {
    val n = 200; val s = Bitmap.createScaledBitmap(b, n, n, true)
    val base = if (litho) 0.8f else 2f; val add = if (litho) 2.2f else 2f
    val o = StringBuilder()
    for (top in 0..1) for (j in 0 until n) for (i in 0 until n) {
      val dark = 1f - Color.red(s.getPixel(i, j)) / 255f
      o.append("v ${i * mm / (n-1)} ${(n-1-j) * mm / (n-1)} ${if (top == 1) base + add * dark else 0f}\n")
    }
    fun id(top: Int, i: Int, j: Int) = top * n * n + j * n + i + 1
    fun quad(a: Int, b: Int, c: Int, d: Int) { o.append("f $a $b $c\nf $a $c $d\n") }
    for (j in 0 until n-1) for (i in 0 until n-1) {
      quad(id(1,i,j+1), id(1,i+1,j+1), id(1,i+1,j), id(1,i,j))
      quad(id(0,i,j), id(0,i+1,j), id(0,i+1,j+1), id(0,i,j+1))
    }
    for (k in 0 until n-1) {
      val e = n-1
      quad(id(1,k,0), id(1,k+1,0), id(0,k+1,0), id(0,k,0))
      quad(id(0,k,e), id(0,k+1,e), id(1,k+1,e), id(1,k,e))
      quad(id(0,0,k), id(0,0,k+1), id(1,0,k+1), id(1,0,k))
      quad(id(1,e,k), id(1,e,k+1), id(0,e,k+1), id(0,e,k))
    }
    return o.toString()
  }
}
