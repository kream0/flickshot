package app.flickshot.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.min

class FlickDetectorTest {

    private class Run(val shots: List<Shot>, val maxSpeed: Float, val tracker: HandTracker)

    /**
     * Plays [durationMs] of camera frames at [fps]. [pose] sets the hand for each time;
     * frames for which [visible] is false have no hand (tracking lost).
     */
    private fun run(
        durationMs: Long,
        fps: Int = 30,
        noise: Float = 0.002f,
        seed: Long = 7,
        aim: AimConfig = AimConfig(),
        visible: (Long) -> Boolean = { true },
        pose: SyntheticHand.(Long) -> Unit,
    ): Run {
        val hand = SyntheticHand(seed, noise)
        val tracker = HandTracker(FlickConfig(), aim)
        val shots = ArrayList<Shot>()
        var maxSpeed = 0f
        var t = 0.0
        val step = 1000.0 / fps
        while (t <= durationMs) {
            val ms = t.toLong()
            hand.pose(ms)
            val frame = if (visible(ms)) hand.frame(ms) else null
            tracker.update(ms, frame)?.let { shots += it }
            maxSpeed = maxOf(maxSpeed, tracker.detector.speed)
            t += step
        }
        return Run(shots, maxSpeed, tracker)
    }

    /** Index folded under the thumb, then snapped straight in [snapMs] starting at [at]. */
    private fun SyntheticHand.pichenette(t: Long, at: Long, snapMs: Long = 60) {
        indexCurl = when {
            t < at -> 1.6f
            t < at + snapMs -> 1.6f * (1f - (t - at).toFloat() / snapMs)
            else -> 0f
        }
    }

    @Test
    fun stillHandWithJitterNeverFires() {
        val r = run(6000, noise = 0.003f) { }
        assertEquals(0, r.shots.size)
    }

    @Test
    fun slowDriftAcrossTheFrameNeverFires() {
        val r = run(3000) { t -> cx = 0.2f + 0.6f * t / 3000f; cy = 0.4f + 0.2f * t / 3000f }
        assertEquals(0, r.shots.size)
    }

    @Test
    fun fastAimingSweepNeverFires() {
        // The whole hand jumps across half the image in 200 ms: aiming, not flicking.
        val r = run(1500) { t ->
            val k = ((t - 500).coerceIn(0, 200)) / 200f
            cx = 0.25f + 0.5f * k
        }
        assertEquals(0, r.shots.size)
    }

    @Test
    fun handComingCloserNeverFires() {
        val r = run(1500) { t -> scale = 1f + 0.6f * ((t - 400).coerceIn(0, 300)) / 300f }
        assertEquals(0, r.shots.size)
    }

    @Test
    fun slowlyCurlingAFingerNeverFires() {
        val r = run(3000) { t -> indexCurl = 1.6f * min(1f, t / 1500f) }
        assertEquals(0, r.shots.size)
    }

    @Test
    fun pichenetteFiresExactlyOnce() {
        val r = run(1500) { t -> pichenette(t, at = 700) }
        assertEquals("speed peak ${r.maxSpeed}", 1, r.shots.size)
        assertTrue(r.shots[0].timeMs in 700..900)
    }

    @Test
    fun pichenetteAt60fpsFiresExactlyOnce() {
        val r = run(1500, fps = 60) { t -> pichenette(t, at = 700) }
        assertEquals(1, r.shots.size)
    }

    @Test
    fun slowerSnapStillFires() {
        val r = run(1500) { t -> pichenette(t, at = 700, snapMs = 110) }
        assertEquals("speed peak ${r.maxSpeed}", 1, r.shots.size)
    }

    @Test
    fun flickAndQuickReboundFireOnce() {
        // Snap out in 60 ms, hold 80 ms, fold back in 70 ms (as fast as the flick).
        val r = run(1500) { t ->
            indexCurl = when {
                t < 600 -> 1.6f
                t < 660 -> 1.6f * (1f - (t - 600) / 60f)
                t < 740 -> 0f
                t < 810 -> 1.6f * ((t - 740) / 70f)
                else -> 1.6f
            }
        }
        assertEquals(1, r.shots.size)
    }

