package com.mirrorfx

import android.graphics.*
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import kotlin.math.*

enum class Mode(val title: String) { PORTRAIT("سه‌چهره"), NOIR("نوآر"), DANCE("رقص"), AVATAR("آواتار"), BEHIND("پشت"), MERGE("ترکیب") }

/** cut = person with transparent background, poses = body landmarks, faces = blendshapes per person */
class Scene(val frame: Bitmap, val cut: Bitmap, val poses: List<List<NormalizedLandmark>>,
            val faces: List<List<NormalizedLandmark>?>)

private class Layer(val bmp: Bitmap, val anchor: PointF?, val size: Float)

class Effects {
    var count = 4
    var fuse = false
    private val history = ArrayDeque<Bitmap>()
    private val layers = ArrayList<Layer>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tints = intArrayOf(0xFF5CF2FF.toInt(), 0xFFFF5CD6.toInt(), 0xFFFFD75C.toInt(), 0xFF8CFF6B.toInt())

    fun clear() { layers.clear(); history.clear(); lookLeft = null; lookRight = null }
    private var lookLeft: Bitmap? = null
    private var lookRight: Bitmap? = null
    private var tick = 0

    private fun gray(contrast: Float, light: Float) = ColorMatrixColorFilter(ColorMatrix().apply {
        setSaturation(0f)
        postConcat(ColorMatrix(floatArrayOf(contrast,0f,0f,0f,light, 0f,contrast,0f,0f,light,
            0f,0f,contrast,0f,light, 0f,0f,0f,1f,0f)))
    })

    private fun studio(c: Canvas, w: Float, h: Float) {
        paint.shader = RadialGradient(w / 2, h * .4f, h * .65f, 0xFF4A4542.toInt(), 0xFF050505.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, paint); reset()
    }

    private fun draw(c: Canvas, b: Bitmap, dx: Float, alpha: Int, screen: Boolean = false) {
        paint.alpha = alpha
        paint.xfermode = if (screen) PorterDuffXfermode(PorterDuff.Mode.SCREEN) else null
        c.drawBitmap(b, dx, 0f, paint); paint.xfermode = null; paint.alpha = 255
    }
    fun capture(s: Scene) {
        if (layers.size == 5) layers.removeAt(0)
        val p = s.poses.firstOrNull()
        layers.add(Layer(s.cut, p?.let { chest(it, s.frame) }, p?.let { shoulders(it, s.frame) } ?: 0f))
    }

