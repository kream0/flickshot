package app.flickshot.hand

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import app.flickshot.engine.HandFrame
import app.flickshot.engine.HandTracker
import app.flickshot.engine.Lm
import app.flickshot.engine.Shot
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

/** What the debug overlay shows about the camera and the hand model. */
data class PipelineStats(
    val cameraFps: Float = 0f,
    val handFps: Float = 0f,
    val inferenceMs: Float = 0f,
    val delegate: String = "",
    val resolution: String = "",
    val fpsRange: String = "",
    val error: String? = null,
)

/**
 * Camera → MediaPipe Hand Landmarker → [HandTracker].
 *
 * CameraX delivers RGBA frames (about 800×600, the highest frame rate the camera offers) to
 * one background thread, which turns them upright (and mirrored for the front camera, so the
 * hand moves like in a mirror) and hands them to the landmarker in live-stream mode, on the GPU
 * when it can (falling back to the CPU). Its results go through the tracker, which produces the
 * crosshair and the shots the game reads. Each frame is kept until its result comes back, then
 * published with it as the background the game is drawn over.
 */
class HandPipeline(private val context: Context) {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "hand-pipeline").apply { priority = Thread.MAX_PRIORITY }
    }
    private val main = Handler(Looper.getMainLooper())

    /** Read and tuned by the UI; updated from MediaPipe's result thread under [lock]. */
    val tracker = HandTracker()
    private val lock = Any()
    private val shots = ArrayList<Shot>()

    /**
     * The camera frame whose landmarks the tracker holds now (upright, mirrored for the front
     * camera): drawn as the background, so the crosshair and the hand on screen line up.
     * Read it with the tracker, under [withTracker].
     */
    var shownFrame: Bitmap? = null
        private set
    /** Uptime (ms) of the last frame that had a hand in it. */
    @Volatile var lastHandUptime = 0L
        private set
    @Volatile var frameCounter = 0L
        private set

    private val _stats = MutableStateFlow(PipelineStats())
    val stats: StateFlow<PipelineStats> = _stats.asStateFlow()

    // Only touched on the pipeline thread.
    private var landmarker: HandLandmarker? = null
    private var delegateName = ""
    private var lastTs = 0L
    private var tsOffset = 0L
    private var front = true
    @Volatile private var wantGpu = true
    @Volatile private var rebuild = false
    @Volatile private var gpuFailed = false

    // Stats.
    private var camFrames = 0
    private var handResults = 0
    private var statsSince = SystemClock.uptimeMillis()
    @Volatile private var inferenceEma = 0f
    private val submitted = LongArray(8)
    private val submittedTs = LongArray(8)
    private val submittedBitmaps = arrayOfNulls<Bitmap>(8)
    private var submittedIdx = 0
    private var resolution = ""
    private var fpsRangeText = ""

    private var provider: ProcessCameraProvider? = null
    private var bindGeneration = 0

    /** Shots since the last call. */
    fun drainShots(): List<Shot> = synchronized(lock) {
        if (shots.isEmpty()) emptyList() else shots.toList().also { shots.clear() }
    }

    /** Runs [block] with the tracker locked (reading a consistent aim / frame). */
    fun <T> withTracker(block: (HandTracker) -> T): T = synchronized(lock) { block(tracker) }

    fun setGpu(gpu: Boolean) {
        if (gpu == wantGpu) return
        wantGpu = gpu
        gpuFailed = false
        rebuild = true
    }

    /**
     * (Re)binds the camera to [owner]'s lifecycle. [highFps] asks for the camera's fastest frame
     * rate (60 fps where it can, else a fixed 30): a flick lasts ~60 ms, so every frame counts.
     * If that leaves the camera silent, it rebinds at the default rate.
     */
    fun bind(owner: LifecycleOwner, frontCamera: Boolean, highFps: Boolean) {
        val gen = ++bindGeneration
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (gen != bindGeneration) return@addListener
            val p = runCatching { future.get() }.getOrElse {
                setError("Camera unavailable: ${it.message}")
                return@addListener
            }
            provider = p
            bindNow(p, owner, frontCamera, highFps, gen)
        }, ContextCompat.getMainExecutor(context))
    }

    fun unbind() {
        bindGeneration++
        provider?.unbindAll()
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bindNow(p: ProcessCameraProvider, owner: LifecycleOwner, frontCamera: Boolean, highFps: Boolean, gen: Int) {
        val wanted = if (frontCamera) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        val selector = when {
            runCatching { p.hasCamera(wanted) }.getOrDefault(false) -> wanted
            runCatching { p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) }.getOrDefault(false) -> CameraSelector.DEFAULT_FRONT_CAMERA
            runCatching { p.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) }.getOrDefault(false) -> CameraSelector.DEFAULT_BACK_CAMERA
            else -> {
                setError("No camera")
                return
            }
        }
        val isFront = selector == CameraSelector.DEFAULT_FRONT_CAMERA
        val info: CameraInfo? = runCatching { selector.filter(p.availableCameraInfos).firstOrNull() }.getOrNull()
        val range = if (highFps) info?.let { bestFpsRange(it) } else null

        val builder = ImageAnalysis.Builder()
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        // A bit more than the model needs, because the frame is also the full-screen background.
                        ResolutionStrategy(Size(800, 600), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                    )
                    .build()
            )
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
        if (range != null) {
            Camera2Interop.Extender(builder).setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
        }
        val analysis = builder.build()
        analysis.setAnalyzer(executor) { image -> analyze(image, isFront) }

        fpsRangeText = range?.let { "${it.lower}-${it.upper}" } ?: "auto"
        try {
            p.unbindAll()
            p.bindToLifecycle(owner, selector, analysis)
            setError(null)
        } catch (e: Exception) {
            Log.e(TAG, "bind failed", e)
            if (range != null) {
                bindNow(p, owner, frontCamera, highFps = false, gen = gen)
            } else {
                setError("Camera: ${e.message}")
            }
            return
        }

        // Some cameras accept a frame rate they then can't deliver: if nothing arrives, go back to the default.
        if (range != null) {
            val before = frameCounter
            main.postDelayed({
                if (gen == bindGeneration && frameCounter == before) {
                    Log.w(TAG, "no frames at $range fps, rebinding at the default rate")
                    bindNow(p, owner, frontCamera, highFps = false, gen = gen)
                }
            }, 3000)
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun bestFpsRange(info: CameraInfo): Range<Int>? {
        val ranges = runCatching {
            Camera2CameraInfo.from(info).getCameraCharacteristic(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        }.getOrNull() ?: return null
        // Fastest top rate first, then the highest floor: a fixed rate keeps frame timing steady
        // and exposures short (less blur). A variable range like 15-30 is left to the default.
        val best = ranges.maxWithOrNull(compareBy<Range<Int>>({ it.upper }, { it.lower })) ?: return null
        return best.takeIf { it.upper > 30 || it.lower >= 24 }
    }

    private fun analyze(image: ImageProxy, isFront: Boolean) {
        try {
            frameCounter++
            camFrames++
            val lm = ensureLandmarker()
            if (lm == null) {
                image.close()
                return
            }
            // MediaPipe needs increasing timestamps; keep the camera's own spacing (the flick
            // speeds depend on it) and only shift the clock if it ever goes backwards (camera switch).
            var ts = image.imageInfo.timestamp / 1_000_000L + tsOffset
            if (ts <= lastTs) {
                tsOffset += lastTs + 1 - ts
                ts = lastTs + 1
            }
            lastTs = ts
            val rotation = image.imageInfo.rotationDegrees
            // toBitmap() handles the row padding of RGBA buffers.
            val raw = image.use { it.toBitmap() }
            val matrix = Matrix().apply {
                postRotate(rotation.toFloat())
                if (isFront) postScale(-1f, 1f)
            }
            val upright = if (rotation == 0 && !isFront) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, false)
            resolution = "${upright.width}×${upright.height}"
            synchronized(submittedTs) {
                submitted[submittedIdx] = SystemClock.uptimeMillis()
                submittedTs[submittedIdx] = ts
                submittedBitmaps[submittedIdx] = upright
                submittedIdx = (submittedIdx + 1) % submitted.size
            }
            lm.detectAsync(BitmapImageBuilder(upright).build(), ts)
        } catch (e: Exception) {
            Log.w(TAG, "frame failed", e)
            runCatching { image.close() }
        }
        publishStats()
    }

    private fun ensureLandmarker(): HandLandmarker? {
        if (rebuild) {
            rebuild = false
            landmarker?.close()
            landmarker = null
        }
        landmarker?.let { return it }
        val gpu = wantGpu && !gpuFailed
        landmarker = create(if (gpu) Delegate.GPU else Delegate.CPU)
            ?: if (gpu) {
                gpuFailed = true
                create(Delegate.CPU)
            } else null
        return landmarker
    }

    private fun create(delegate: Delegate): HandLandmarker? = try {
        val base = BaseOptions.builder()
            .setModelAssetPath(MODEL)
            .setDelegate(delegate)
            .build()
        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(1)
            .setMinHandDetectionConfidence(0.5f)
            .setMinHandPresenceConfidence(0.4f)
            // Low, so a blurred hand mid-flick stays tracked instead of being searched for again.
            .setMinTrackingConfidence(0.3f)
            .setResultListener(this::onResult)
            .setErrorListener { e -> onError(e) }
            .build()
        HandLandmarker.createFromOptions(context, options).also {
            delegateName = if (delegate == Delegate.GPU) "GPU" else "CPU"
            setError(null)
        }
    } catch (e: Exception) {
        Log.e(TAG, "landmarker ($delegate) failed", e)
        if (delegate == Delegate.CPU) setError("Hand model: ${e.message}")
        null
    }

    private fun onError(e: RuntimeException) {
        Log.e(TAG, "landmarker error", e)
        if (delegateName == "GPU") {
            gpuFailed = true
            rebuild = true
        } else {
            setError("Hand model: ${e.message}")
        }
    }

    private fun onResult(result: HandLandmarkerResult, input: MPImage) {
        val ts = result.timestampMs()
        val now = SystemClock.uptimeMillis()
        var bitmap: Bitmap? = null
        synchronized(submittedTs) {
            for (i in submittedTs.indices) {
                if (submittedTs[i] == ts) {
                    val ms = (now - submitted[i]).toFloat()
                    inferenceEma = if (inferenceEma == 0f) ms else inferenceEma * 0.9f + ms * 0.1f
                    bitmap = submittedBitmaps[i]
                    submittedBitmaps[i] = null
                    break
                }
            }
        }
        handResults++
        val hands = result.landmarks()
        val frame = if (hands.isEmpty() || hands[0].size < Lm.COUNT) null else {
            val l = hands[0]
            val x = FloatArray(Lm.COUNT)
            val y = FloatArray(Lm.COUNT)
            val z = FloatArray(Lm.COUNT)
            for (k in 0 until Lm.COUNT) {
                x[k] = l[k].x()
                y[k] = l[k].y()
                z[k] = l[k].z()
            }
            HandFrame(ts, x, y, z, input.width.toFloat() / input.height)
        }
        synchronized(lock) {
            tracker.update(ts, frame)?.let { shots += it }
            // The frame and its landmarks are published together.
            if (bitmap != null) shownFrame = bitmap
        }
        if (frame != null) lastHandUptime = now
    }

    private fun publishStats() {
        val now = SystemClock.uptimeMillis()
        val span = now - statsSince
        if (span < 500) return
        val s = span / 1000f
        _stats.value = _stats.value.copy(
            cameraFps = camFrames / s,
            handFps = handResults / s,
            inferenceMs = inferenceEma,
            delegate = delegateName + if (gpuFailed && wantGpu) " (GPU ✕)" else "",
            resolution = resolution,
            fpsRange = fpsRangeText,
        )
        camFrames = 0
        handResults = 0
        statsSince = now
    }

    private fun setError(message: String?) {
        _stats.value = _stats.value.copy(error = message)
    }

    fun close() {
        unbind()
        executor.execute {
            landmarker?.close()
            landmarker = null
        }
        executor.shutdown()
    }

    private companion object {
        const val TAG = "HandPipeline"
        const val MODEL = "hand_landmarker.task"
    }
}
