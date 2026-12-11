package app.flickshot.engine

import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * A plausible 21-point open hand, fingers up, palm towards the camera, for feeding the
 * detector without a camera. Offsets are in image heights relative to the palm, at scale 1
 * (a hand ~40 cm from the front camera).
 *
 * [indexCurl] / [middleCurl] fold a finger at its three joints (0 = straight, 1 = folded into
 * the palm, as under the thumb before a pichenette). Palm to the camera, folding brings the
 * tip towards the camera and down towards the wrist; with [sideView] the hand is seen edge-on
 * and the finger folds in the image plane.
 */
class SyntheticHand(seed: Long = 1, private val noise: Float = 0f, private val depthNoise: Float = noise * 2f) {
    private val rng = Random(seed)

    var cx = 0.5f
    var cy = 0.55f
    var scale = 1f
    var indexCurl = 0f
    var middleCurl = 0f
    var sideView = false
    /** The other hand: the hand mirrored left-right (thumb on the other side). */
    var mirror = false
    /** Moves the thumb tip (and, half as much, the joint before it), in image heights. */
    var thumbDx = 0f
    var thumbDy = 0f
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
        val pts = Array(21) { floatArrayOf(base[it][0], base[it][1], 0f) }
        fold(pts, 5, indexCurl)
        fold(pts, 9, middleCurl)
        pts[4][0] += thumbDx; pts[4][1] += thumbDy
        pts[3][0] += thumbDx / 2; pts[3][1] += thumbDy / 2
        if (mirror) for (p in pts) p[0] = -p[0]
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
            // MediaPipe's z is relative to the wrist, in units of image width.
            z[i] = pts[i][2] * scale / aspect + gauss(depthNoise)
        }
        return HandFrame(timeMs, x, y, z, aspect)
    }

    /** Moves the hand so its thumb tip lands at ([u], [v]) of the image (before noise). */
    fun putThumbAt(u: Float, v: Float) {
        cx = 0.5f; cy = 0.5f
        val f = SyntheticHand(0, 0f).also {
            it.cx = cx; it.cy = cy
            it.scale = scale; it.mirror = mirror; it.tilt = tilt; it.sideView = sideView
            it.indexCurl = indexCurl; it.middleCurl = middleCurl; it.thumbDx = thumbDx; it.thumbDy = thumbDy
        }.frame(0)
        cx += u - f.x[Lm.THUMB_TIP]
        cy += v - f.y[Lm.THUMB_TIP]
    }

    /**
     * Rebuilds the finger after [mcp] as a chain of three segments whose joints flex by
     * [amount] × (85°, 100°, 70°): towards the camera (-z), or sideways when [sideView].
     */
    private fun fold(pts: Array<FloatArray>, mcp: Int, amount: Float) {
        if (amount == 0f) return
        val flex = floatArrayOf(1.48f, 1.75f, 1.22f)
        var px = pts[mcp][0]
        var py = pts[mcp][1]
        var pz = 0f
        var angle = 0f
        for (j in 0 until 3) {
            val a = base[mcp + j]
            val b = base[mcp + j + 1]
            val len = kotlin.math.hypot(b[0] - a[0], b[1] - a[1])
            angle += flex[j] * amount
            // Straight segment points up (-y); flexing turns it towards -z (or -x seen edge-on).
            val up = -cos(angle) * len
            val out = -sin(angle) * len
            px += if (sideView) out else (b[0] - a[0]) * cos(angle)
            py += up
            pz += if (sideView) 0f else out
            pts[mcp + j + 1] = floatArrayOf(px, py, pz)
        }
    }

    private fun gauss(sigma: Float = noise): Float {
        if (sigma == 0f) return 0f
        // Box-Muller
        val u = rng.nextDouble().coerceAtLeast(1e-9)
        val v = rng.nextDouble()
        return (kotlin.math.sqrt(-2.0 * kotlin.math.ln(u)) * cos(2 * Math.PI * v)).toFloat() * sigma
    }
}
