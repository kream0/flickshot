package app.flickshot.engine

import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * A plausible 21-point open hand, fingers up, for feeding the detector without a camera.
 * Offsets are in image heights relative to the palm, at scale 1 (a hand ~40 cm from the
 * front camera). [indexCurl] bends the index finger towards the palm (0 = straight, ~1.7 =
 * folded under the thumb, ready for a pichenette).
 */
class SyntheticHand(seed: Long = 1, private val noise: Float = 0f) {
    private val rng = Random(seed)

    var cx = 0.5f
    var cy = 0.55f
    var scale = 1f
    var indexCurl = 0f
    var middleCurl = 0f
    /** Rotation of the whole hand in the image plane around the wrist (radians). */
    var tilt = 0f
    val aspect = 0.75f

    private val base = arrayOf(
        floatArrayOf(0f, 0.10f), // 0 wrist
        floatArrayOf(-0.04f, 0.08f), floatArrayOf(-0.07f, 0.05f), floatArrayOf(-0.09f, 0.02f), floatArrayOf(-0.10f, -0.01f),
        floatArrayOf(-0.035f, -0.02f), floatArrayOf(-0.04f, -0.06f), floatArrayOf(-0.042f, -0.09f), floatArrayOf(-0.044f, -0.12f),
        floatArrayOf(-0.01f, -0.025f), floatArrayOf(-0.01f, -0.07f), floatArrayOf(-0.01f, -0.10f), floatArrayOf(-0.01f, -0.135f),
        floatArrayOf(0.015f, -0.02f), floatArrayOf(0.016f, -0.06f), floatArrayOf(0.017f, -0.09f), floatArrayOf(0.018f, -0.12f),
        floatArrayOf(0.04f, -0.01f), floatArrayOf(0.045f, -0.04f), floatArrayOf(0.048f, -0.065f), floatArrayOf(0.05f, -0.09f),
    )

    fun frame(timeMs: Long): HandFrame {
        val pts = Array(21) { base[it].copyOf() }
        curl(pts, 5, indexCurl)
        curl(pts, 9, middleCurl)
        val x = FloatArray(21)
        val y = FloatArray(21)
        val z = FloatArray(21)
        val wx = pts[0][0]
        val wy = pts[0][1]
        val c = cos(tilt)
        val s = sin(tilt)
        for (i in 0 until 21) {
            val dx = pts[i][0] - wx
            val dy = pts[i][1] - wy
            val rx = wx + dx * c - dy * s
            val ry = wy + dx * s + dy * c
            x[i] = cx + rx * scale / aspect + gauss() / aspect
            y[i] = cy + ry * scale + gauss()
            z[i] = gauss() * 2f
        }
        return HandFrame(timeMs, x, y, z, aspect)
    }

    /** Rotates the three joints after [mcp] around it, towards the palm. */
    private fun curl(pts: Array<FloatArray>, mcp: Int, angle: Float) {
        if (angle == 0f) return
        val ox = pts[mcp][0]
        val oy = pts[mcp][1]
        // Fingers point up (-y); curling turns them towards +y, folding over the thumb (-x).
        val c = cos(-angle)
        val s = sin(-angle)
        for (j in mcp + 1..mcp + 3) {
            val dx = pts[j][0] - ox
            val dy = pts[j][1] - oy
            pts[j][0] = ox + dx * c - dy * s
            pts[j][1] = oy + dx * s + dy * c
        }
    }

    private fun gauss(): Float {
        if (noise == 0f) return 0f
        // Box-Muller
        val u = rng.nextDouble().coerceAtLeast(1e-9)
        val v = rng.nextDouble()
        return (kotlin.math.sqrt(-2.0 * kotlin.math.ln(u)) * cos(2 * Math.PI * v)).toFloat() * noise
    }
}