    fun render(mode: Mode, s: Scene): Bitmap {
        val w = s.frame.width.toFloat(); val h = s.frame.height.toFloat()
        val out = s.frame.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        if (tick++ % 5 == 0) history.addLast(s.cut)      // one snapshot every few frames
        while (history.size > 6) history.removeFirst()
        when (mode) {
            Mode.PORTRAIT -> {
                s.poses.firstOrNull()?.let { p ->        // remembers you each time you turn your head
                    val yaw = (p[0].x() - (p[7].x() + p[8].x()) / 2) * w / max(shoulders(p, s.frame), 1f)
                    if (yaw < -.11f) lookLeft = s.cut
                    if (yaw > .11f) lookRight = s.cut
                }
                studio(c, w, h)
                lookLeft?.let { draw(c, it, -w * .22f, 190, true) }
                lookRight?.let { draw(c, it, w * .22f, 190, true) }
                draw(c, s.cut, 0f, 225)
                if (lookLeft == null || lookRight == null) {
                    paint.color = Color.WHITE; paint.textSize = w * .045f; paint.textAlign = Paint.Align.CENTER
                    c.drawText("سرت را به چپ و راست بچرخان", w / 2, h * .08f, paint); reset()
                }
            }
            Mode.NOIR -> {
                paint.colorFilter = gray(1.3f, 45f); c.drawBitmap(s.frame, 0f, 0f, paint)
                paint.colorFilter = gray(1.1f, 0f)
                for (i in count downTo 1) {
                    val side = if (i % 2 == 0) 1 else -1
                    draw(c, s.cut, side * ((i + 1) / 2) * w * .09f, 85)
                }
                paint.colorFilter = gray(.55f, -12f); draw(c, s.cut, 0f, 255); reset()
            }
            Mode.DANCE -> {
                c.drawColor(0xFF05040D.toInt())
                val past = history.toList().takeLast(count)
                past.forEachIndexed { i, b ->           // older moments trail further and fainter
                    draw(c, b, -(past.size - i) * w * .085f, 60 + i * 110 / max(1, past.size), true)
                }
                draw(c, s.cut, 0f, 235, true)
            }
            Mode.AVATAR -> {
                studio(c, w, h)
                s.poses.forEachIndexed { i, p -> human(c, s, p, i) }
            }
            Mode.BEHIND -> s.poses.forEachIndexed { i, p ->   // character stands in front, you behind it
                c.save(); c.translate(w * .2f, h * .04f); human(c, s, p, i); c.restore()
            }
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

    private var skin = 0xFFC99274.toInt()
    private var shirt = 0xFF5A6478.toInt()
    private var pants = 0xFF2D3142.toInt()

    private fun shade(c: Int, k: Float) = Color.rgb(min(255f, Color.red(c) * k).toInt(),
        min(255f, Color.green(c) * k).toInt(), min(255f, Color.blue(c) * k).toInt())

    /** Takes a colour from the real person and blends it in slowly to avoid flicker. */
    private fun sample(f: Bitmap, p: PointF, old: Int): Int {
        val x = p.x.toInt(); val y = p.y.toInt()
        if (x !in 0 until f.width || y !in 0 until f.height) return old
        val n = f.getPixel(x, y)
        fun mix(a: Int, b: Int) = (a * 9 + b) / 10
        return Color.rgb(mix(Color.red(old), Color.red(n)), mix(Color.green(old), Color.green(n)),
            mix(Color.blue(old), Color.blue(n)))
    }

    private fun volume(a: PointF, b: PointF, r: Float, color: Int) {
        val d = max(1f, hypot(b.x - a.x, b.y - a.y))
        val nx = -(b.y - a.y) / d * r; val ny = (b.x - a.x) / d * r
        val m = mid(a, b)
        paint.shader = LinearGradient(m.x + nx, m.y + ny, m.x - nx, m.y - ny,
            intArrayOf(shade(color, .6f), shade(color, 1.15f), shade(color, .75f)), null, Shader.TileMode.CLAMP)
    }

    /** Rounded, tapered body part with light and shadow. */
    private fun limb(c: Canvas, a: PointF, b: PointF, ra: Float, rb: Float, color: Int) {
        val ang = atan2(b.y - a.y, b.x - a.x); val deg = Math.toDegrees(ang.toDouble()).toFloat()
        val path = Path()
        path.arcTo(RectF(a.x - ra, a.y - ra, a.x + ra, a.y + ra), deg + 90, 180f)
        path.arcTo(RectF(b.x - rb, b.y - rb, b.x + rb, b.y + rb), deg - 90, 180f)
        path.close()
        volume(a, b, max(ra, rb), color); c.drawPath(path, paint); paint.shader = null
    }

    /** Human character: drawn body in your clothing colours, with your live head, hair and expressions. */
    private fun human(c: Canvas, s: Scene, p: List<NormalizedLandmark>, n: Int) {
        val f = s.frame; val u = max(shoulders(p, f), 30f)
        fun q(i: Int) = pt(p[i], f)
        fun seen(vararg i: Int) = i.all { p[it].visibility().orElse(0f) > .4f }
        val face = s.faces.getOrNull(n)
        val chin = mid(q(9), q(10))
        if (seen(11, 12)) {
            shirt = sample(f, mid(chest(p, f), mid(q(23), q(24))), shirt)
            face?.let { skin = sample(f, pt(it[50], f), skin) }
        }
        if (seen(23, 25)) pants = sample(f, mid(q(23), q(25)), pants)
        reset()
        for ((hip, knee, ankle, toe) in listOf(listOf(23, 25, 27, 31), listOf(24, 26, 28, 32))) {
            if (seen(hip, knee)) limb(c, q(hip), q(knee), u * .2f, u * .14f, pants)
            if (seen(knee, ankle)) limb(c, q(knee), q(ankle), u * .14f, u * .09f, pants)
            if (seen(ankle, toe)) limb(c, q(ankle), q(toe), u * .1f, u * .08f, 0xFF3A2C26.toInt())
        }
        if (seen(11, 12)) {
            val l = q(11); val r = q(12); val hl = q(23); val hr = q(24); val top = chest(p, f)
            limb(c, top, chin, u * .13f, u * .11f, skin)
            val body = Path().apply {
                moveTo(l.x, l.y); quadTo(top.x, top.y - u * .2f, r.x, r.y)
                quadTo((r.x * 2 + hr.x * 2) / 4 * .9f + top.x * .1f, (r.y + hr.y) / 2, hr.x, hr.y)
                lineTo(hl.x, hl.y)
                quadTo((l.x * 2 + hl.x * 2) / 4 * .9f + top.x * .1f, (l.y + hl.y) / 2, l.x, l.y); close()
            }
            volume(top, mid(hl, hr), u * .6f, shirt); c.drawPath(body, paint); paint.shader = null
        }
        for ((sh, el, wr) in listOf(Triple(11, 13, 15), Triple(12, 14, 16))) {
            if (seen(sh, el)) limb(c, q(sh), q(el), u * .15f, u * .1f, shirt)
            if (!seen(el, wr)) continue
            limb(c, q(el), q(wr), u * .095f, u * .06f, skin)
            val tips = listOf(wr + 2, wr + 4, wr + 6)        // pinky, index, thumb
            limb(c, q(wr), mid(q(tips[0]), q(tips[1])), u * .07f, u * .08f, skin)
            tips.forEach { limb(c, q(wr), q(it), u * .045f, u * .03f, skin) }
        }
        // head: real pixels, so eyes, mouth and hair match you exactly
        val xs = face?.map { it.x() * f.width } ?: listOf(q(7).x, q(8).x)
        val ys = face?.map { it.y() * f.height } ?: listOf(q(0).y - u * .25f, q(0).y + u * .3f)
        val x0 = xs.minOrNull()!!; val x1 = xs.maxOrNull()!!; val y0 = ys.minOrNull()!!; val y1 = ys.maxOrNull()!!
        val fw = x1 - x0; val fh = y1 - y0
        c.save()
        c.clipPath(Path().apply {
            addOval(x0 - fw * .25f, y0 - fh * .5f, x1 + fw * .25f, y1 + fh * .05f, Path.Direction.CW)
        })
        c.drawBitmap(s.cut, 0f, 0f, paint)
        c.restore()
    }
}
