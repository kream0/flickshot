package app.flickshot.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class AimTest {

    /** The owner's phone: 1080 × 2392 or so, portrait. */
    private val phone = 1080f / 2392f
    /** CameraX's 4:3 frames, upright in portrait. */
    private val camera = 3f / 4f

    @Test
    fun mappingRoundTripsAndNeverStretches() {
        val cases = listOf(
            Triple(camera, phone, 1.7f), // tall screen: the image fills the height
            Triple(camera, 1f, 1.2f), // square screen: the image fills the width
            Triple(4f / 3f, phone, 1f), // landscape image on a tall screen
        )
        for ((img, scr, zoom) in cases) {
            val m = ScreenMapping(img, scr, zoom)
            assertEquals(0.5f, m.toScreenX(0.5f), 1e-5f)
            assertEquals(0.5f, m.toScreenY(0.5f), 1e-5f)
            for (u in listOf(0.1f, 0.37f, 0.9f)) {
                assertEquals(u, m.toImageX(m.toScreenX(u)), 1e-5f)
                assertEquals(u, m.toImageY(m.toScreenY(u)), 1e-5f)
            }
            // The visible part maps exactly onto the screen.
            val (l, t, r, b) = m.visible().toList()
            assertEquals(0f, m.toScreenX(l), 1e-5f)
            assertEquals(1f, m.toScreenX(r), 1e-5f)
            assertEquals(0f, m.toScreenY(t), 1e-5f)
            assertEquals(1f, m.toScreenY(b), 1e-5f)
            // It fills the screen: at zoom 1 one side of the image is exactly on screen, the other is cropped.
            if (zoom == 1f) assertTrue(abs(r - l - 1f) < 1e-5f || abs(b - t - 1f) < 1e-5f)
            assertTrue(l >= -1e-5f && r <= 1f + 1e-5f && t >= -1e-5f && b <= 1f + 1e-5f || zoom < 1f)
            // Same scale on both axes: a step of d image heights is the same number of screen pixels either way.
            val d = 0.05f
            val dxPx = (m.toScreenX(0.5f + d / img) - m.toScreenX(0.5f)) * scr // in screen heights
            val dyPx = m.toScreenY(0.5f + d) - m.toScreenY(0.5f)
            assertEquals(dxPx, dyPx, 1e-5f)
        }
    }

    /**
     * All 21 points inside the image (with a small border) for a thumb at each corner of the
     * playfield: where enemies can be (they spawn at least ~6 % from the sides) down to the
     * base line they must not cross (~92 % down), and near the top where they come in.
     */
    private fun handFitsAtEveryCorner(zoom: Float, scale: Float, border: Float = 0.02f): Boolean {
        val m = ScreenMapping(camera, phone, zoom)
        val corners = listOf(0.06f to 0.05f, 0.94f to 0.05f, 0.06f to 0.92f, 0.94f to 0.92f)
        for (mirror in listOf(false, true)) for ((sx, sy) in corners) {
            val hand = SyntheticHand(0, 0f).also { it.scale = scale; it.mirror = mirror }
            hand.putThumbAt(m.toImageX(sx), m.toImageY(sy))
            val f = hand.frame(0)
            for (i in 0 until Lm.COUNT) {
                if (f.x[i] !in border..1f - border || f.y[i] !in border..1f - border) return false
            }
        }
        return true
    }

    @Test
    fun defaultZoomKeepsTheHandInViewAtTheScreenEdges() {
        // The thumb aiming at a corner of the screen must not take the rest of the hand out of
        // the camera's view (tracking would drop exactly where the enemies get through).
        // Scale 1 is a hand ~55 cm from the camera, 1.25 about 45 cm, 1.45 about 38 cm.
        fun floor(scale: Float): Float {
            var z = AimConfig.MIN_ZOOM
            while (z < 4f && !handFitsAtEveryCorner(z, scale)) z += 0.05f
            return z
        }
        val far = floor(1f)
        val near = floor(1.25f)
        val close = floor(1.45f)
        println("Zoom floor: %.2f (hand at ~55 cm), %.2f (~45 cm), %.2f (~38 cm); default %.2f".format(far, near, close, AimConfig.DEFAULT_ZOOM))
        assertTrue("default ${AimConfig.DEFAULT_ZOOM} < floor $close", AimConfig.DEFAULT_ZOOM >= close - 1e-3f)
        assertTrue(close <= AimConfig.MAX_ZOOM)
    }

    @Test
    fun crosshairSitsOnTheThumbAsShownOnScreen() {
        val aim = AimConfig(source = AimSource.THUMB, zoom = 1.8f, screenAspect = phone)
        val tracker = HandTracker(FlickConfig(), aim)
        val hand = SyntheticHand(1, 0f)
        val m = aim.mapping(hand.aspect)
        for ((u, v) in listOf(0.45f to 0.4f, 0.6f to 0.62f)) {
            hand.putThumbAt(u, v)
            var t = 0L
            repeat(40) { tracker.update(t, hand.frame(t)); t += 33 }
            assertEquals(m.toScreenX(u), tracker.aimX, 0.01f)
            assertEquals(m.toScreenY(v), tracker.aimY, 0.01f)
        }
    }

    /** Worst distance (in screen widths) between the crosshair and the thumb on screen during a sweep. */
    private fun sweepTrail(vertical: Boolean, screensPerSecond: Float, fps: Int = 30): Float {
        val aim = AimConfig(source = AimSource.THUMB, screenAspect = phone)
        val tracker = HandTracker(FlickConfig(), aim)
        val hand = SyntheticHand(7, 0.001f)
        val m = aim.mapping(hand.aspect)
        var worst = 0f
        var t = 0.0
        while (t <= 2500) {
            val ms = t.toLong()
            val p = if (ms < 300) 0f else min(screensPerSecond * (ms - 300) / 1000f, 0.8f)
            val sx = if (vertical) 0.5f else 0.1f + p
            val sy = if (vertical) 0.1f + p else 0.5f
            hand.putThumbAt(m.toImageX(sx), m.toImageY(sy))
            tracker.update(ms, hand.frame(ms))
            if (ms > 300 && p < 0.8f) {
                worst = max(worst, hypot(tracker.aimX - sx, (tracker.aimY - sy) / phone))
            }
            t += 1000.0 / fps
        }
        return worst
    }

    @Test
    fun crosshairKeepsUpWithASweepingThumb() {
        // The crosshair is drawn over the camera image: when the thumb sweeps across the screen
        // it must stay on it (within the ring, 5 % of the screen width) instead of trailing.
        for (vertical in listOf(false, true)) for (speed in listOf(0.5f, 1f)) for (fps in listOf(30, 60)) {
            val trail = sweepTrail(vertical, speed, fps)
            println("Trail ${if (vertical) "down  " else "across"} %.1f screen/s %d fps: %.3f width".format(speed, fps, trail))
            assertTrue("trail $trail", trail < 0.05f)
        }
    }

    @Test
    fun crosshairHoldsStillOnAStillThumb() {
        // Landmark jitter (~0.002 of the image, magnified by the zoom) must not shake the crosshair.
        val aim = AimConfig(source = AimSource.THUMB, screenAspect = phone)
        val tracker = HandTracker(FlickConfig(), aim)
        val hand = SyntheticHand(9, 0.002f)
        hand.putThumbAt(0.5f, 0.45f)
        val xs = ArrayList<Float>()
        val ys = ArrayList<Float>()
        var t = 0L
        while (t < 4000) {
            tracker.update(t, hand.frame(t))
            if (t > 500) {
                xs += tracker.aimX
                ys += tracker.aimY / phone
            }
            t += 33
        }
        fun sd(v: List<Float>): Float {
            val mean = v.average()
            return sqrt(v.sumOf { (it - mean) * (it - mean) } / v.size).toFloat()
        }
        println("Still thumb: crosshair jitter %.4f × %.4f width".format(sd(xs), sd(ys)))
        assertTrue(sd(xs) < 0.006f && sd(ys) < 0.006f)
    }

    @Test
    fun thumbLettingGoOfTheIndexDoesNotMoveTheShot() {
        // Pichenette with the thumb aiming: the thumb holds the index during the wind-up and
        // springs when it lets go. The shot lands where the thumb was just before the snap.
        val hand = SyntheticHand(5, 0.001f)
        val tracker = HandTracker(FlickConfig(), AimConfig(source = AimSource.THUMB, screenAspect = phone))
        val shots = ArrayList<Shot>()
        var beforeSnap = 0f to 0f
        var t = 0L
        while (t <= 1500) {
            hand.indexCurl = when {
                t < 300 -> 0f
                t < 550 -> (t - 300) / 250f
                t < 900 -> 1f
                t < 960 -> 1f - (t - 900) / 60f
                else -> 0f
            }
            // Pressing on the folded index, then springing up and out when it lets go.
            hand.thumbDx = when {
                t < 550 -> 0.012f * (t - 300).coerceAtLeast(0) / 250f
                t < 900 -> 0.012f
                t < 960 -> 0.012f - 0.05f * (t - 900) / 60f
                else -> -0.038f
            }
            hand.thumbDy = if (t < 900) 0f else -0.04f * ((t - 900).coerceAtMost(60)) / 60f
            tracker.update(t, hand.frame(t))?.let { shots += it }
            if (t in 840..899) beforeSnap = tracker.aimX to tracker.aimY
            t += 33
        }
        assertEquals(1, shots.size)
        val after = tracker.aimX to tracker.aimY
        assertTrue("the thumb did move: ${abs(after.second - beforeSnap.second)}", abs(after.second - beforeSnap.second) > 0.04f)
        assertEquals(beforeSnap.first, shots[0].x, 0.02f)
        assertEquals(beforeSnap.second, shots[0].y, 0.02f)
    }
}