    @Test
    fun twoFlicksFireTwice() {
        val r = run(2500) { t ->
            indexCurl = when {
                t < 600 -> 1.6f
                t < 660 -> 1.6f * (1f - (t - 600) / 60f)
                t < 1100 -> 0f
                t < 1500 -> 1.6f * ((t - 1100) / 400f) // slowly fold again
                t < 1800 -> 1.6f
                t < 1860 -> 1.6f * (1f - (t - 1800) / 60f)
                else -> 0f
            }
        }
        assertEquals(2, r.shots.size)
    }

    @Test
    fun wristFlickFires() {
        // The whole hand snaps forward from the wrist (rotation in the image plane).
        val r = run(1500) { t -> tilt = -0.9f * ((t - 700).coerceIn(0, 70)) / 70f }
        assertEquals("speed peak ${r.maxSpeed}", 1, r.shots.size)
    }

    @Test
    fun trackingLostMidFlickStillFiresOnce() {
        // Motion blur: the two frames in the middle of the snap have no hand.
        val r = run(1500, visible = { it !in 700..770 }) { t -> pichenette(t, at = 690, snapMs = 80) }
        assertEquals(1, r.shots.size)
    }

    @Test
    fun handReappearingElsewhereDoesNotFire() {
        val r = run(3000, visible = { it !in 1000..2000 }) { t ->
            if (t > 1500) {
                cx = 0.3f; cy = 0.7f; indexCurl = 1.2f; tilt = 0.4f
            }
        }
        assertEquals(0, r.shots.size)
    }

    @Test
    fun shotIsAimedWhereTheCrosshairWasBeforeTheFlick() {
        // Aiming with the index tip, which the flick itself moves: the shot must land where the
        // crosshair rested before the snap, not where the snap dragged it.
        val aim = AimConfig(source = AimSource.INDEX_TIP, margin = 0.2f)
        var before: Pair<Float, Float>? = null
        val hand = SyntheticHand(3, 0.001f)
        val tracker = HandTracker(FlickConfig(), aim)
        val shots = ArrayList<Shot>()
        var t = 0.0
        while (t <= 1500) {
            val ms = t.toLong()
            hand.pichenette(ms, at = 700)
            tracker.update(ms, hand.frame(ms))?.let { shots += it }
            if (ms in 600..690) before = tracker.aimX to tracker.aimY
            t += 1000.0 / 30
        }
        assertEquals(1, shots.size)
        val (bx, by) = before!!
        val after = tracker.aimX to tracker.aimY
        // The flick moved the crosshair a lot...
        assertTrue("crosshair moved ${abs(after.second - by)}", abs(after.second - by) > 0.08f)
        // ...but the shot went where it was before.
        assertTrue("shot ${shots[0]} vs before ($bx, $by)", abs(shots[0].x - bx) < 0.03f && abs(shots[0].y - by) < 0.03f)
    }

    @Test
    fun aimFollowsThePalmAcrossTheScreen() {
        val r = run(2000) { t -> cx = if (t < 1000) 0.3f else 0.7f }
        // margin 0.2: 0.7 in the image -> (0.7 - 0.5) / 0.6 + 0.5 = 0.83 on screen (palm centre is a bit left of cx).
        assertTrue("aimX ${r.tracker.aimX}", r.tracker.aimX in 0.72f..0.86f)
    }

    @Test
    fun sensitivitySweep() {
        // Not an assertion: prints the speed peaks so thresholds can be tuned from the log.
        val cases = listOf(
            "jitter" to run(3000, noise = 0.004f) { }.maxSpeed,
            "drift" to run(3000) { t -> cx = 0.2f + 0.6f * t / 3000f }.maxSpeed,
            "sweep" to run(1500) { t -> cx = 0.25f + 0.5f * ((t - 500).coerceIn(0, 200)) / 200f }.maxSpeed,
            "curl 1.5s" to run(3000) { t -> indexCurl = 1.6f * min(1f, t / 1500f) }.maxSpeed,
            "snap 60ms" to run(1500) { t -> pichenette(t, 700) }.maxSpeed,
            "snap 110ms" to run(1500) { t -> pichenette(t, 700, 110) }.maxSpeed,
        )
        println("Speed peaks (palm lengths / s, threshold ${FlickConfig().threshold}):")
        cases.forEach { (name, v) -> println("  %-12s %6.1f".format(name, v)) }
    }
}
