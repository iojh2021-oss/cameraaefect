package com.mirrorfx

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.util.Size
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import android.graphics.drawable.GradientDrawable
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import android.content.pm.PackageManager
import android.graphics.*
import android.os.*
import android.provider.MediaStore
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.core.Camera
import androidx.camera.lifecycle.ProcessCameraProvider
import com.google.mediapipe.framework.image.*
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.hypot

class MainActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val fx = Effects()
    private lateinit var screen: ImageView
    private var mode = Mode.PORTRAIT
    private var front = true
    private var quality = 1
    private var smooth: FloatArray? = null
    private lateinit var web: android.webkit.WebView
    private var torch = false
    private var camera: Camera? = null
    private var lastUri: android.net.Uri? = null

    private fun openLast() {
        val uri = lastUri ?: return toast("هنوز عکسی ذخیره نشده")
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/jpeg")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { toast("برنامه‌ای برای نمایش عکس پیدا نشد") }
    }
    private var last: Scene? = null          // used on worker thread only
    private var shown: Bitmap? = null

    private fun base(name: String) = BaseOptions.builder().setModelAssetPath(name).build()
    private val pose by lazy {
        PoseLandmarker.createFromOptions(this, PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(base("pose.task")).setRunningMode(RunningMode.VIDEO)
            .setNumPoses(3).setOutputSegmentationMasks(true).build())
    }
    private val face by lazy {
        FaceLandmarker.createFromOptions(this, FaceLandmarker.FaceLandmarkerOptions.builder()
            .setBaseOptions(base("face.task")).setRunningMode(RunningMode.VIDEO)
            .setNumFaces(3).setOutputFaceBlendshapes(true).build())
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        screen = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val grid = Grid(this)
        web = android.webkit.WebView(this).apply {
            settings.javaScriptEnabled = true; setBackgroundColor(Color.BLACK); visibility = View.GONE
            loadDataWithBaseURL("https://localhost/", assets.open("avatar.html").bufferedReader().readText(), "text/html", "utf-8", null)
        }
        val pick = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            val bytes = uri?.let { contentResolver.openInputStream(it)?.use { s -> s.readBytes() } } ?: return@registerForActivityResult
            val data = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            web.evaluateJavascript("load('data:model/gltf-binary;base64,$data')", null)
        }
        fun bar(vararg v: View) = LinearLayout(this).apply {
            gravity = Gravity.CENTER; setPadding(0, 16, 0, 16)
            v.forEach { addView(it, LinearLayout.LayoutParams(0, -2, 1f)) }
        }
        fun label(t: String, size: Float = 13f, tap: (TextView) -> Unit) = TextView(this).apply {
            text = t; textSize = size; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            setPadding(0, 12, 0, 12); setOnClickListener { tap(this) }
        }
        var delay = 0; var editEv = false; var ev = 0
        val ruler = Ruler(this) { step ->
            if (editEv) camera?.let { cam ->
                val range = cam.cameraInfo.exposureState.exposureCompensationRange
                ev = (ev + step).coerceIn(range.lower, range.upper)
                cam.cameraControl.setExposureCompensationIndex(ev)
            } else { fx.count = (fx.count + step).coerceIn(1, 6) }
            Unit
        }
        val top = bar(
            label("⚡", 20f) { torch = !torch; camera?.cameraControl?.enableTorch(torch) },
            label("⏱ 0", 16f) { delay = when (delay) { 0 -> 3; 3 -> 10; else -> 0 }; it.text = "⏱ $delay" },
            label("▦", 22f) { grid.visibility = if (grid.visibility == View.VISIBLE) View.GONE else View.VISIBLE },
            label("✕", 20f) { worker.execute { fx.clear() } })
        val title = label("", 14f) {}
        val filters = ArrayList<TextView>()
        fun select(i: Int) {
            mode = Mode.entries[i]
            title.text = "فیلتر ${i + 1} از ${Mode.entries.size} : ${mode.title}"
            web.visibility = if (mode == Mode.AVATAR) View.VISIBLE else View.GONE
            filters.forEachIndexed { j, v ->
                v.setTextColor(if (j == i) Color.BLACK else Color.WHITE)
                v.background = GradientDrawable().apply {
                    cornerRadius = 48f; setColor(if (j == i) 0xFFFFB300.toInt() else 0xFF1C1C1F.toInt()) }
            }
        }
        val strip = LinearLayout(this)
        Mode.entries.forEachIndexed { i, f ->
            val button = label("${i + 1}\n${f.title}", 12f) { select(i) }
            filters.add(button)
            strip.addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(4, 0, 4, 0) })
        }
        select(mode.ordinal)
        val chips = bar(
            label("تعداد ◂▸") { editEv = false },
            label("نور ◂▸") { editEv = true },
            label("＋ لایه") { worker.execute { last?.let(fx::capture) }; select(Mode.MERGE.ordinal) },
            label("◎ ادغام") { worker.execute { fx.fuse = !fx.fuse } },
            label("720p") { quality = (quality + 1) % 3; it.text = listOf("480p", "720p", "1080p")[quality]; startCamera() },
            label("مدل 3D") { pick.launch("*/*") })
        val shutter = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE); setStroke(8, Color.GRAY) }
            setOnClickListener { postDelayed({ save() }, delay * 1000L) }
        }
        val size = (72 * resources.displayMetrics.density).toInt()
        val bottom = bar(label("🖼", 26f) { openLast() })
        bottom.addView(shutter, LinearLayout.LayoutParams(size, size))
        bottom.addView(label("⟲", 32f) { front = !front; torch = false; startCamera() }, LinearLayout.LayoutParams(0, -2, 1f))
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(Color.BLACK)
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addView(top)
            addView(FrameLayout(context).apply { addView(screen); addView(web); addView(grid) }, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(ruler, LinearLayout.LayoutParams(-1, size * 2 / 3))
            addView(title); addView(strip); addView(chips); addView(bottom)
        })
        val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            if (ok) startCamera() else toast("بدون اجازه دوربین، برنامه کار نمی‌کند")
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else ask.launch(Manifest.permission.CAMERA)
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(
                    listOf(Size(640, 480), Size(1280, 720), Size(1920, 1080))[quality], ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(worker, ::process)
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, if (front) CameraSelector.DEFAULT_FRONT_CAMERA
                else CameraSelector.DEFAULT_BACK_CAMERA, analysis)
        }, mainExecutor)
    }

    private fun process(proxy: ImageProxy) = proxy.use {
        val raw = it.toBitmap()
        val m = Matrix().apply {
            postRotate(it.imageInfo.rotationDegrees.toFloat()); if (front) postScale(-1f, 1f)
        }
        val frame = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
        val image = BitmapImageBuilder(frame).build()
        val time = SystemClock.uptimeMillis()
        val body = pose.detectForVideo(image, time)

        // cut every detected person out of the background
        val px = IntArray(frame.width * frame.height)
        frame.getPixels(px, 0, frame.width, 0, 0, frame.width, frame.height)
        val conf = FloatArray(px.size)
        body.segmentationMasks().ifPresent { masks ->
            masks.forEach { mask ->
                val buf = ByteBufferExtractor.extract(mask).order(ByteOrder.nativeOrder()).asFloatBuffer()
                for (i in px.indices) conf[i] = maxOf(conf[i], buf.get(i))
                mask.close()
            }
        }
        // blend with the previous mask so edges do not flicker
        smooth?.takeIf { s -> s.size == conf.size }?.let { old -> for (i in conf.indices) conf[i] = conf[i] * .7f + old[i] * .3f }
        smooth = conf
        for (i in px.indices) {
            val alpha = (((conf[i] - .3f) / .5f).coerceIn(0f, 1f) * 255).toInt()
            px[i] = (px[i] and 0x00FFFFFF) or (alpha shl 24)
        }
        val cut = Bitmap.createBitmap(px, frame.width, frame.height, Bitmap.Config.ARGB_8888)

        // faces, matched to each body by nose position
        var faces = emptyList<List<NormalizedLandmark>?>()
        if (mode == Mode.AVATAR || mode == Mode.BEHIND) {
            val found = face.detectForVideo(image, time).faceLandmarks()
            faces = body.landmarks().map { p ->
                found.minByOrNull { hypot(it[1].x() - p[0].x(), it[1].y() - p[0].y()) }
                    ?.takeIf { hypot(it[1].x() - p[0].x(), it[1].y() - p[0].y()) < .15f }
            }
        }
        if (mode == Mode.AVATAR) body.worldLandmarks().firstOrNull()?.let { p ->
            val json = p.joinToString(",", "pose([", "])") { "[${it.x()},${it.y()},${it.z()},${it.visibility().orElse(0f)}]" }
            runOnUiThread { web.evaluateJavascript(json, null) }
        }
        val scene = Scene(frame, cut, body.landmarks(), faces)
        last = scene
        val out = fx.render(mode, scene)
        runOnUiThread { shown = out; screen.setImageBitmap(out) }
    }

    private fun save() {
        if (mode != Mode.AVATAR) { shown?.let(::store); return }
        web.evaluateJavascript("shot()") { result ->
            val bytes = android.util.Base64.decode(result.trim('"').substringAfter(","), android.util.Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let(::store)
        }
    }

    private fun store(bmp: Bitmap) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "mirrorfx_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
        contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        lastUri = uri
        toast("در گالری ذخیره شد")
    }

    private fun toast(t: String) { Toast.makeText(this, t, Toast.LENGTH_SHORT).show() }
    override fun onDestroy() { super.onDestroy(); worker.shutdown() }
}
