package com.mirrorfx

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.*
import android.os.*
import android.provider.MediaStore
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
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
    private var mode = Mode.CLONES
    private var front = true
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
        screen = ImageView(this)
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun row(vararg items: Pair<String, () -> Unit>) = panel.addView(LinearLayout(this).apply {
            items.forEach { (label, action) ->
                addView(Button(context).apply { text = label; setOnClickListener { action() } },
                    LinearLayout.LayoutParams(0, -2, 1f))
            }
        })
        row(*Mode.entries.map { m -> m.title to { mode = m } }.toTypedArray())
        row("افزودن لایه" to { worker.execute { last?.let(fx::capture) }; mode = Mode.MERGE },
            "یکی شدن" to { worker.execute { fx.fuse = !fx.fuse } },
            "پاک کردن" to { worker.execute { fx.clear() } })
        row("چرخش دوربین" to { front = !front; startCamera() }, "ذخیره عکس" to { save() })
        panel.addView(SeekBar(this).apply {      // number of clones
            max = 5; progress = 3
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, user: Boolean) { fx.count = v + 1 }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(Color.BLACK)
            addView(screen, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(panel)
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
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(worker, ::process)
            provider.unbindAll()
            provider.bindToLifecycle(this, if (front) CameraSelector.DEFAULT_FRONT_CAMERA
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
        val keep = BooleanArray(px.size)
        body.segmentationMasks().ifPresent { masks ->
            masks.forEach { mask ->
                val buf = ByteBufferExtractor.extract(mask).order(ByteOrder.nativeOrder()).asFloatBuffer()
                for (i in px.indices) if (buf.get(i) > .5f) keep[i] = true
                mask.close()
            }
        }
        for (i in px.indices) if (!keep[i]) px[i] = 0
        val cut = Bitmap.createBitmap(px, frame.width, frame.height, Bitmap.Config.ARGB_8888)

        // faces, matched to each body by nose position
        var faces = emptyList<Map<String, Float>>()
        if (mode == Mode.AVATAR || mode == Mode.BEHIND) {
            val r = face.detectForVideo(image, time)
            val shapes = r.faceBlendshapes().orElse(emptyList())
            faces = body.landmarks().map { p ->
                val near = r.faceLandmarks().indices.minByOrNull { i ->
                    val n = r.faceLandmarks()[i][1]; hypot(n.x() - p[0].x(), n.y() - p[0].y())
                }
                near?.let { i -> shapes.getOrNull(i)?.associate { c -> c.categoryName() to c.score() } }
                    ?: emptyMap()
            }
        }
        val scene = Scene(frame, cut, body.landmarks(), faces)
        last = scene
        val out = fx.render(mode, scene)
        runOnUiThread { shown = out; screen.setImageBitmap(out) }
    }

    private fun save() {
        val bmp = shown ?: return
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "mirrorfx_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
        contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        toast("در گالری ذخیره شد")
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
    override fun onDestroy() { super.onDestroy(); worker.shutdown() }
}
