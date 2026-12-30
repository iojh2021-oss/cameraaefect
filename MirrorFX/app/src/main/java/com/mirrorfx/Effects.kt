package com.mirrorfx

import android.graphics.*
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import kotlin.math.*

enum class Mode(val title: String) { CLONES("چندحاله"), AVATAR("آواتار"), BEHIND("پشت شخصیت"), MERGE("ترکیب") }

/** cut = person with transparent background, poses = body landmarks, faces = blendshapes per person */
class Scene(val frame: Bitmap, val cut: Bitmap, val poses: List<List<NormalizedLandmark>>,
            val faces: List<Map<String, Float>>)

private class Layer(val bmp: Bitmap, val anchor: PointF?, val size: Float)

class Effects {
    var count = 4
    var fuse = false
    private val history = ArrayDeque<Bitmap>()
    private val layers = ArrayList<Layer>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tints = intArrayOf(0xFF5CF2FF.toInt(), 0xFFFF5CD6.toInt(), 0xFFFFD75C.toInt(), 0xFF8CFF6B.toInt())

    fun clear() { layers.clear(); history.clear() }
    fun capture(s: Scene) {
        if (layers.size == 5) layers.removeAt(0)
        val p = s.poses.firstOrNull()
        layers.add(Layer(s.cut, p?.let { chest(it, s.frame) }, p?.let { shoulders(it, s.frame) } ?: 0f))
    }

    fun render(mode: Mode, s: Scene): Bitmap {
        val w = s.frame.width.toFloat(); val h = s.frame.height.toFloat()
        val out = s.frame.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        history.addLast(s.cut)
        while (history.size > 40) history.removeFirst()
        when (mode) {
            Mode.CLONES -> {
                c.drawColor(0x99000018.toInt())
                for (i in count downTo 1) {        // each clone is an earlier moment of you
                    val old = history[max(0, history.lastIndex - i * 6)]
                    val side = if (i % 2 == 0) 1 else -1
                    paint.colorFilter = PorterDuffColorFilter(tints[(i - 1) % 4], PorterDuff.Mode.MULTIPLY)
                    paint.alpha = 235 - i * 25
                    c.drawBitmap(old, side * ((i + 1) / 2) * w * .23f, 0f, paint)
                }
                reset(); c.drawBitmap(s.cut, 0f, 0f, paint)
            }
            Mode.AVATAR -> {
                paint.shader = LinearGradient(0f, 0f, 0f, h, 0xFF15083A.toInt(), 0xFF064B5C.toInt(), Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, w, h, paint); reset()
                s.poses.forEachIndexed { i, p -> avatar(c, s, p, i, 255) }
            }
            Mode.BEHIND -> s.poses.forEachIndexed { i, p -> avatar(c, s, p, i, 185) }
            Mode.MERGE -> {
                val now = s.poses.firstOrNull()
                layers.forEachIndexed { i, l ->
                    val m = Matrix()
                    if (fuse && now != null && l.anchor != null && l.size > 1f) {   // align bodies into one
                        val a = chest(now, s.frame); val k = shoulders(now, s.frame) / l.size
                        m.postTranslate(-l.anchor.x, -l.anchor.y); m.postScale(k, k); m.postTranslate(a.x, a.y)
                    }
                    paint.alpha = if (fuse) 255 / (i + 2) else 230
                    c.drawBitmap(l.bmp, m, paint)
                }
                reset()
                if (!fuse) c.drawBitmap(s.cut, 0f, 0f, paint)
            }
        }
        return out
    }

    private fun reset() { paint.reset(); paint.isAntiAlias = true; paint.isFilterBitmap = true }
    private fun pt(l: NormalizedLandmark, f: Bitmap) = PointF(l.x() * f.width, l.y() * f.height)
    private fun mid(a: PointF, b: PointF) = PointF((a.x + b.x) / 2, (a.y + b.y) / 2)
    private fun chest(p: List<NormalizedLandmark>, f: Bitmap) = mid(pt(p[11], f), pt(p[12], f))
    private fun shoulders(p: List<NormalizedLandmark>, f: Bitmap) =
        pt(p[11], f).let { a -> pt(p[12], f).let { b -> hypot(a.x - b.x, a.y - b.y) } }

