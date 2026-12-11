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
    /**
     * Speeds are measured against the newest frame at least this old (2 frames at 30 fps,
     * 3 at 60, 1 at 15): a single frame at low frame rates would let jitter through.
     */
    var minWindowMs: Long = 50,
    /** A tracking hole up to this long (motion blur mid-flick) is bridged; longer resets. */
    var maxGapMs: Long = 160,
    /** Frames to wait after the hand (re)appears: the first landmarks jump around. */
    var warmupFrames: Int = 3,
    /** Weight of MediaPipe's depth estimate (a flick towards the screen). It's much noisier than x/y. */
    var depthWeight: Float = 0.25f,
    /** A fast move opposite to the last shot within this time is the finger coming back. */
    var reboundMs: Long = 450,
    /** Faster than this is a tracking glitch (landmarks jumping), not a hand. */
    var maxPlausible: Float = 60f,
    /**
     * Ignore fingers folding in (the wind-up of a pichenette, the finger coming back). Off, any
     * fast finger move fires, including a trigger-pull curl or a hand snapping towards the screen.
     */
    var rejectFolds: Boolean = true,
    /**
     * A fingertip moving mostly towards the wrist is a finger folding (the wind-up of a
     * pichenette), not a flick: ignored when its inward speed is more than this part of its speed.
     */
    var foldRatio: Float = 0.6f,
    /**
     * A finger bending faster than this (rad/s, angle between its base and its end, in the
     * image) is folding, even when it looks like a sideways move (hand seen edge-on).
     */
    var foldBendRate: Float = 6f,
    /** The shot is aimed where the crosshair was when the flick started, at most this long ago. */
    var maxLookBackMs: Long = 150,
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
 * Detects a "flick": a quick snap of the index or middle finger outwards (a pichenette), or of
 * the whole hand from the wrist. It watches the fingertips relative to the wrist, scaled by the
 * size of the hand, so moving the hand around to aim (or towards / away from the camera)
 * doesn't count; only fingers moving fast relative to the palm do. Folding a finger in (the
 * wind-up before a pichenette, or the finger coming back) doesn't count either.
 *
 * One flick gives exactly one shot: after a shot, the hand must calm down (and a refractory
 * time pass) before the next, and the finger snapping back is ignored.
 */
class FlickDetector(val config: FlickConfig = FlickConfig()) {

    /** [rel]: both fingertips relative to the wrist; [bend]: both fingers' bend angles (NaN if unreadable). */
    private class Sample(val t: Long, val rel: FloatArray, val bend: FloatArray)

    private companion object {
        const val PEAK_HOLD_MS = 2500L
    }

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

    /** Highest speed of the last couple of seconds, held so it can be read off the meter. */
    var peak = 0f
        private set
    private var peakMs = 0L

    /** Speed of a finger folding in (ignored for firing), and its recent peak. */
    var foldSpeed = 0f
        private set
    var foldPeak = 0f
        private set
    private var foldPeakMs = 0L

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
        if (timeMs - peakMs > PEAK_HOLD_MS) peak = 0f
        if (timeMs - foldPeakMs > PEAK_HOLD_MS) foldPeak = 0f
        if (frame == null) {
            if (timeMs - lastSeenMs > config.maxGapMs) reset()
            speed = 0f
            foldSpeed = 0f
            return null
        }
        if (timeMs - lastSeenMs > config.maxGapMs) reset()
        lastSeenMs = timeMs

        val size = frame.palmSize()
        if (size < 1e-4f) return null
        palm = if (palm == 0f) size else palm + (size - palm) * 0.35f

        val rel = relativeTips(frame, palm)
        val bend = floatArrayOf(
            bendAngle(frame, Lm.INDEX_MCP, Lm.INDEX_MCP + 1, Lm.INDEX_TIP, palm),
            bendAngle(frame, Lm.MIDDLE_MCP, Lm.MIDDLE_MCP + 1, Lm.MIDDLE_TIP, palm),
        )
        samples.addLast(Sample(timeMs, rel, bend))
        while (samples.size > 2 && timeMs - samples.first().t > 400) samples.removeFirst()
        framesSinceAcquire++

