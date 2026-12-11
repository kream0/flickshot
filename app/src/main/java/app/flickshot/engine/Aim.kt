package app.flickshot.engine

import kotlin.math.PI
import kotlin.math.abs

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

enum class AimSource { PALM, INDEX_TIP }

/** Tuning of [HandTracker]'s aim. */
class AimConfig(
    var source: AimSource = AimSource.PALM,
    /**
     * Part of the camera image (on each side) that's out of reach: the middle of the image is
     * stretched to the whole screen, so the hand doesn't have to go to the edge of the frame
     * (where it would leave it). 0 = 1:1, 0.25 = the middle half covers the screen.
     */
    var margin: Float = 0.2f,
)

/** A shot to take, at screen coordinates 0..1. */
data class Shot(val x: Float, val y: Float, val strength: Float, val timeMs: Long)

/**
 * Turns camera frames into what the game needs: a smoothed crosshair position (0..1 of the
 * screen), whether a hand is visible, and shots. A shot is aimed where the crosshair was when
 * the flick started, not where the flick dragged it.
 */
class HandTracker(
    val flick: FlickConfig = FlickConfig(),
    val aim: AimConfig = AimConfig(),
) {
    val detector = FlickDetector(flick)
    private val fx = OneEuroFilter()
    private val fy = OneEuroFilter()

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
            AimSource.PALM -> frame.palmX() to frame.palmY()
            AimSource.INDEX_TIP -> frame.x[Lm.INDEX_TIP] to frame.y[Lm.INDEX_TIP]
        }
        val gain = 1f / (1f - 2f * aim.margin.coerceIn(0f, 0.4f))
        val sx = ((rawX - 0.5f) * gain + 0.5f).coerceIn(0f, 1f)
        val sy = ((rawY - 0.5f) * gain + 0.5f).coerceIn(0f, 1f)
        aimX = fx.filter(sx, timeMs)
        aimY = fy.filter(sy, timeMs)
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
    }
}
