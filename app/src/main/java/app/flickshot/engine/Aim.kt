package app.flickshot.engine

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max

/**
 * The 1€ filter (Casiez, Roussel & Vogel, CHI 2012): smooths a lot when the value moves slowly
 * (no jitter while holding still) and little when it moves fast (no lag while sweeping).
 */
class OneEuroFilter(
    var minCutoff: Float = 1.2f,
    var beta: Float = 0.9f,
    var dCutoff: Float = 1.0f,
) {
    private var x = 0f
    private var dx = 0f
    private var lastMs = 0L
    private var started = false

    fun reset() {
        started = false
    }

    fun filter(value: Float, timeMs: Long): Float {
        if (!started) {
            started = true
            x = value
            dx = 0f
            lastMs = timeMs
            return value
        }
        val dt = ((timeMs - lastMs) / 1000f).coerceIn(1e-3f, 0.5f)
        lastMs = timeMs
        val rawDx = (value - x) / dt
        dx += alpha(dCutoff, dt) * (rawDx - dx)
        val cutoff = minCutoff + beta * abs(dx)
        x += alpha(cutoff, dt) * (value - x)
        return x
    }

    private fun alpha(cutoff: Float, dt: Float): Float {
        val tau = 1f / (2f * PI.toFloat() * cutoff)
        return 1f / (1f + tau / dt)
    }
}

enum class AimSource { THUMB, INDEX_TIP, PALM }

/**
 * How the camera image sits on the screen: it fills the screen (centre crop, no stretching)
 * and is magnified by [zoom] around the centre. The camera background is drawn through it and
 * the crosshair goes through it too, so the crosshair sits on the thumb as seen on screen.
 *
 * Image coordinates are 0..1 of the upright camera image ([imageAspect] = its width / height);
 * screen coordinates are 0..1 of the screen ([screenAspect] = its width / height).
 */
class ScreenMapping(val imageAspect: Float, val screenAspect: Float, val zoom: Float) {
    /** Screen heights per image height. */
    private val scale = zoom * max(1f, screenAspect / imageAspect)
    private val kx = imageAspect * scale / screenAspect

    fun toScreenX(u: Float) = 0.5f + (u - 0.5f) * kx
    fun toScreenY(v: Float) = 0.5f + (v - 0.5f) * scale
    fun toImageX(sx: Float) = 0.5f + (sx - 0.5f) / kx
    fun toImageY(sy: Float) = 0.5f + (sy - 0.5f) / scale

    /** The part of the image the screen shows: left, top, right, bottom (0..1 of the image). */
    fun visible(): FloatArray = floatArrayOf(toImageX(0f), toImageY(0f), toImageX(1f), toImageY(1f))
}

/** Tuning of [HandTracker]'s aim. */
class AimConfig(
    var source: AimSource = AimSource.THUMB,
    /**
     * Magnification of the camera image on the screen. More zoom = less hand travel, but too
     * little and the hand leaves the camera's view when the thumb aims at the bottom of the
     * screen (see AimTest for the floor).
     */
    var zoom: Float = DEFAULT_ZOOM,
    /** Width / height of the screen the game is drawn on (set by the UI). */
    var screenAspect: Float = 9f / 20f,
) {
    fun mapping(imageAspect: Float) = ScreenMapping(imageAspect, screenAspect, zoom)

    companion object {
        const val DEFAULT_ZOOM = 1.55f
        const val MIN_ZOOM = 1f
        const val MAX_ZOOM = 2.6f
    }
}

/** A shot to take, at screen coordinates 0..1. */
data class Shot(val x: Float, val y: Float, val strength: Float, val timeMs: Long)

/**
 * Turns camera frames into what the game needs: a smoothed crosshair position (0..1 of the
 * screen, on the thumb as the camera background shows it), whether a hand is visible, and
 * shots. A shot is aimed where the crosshair was when the flick started, not where the flick
 * (or the thumb letting go of the index) dragged it.
 */
class HandTracker(
    val flick: FlickConfig = FlickConfig(),
    val aim: AimConfig = AimConfig(),
) {
    val detector = FlickDetector(flick)
    // Both axes are filtered in screen widths, so a thumb moving at the same speed gets the same
    // smoothing whichever way it goes. Tuned to keep up with the thumb on the camera image
    // (AimTest: under 5 % of the screen width behind at 1 screen per second, either way).
    private val fx = OneEuroFilter(minCutoff = MIN_CUTOFF, beta = BETA, dCutoff = D_CUTOFF)
    private val fy = OneEuroFilter(minCutoff = MIN_CUTOFF, beta = BETA, dCutoff = D_CUTOFF)

    private val historyT = LongArray(HISTORY)
    private val historyX = FloatArray(HISTORY)
    private val historyY = FloatArray(HISTORY)
    private var historyCount = 0
    private var historyHead = 0

    var aimX = 0.5f
        private set
    var aimY = 0.5f
        private set
    var handVisible = false
        private set
    var lastSeenMs = Long.MIN_VALUE / 2
        private set
    var lastFrame: HandFrame? = null
        private set

    /** Feed one camera frame (null = no hand in it). Returns a shot when the frame completes a flick. */
    fun update(timeMs: Long, frame: HandFrame?): Shot? {
        lastFrame = frame
        val hit = detector.update(timeMs, frame)
        if (frame == null) {
            if (timeMs - lastSeenMs > flick.maxGapMs) {
                handVisible = false
                fx.reset()
                fy.reset()
                historyCount = 0
            }
            return null
        }
        handVisible = true
        lastSeenMs = timeMs

        val (rawX, rawY) = when (aim.source) {
            AimSource.THUMB -> frame.x[Lm.THUMB_TIP] to frame.y[Lm.THUMB_TIP]
            AimSource.INDEX_TIP -> frame.x[Lm.INDEX_TIP] to frame.y[Lm.INDEX_TIP]
            AimSource.PALM -> frame.palmX() to frame.palmY()
        }
        val map = aim.mapping(frame.aspect)
        val sx = map.toScreenX(rawX).coerceIn(0f, 1f)
        val sy = map.toScreenY(rawY).coerceIn(0f, 1f)
        val heightInWidths = 1f / aim.screenAspect
        aimX = fx.filter(sx, timeMs).coerceIn(0f, 1f)
        aimY = (fy.filter(sy * heightInWidths, timeMs) / heightInWidths).coerceIn(0f, 1f)
        record(timeMs, aimX, aimY)

        hit ?: return null
        val (ax, ay) = aimAt(hit.onsetMs)
        return Shot(ax, ay, hit.strength, timeMs)
    }

    /** Where the crosshair was at [timeMs] (the newest position not after it). */
    fun aimAt(timeMs: Long): Pair<Float, Float> {
        var bestX = aimX
        var bestY = aimY
        // Walk from newest to oldest; stop at the first sample not after timeMs.
        for (i in 0 until historyCount) {
            val idx = (historyHead - 1 - i + HISTORY) % HISTORY
            bestX = historyX[idx]
            bestY = historyY[idx]
            if (historyT[idx] <= timeMs) break
        }
        return bestX to bestY
    }

    private fun record(t: Long, x: Float, y: Float) {
        historyT[historyHead] = t
        historyX[historyHead] = x
        historyY[historyHead] = y
        historyHead = (historyHead + 1) % HISTORY
        if (historyCount < HISTORY) historyCount++
    }

    private companion object {
        const val HISTORY = 64
        const val MIN_CUTOFF = 1.2f
        const val BETA = 8f
        const val D_CUTOFF = 2f
    }
}