        // Reference: the newest earlier frame at least minWindowMs old (bridging short gaps).
        var ref: Sample? = null
        for (i in samples.size - 2 downTo 0) {
            if (timeMs - samples[i].t >= config.minWindowMs) {
                ref = samples[i]
                break
            }
        }
        if (ref == null || timeMs - ref.t > config.maxGapMs) {
            speed = 0f
            foldSpeed = 0f
            return null
        }
        val dt = (timeMs - ref.t) / 1000f

        // The faster fingertip, among those not folding in.
        var best = 0f
        var bestDx = 0f
        var bestDy = 0f
        var folding = 0f
        for (f in 0 until 2) {
            val o = f * 3
            val dx = rel[o] - ref.rel[o]
            val dy = rel[o + 1] - ref.rel[o + 1]
            val dz = (rel[o + 2] - ref.rel[o + 2]) * config.depthWeight
            val v = sqrt(dx * dx + dy * dy + dz * dz) / dt
            val radial = (length(rel, o) - length(ref.rel, o)) / dt
            val bending = (bend[f] - ref.bend[f]) / dt // NaN (unreadable) compares false
            if (config.rejectFolds && (radial < -config.foldRatio * v || bending > config.foldBendRate)) {
                folding = maxOf(folding, v)
                continue
            }
            if (v > best) {
                best = v
                bestDx = dx
                bestDy = dy
            }
        }
        // The meter shows what can fire; folds are shown apart (they never fire).
        speed = best
        foldSpeed = folding
        if (best > peak) {
            peak = best
            peakMs = timeMs
        }
        if (folding > foldPeak) {
            foldPeak = folding
            foldPeakMs = timeMs
        }

        if (framesSinceAcquire <= config.warmupFrames) return null
        if (maxOf(best, folding) > config.maxPlausible) {
            // Landmarks jumped: don't fire, and wait for the hand to settle.
            sawQuiet = false
            onsetMs = null
            return null
        }

        val quietLevel = config.threshold * config.rearmRatio
        if (best < quietLevel) {
            // Still, or only folding a finger: that's the wind-up, the hand is ready.
            if (folding < config.threshold) sawQuiet = true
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

        val onset = maxOf(onsetMs ?: ref.t, timeMs - config.maxLookBackMs)
        val hit = FlickHit(timeMs, onset, best / config.threshold, dirX, dirY)
        lastFireMs = timeMs
        lastDirX = dirX
        lastDirY = dirY
        sawQuiet = false
        onsetMs = null
        return hit
    }

    private fun length(v: FloatArray, o: Int): Float {
        val z = v[o + 2] * config.depthWeight
        return sqrt(v[o] * v[o] + v[o + 1] * v[o + 1] + z * z)
    }

    /**
     * How bent a finger is: the angle between knuckle → middle joint and middle joint → tip, in
     * the image. NaN when a part is too short to read (finger pointing at the camera).
     */
    private fun bendAngle(f: HandFrame, mcp: Int, pip: Int, tip: Int, palm: Float): Float {
        val ax = (f.x[pip] - f.x[mcp]) * f.aspect
        val ay = f.y[pip] - f.y[mcp]
        val bx = (f.x[tip] - f.x[pip]) * f.aspect
        val by = f.y[tip] - f.y[pip]
        val la = sqrt(ax * ax + ay * ay)
        val lb = sqrt(bx * bx + by * by)
        if (la < 0.15f * palm || lb < 0.15f * palm) return Float.NaN
        val cos = ((ax * bx + ay * by) / (la * lb)).coerceIn(-1f, 1f)
        return kotlin.math.acos(cos)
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