    /** A neon robot driven by the body, hands, feet and face. */
    private fun avatar(c: Canvas, s: Scene, p: List<NormalizedLandmark>, n: Int, alpha: Int) {
        val f = s.frame; val u = max(shoulders(p, f), 30f); val color = tints[n % 4]
        fun seen(i: Int) = p[i].visibility().orElse(0f) > .4f
        fun bone(a: Int, b: Int, width: Float) {
            if (!seen(a) || !seen(b)) return
            val x = pt(p[a], f); val y = pt(p[b], f)
            paint.strokeCap = Paint.Cap.ROUND; paint.style = Paint.Style.STROKE
            paint.color = color; paint.alpha = alpha; paint.strokeWidth = u * width
            c.drawLine(x.x, x.y, y.x, y.y, paint)
            paint.color = Color.WHITE; paint.alpha = alpha; paint.strokeWidth = u * width * .3f
            c.drawLine(x.x, x.y, y.x, y.y, paint)
            paint.style = Paint.Style.FILL; c.drawCircle(y.x, y.y, u * width * .4f, paint)
        }
        // torso
        if (seen(11) && seen(12)) {
            val q = listOf(11, 12, 24, 23).map { pt(p[it], f) }
            val path = Path().apply { moveTo(q[0].x, q[0].y); q.drop(1).forEach { lineTo(it.x, it.y) }; close() }
            paint.style = Paint.Style.FILL; paint.color = color; paint.alpha = alpha
            c.drawPath(path, paint)
            val heart = mid(chest(p, f), mid(q[2], q[3]))
            paint.color = Color.WHITE; paint.alpha = alpha; c.drawCircle(heart.x, heart.y, u * .12f, paint)
        }
        // arms, legs, fingers, feet
        intArrayOf(11,13, 13,15, 12,14, 14,16, 23,25, 25,27, 24,26, 26,28).toList().chunked(2)
            .forEach { bone(it[0], it[1], .22f) }
        intArrayOf(15,17, 15,19, 15,21, 16,18, 16,20, 16,22).toList().chunked(2).forEach { bone(it[0], it[1], .09f) }
        bone(27, 31, .16f); bone(28, 32, .16f)
        if (!seen(0)) return
        // head follows position and tilt, face follows expressions
        val nose = pt(p[0], f); val a = pt(p[7], f); val b = pt(p[8], f)
        val left = if (a.x < b.x) a else b; val right = if (a.x < b.x) b else a
        val r = max(hypot(a.x - b.x, a.y - b.y) * .85f, u * .28f)
        val face = s.faces.getOrNull(n) ?: emptyMap()
        fun v(k: String) = face[k] ?: 0f
        c.save()
        c.rotate(Math.toDegrees(atan2(right.y - left.y, right.x - left.x).toDouble()).toFloat(), nose.x, nose.y)
        paint.style = Paint.Style.FILL; paint.color = color; paint.alpha = alpha
        c.drawRoundRect(nose.x - r, nose.y - r * 1.2f, nose.x + r, nose.y + r, r * .6f, r * .6f, paint)
        for ((side, blink) in listOf(-1 to v("eyeBlinkRight"), 1 to v("eyeBlinkLeft"))) {
            val x = nose.x + side * r * .42f; val y = nose.y - r * .3f
            val open = r * .24f * max(.1f, 1 - blink * 1.4f)
            paint.color = Color.WHITE; c.drawOval(x - r * .24f, y - open, x + r * .24f, y + open, paint)
            paint.color = Color.BLACK; c.drawCircle(x, y, min(open, r * .11f), paint)
            paint.color = Color.WHITE; paint.strokeWidth = r * .08f
            val brow = y - r * (.38f + v("browInnerUp") * .25f)
            c.drawLine(x - r * .22f, brow, x + r * .22f, brow, paint)
        }
        val smile = (v("mouthSmileLeft") + v("mouthSmileRight")) / 2
        val mw = r * (.3f + smile * .3f); val mh = r * (.05f + v("jawOpen") * .45f)
        paint.color = 0xFF200020.toInt()
        c.drawOval(nose.x - mw, nose.y + r * .45f - mh, nose.x + mw, nose.y + r * .45f + mh, paint)
        c.restore(); reset()
    }
}
