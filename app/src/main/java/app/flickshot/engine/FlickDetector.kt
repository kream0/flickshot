package app.flickshot.engine

import kotlin.math.sqrt

/** Tuning of [FlickDetector]. Speeds are in palm lengths per second. */
class FlickConfig(
    /** Fingertip speed (relative to the wrist) that fires. Lower = more sensitive. */
    var threshold: Float = 7f,
    /** Below threshold × this the hand counts as still: re-arms after a shot, ends a burst. */
    var rearmRatio: Float = 0.4f,
    /** Minimum time between two shots. */
    var refractoryMs: Long = 200,
    /** Speeds are measured over about this long (2 frames at 30 fps, 4 at 60 fps). */
    var windowMs: Long = 70,
    /** A tracking hole up to this long (motion blur mid-flick) is bridged; longer resets. */
    var maxGapMs: Long = 160,
    /** Frames to wait after the hand (re)appears: the first landmarks jump around. */
    var warmupFrames: Int = 3,
    /** Weight of MediaPipe's depth estimate (a flick towards the screen). It's noisier than x/y. */
    var depthWeight: Float = 0.5f,
    /** A fast move opposite to the last shot within this time is the finger coming back. */
    var reboundMs: Long = 450,
    /** Faster than this is a tracking glitch (landmarks jumping), not a hand. */
    var maxPlausible: Float = 60f,
)

/** A detected flick. [onsetMs] is when the motion started: aim there, before the flick moved it. */
data class FlickHit(
    val timeMs: Long,
    val onsetMs: Long,
    val strength: Float,
    val dirX: Float,
    val dirY: Float,
)

/**
 * Detects a "flick": a quick snap of the index or middle finger (a pichenette), or of the whole
 * hand from the wrist. It watches the fingertips relative to the wrist, scaled by the size of
 * the hand, so moving the hand around to aim (or towards / away from the camera) doesn't count;
 * only fingers moving fast relative to the palm do.
 *
 * One flick gives exactly one shot: after a shot, the hand must calm down (and a refractory
 * time pass) before the next, and the finger snapping back is ignored.
 */
class FlickDetector(val config: FlickConfig = FlickConfig()) {

    private class Sample(val t: Long, val rel: FloatArray)

    private val samples = ArrayDeque<Sample>()
    private var lastSeenMs = Long.MIN_VALUE
    private var framesSinceAcquire = 0
    private var palm = 0f

    private var sawQuiet = true
    private var lastFireMs = Long.MIN_VALUE / 2
    private var lastDirX = 0f
    private var lastDirY = 0f
    private var onsetMs: Long? = null

    /** Last measured speed (palm lengths / s), for the debug meter. */
    var speed = 0f
        private set

    /** Highest speed seen recently (decays), for the debug meter. */
    var peak = 0f
        private set

    val armed: Boolean get() = sawQuiet

    fun reset() {
        samples.clear()
        framesSinceAcquire = 0
        palm = 0f
        speed = 0f
        onsetMs = null
        sawQuiet = true
    }

    /** Feed one camera frame: [frame] is null when no hand was found in it. */
    fun update(timeMs: Long, frame: HandFrame?): FlickHit? {
        peak *= 0.9f
        if (frame == null) {
            if (timeMs - lastSeenMs > config.maxGapMs) reset()
            speed = 0f
            return null
        }
        if (timeMs - lastSeenMs > config.maxGapMs) reset()
        lastSeenMs = timeMs

        val size = frame.palmSize()
        if (size < 1e-4f) return null
        palm = if (palm == 0f) size else palm + (size - palm) * 0.35f

        val rel = relativeTips(frame, palm)
        samples.addLast(Sample(timeMs, rel))
        while (samples.size > 2 && timeMs - samples.first().t > 400) samples.removeFirst()
        framesSinceAcquire++

        // Reference: the oldest frame within the window, or the previous one across a short gap.
        val ref = samples.firstOrNull { it !== samples.last() && timeMs - it.t <= config.windowMs }
            ?: samples.getOrNull(samples.size - 2)?.takeIf { timeMs - it.t <= config.maxGapMs }
            ?: return null.also { speed = 0f }
        val dt = (timeMs - ref.t) / 1000f
        if (dt <= 0f) return null

        // The faster of the two fingertips.
        var best = 0f
        var bestDx = 0f
        var bestDy = 0f
        for (f in 0 until 2) {
            val o = f * 3
            val dx = rel[o] - ref.rel[o]
            val dy = rel[o + 1] - ref.rel[o + 1]
            val dz = (rel[o + 2] - ref.rel[o + 2]) * config.depthWeight
            val v = sqrt(dx * dx + dy * dy + dz * dz) / dt
            if (v > best) {
                best = v
                bestDx = dx
                bestDy = dy
            }
        }
        speed = best
        if (best > peak) peak = best

        if (framesSinceAcquire <= config.warmupFrames) return null
        if (best > config.maxPlausible) {
            // Landmarks jumped: don't fire, and wait for the hand to settle.
            sawQuiet = false
            onsetMs = null
            return null
        }

        val quietLevel = config.threshold * config.rearmRatio
        if (best < quietLevel) {
            sawQuiet = true
            onsetMs = null
            return null
        }
        if (onsetMs == null) onsetMs = ref.t

        if (best < config.threshold || !sawQuiet || timeMs - lastFireMs < config.refractoryMs) return null

        val len = sqrt(bestDx * bestDx + bestDy * bestDy).coerceAtLeast(1e-6f)
        val dirX = bestDx / len
        val dirY = bestDy / len
        if (timeMs - lastFireMs < config.reboundMs && dirX * lastDirX + dirY * lastDirY < -0.2f) {
            // The finger coming back after the shot.
            sawQuiet = false
            return null
        }

        val hit = FlickHit(timeMs, onsetMs ?: ref.t, best / config.threshold, dirX, dirY)
        lastFireMs = timeMs
        lastDirX = dirX
        lastDirY = dirY
        sawQuiet = false
        onsetMs = null
        return hit
    }

    /** Index and middle fingertips relative to the wrist, in palm lengths: [ix, iy, iz, mx, my, mz]. */
    private fun relativeTips(f: HandFrame, palm: Float): FloatArray {
        val out = FloatArray(6)
        val tips = intArrayOf(Lm.INDEX_TIP, Lm.MIDDLE_TIP)
        for (i in tips.indices) {
            val t = tips[i]
            out[i * 3] = (f.x[t] - f.x[Lm.WRIST]) * f.aspect / palm
            out[i * 3 + 1] = (f.y[t] - f.y[Lm.WRIST]) / palm
            out[i * 3 + 2] = (f.z[t] - f.z[Lm.WRIST]) * f.aspect / palm
        }
        return out
    }
}
