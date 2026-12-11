package app.flickshot.engine

import kotlin.math.max
import kotlin.math.sqrt

/** MediaPipe hand landmark indices (21 points per hand). */
object Lm {
    const val COUNT = 21
    const val WRIST = 0
    const val THUMB_TIP = 4
    const val INDEX_MCP = 5
    const val INDEX_TIP = 8
    const val MIDDLE_MCP = 9
    const val MIDDLE_TIP = 12
    const val RING_MCP = 13
    const val PINKY_MCP = 17

    /** Bones drawn by the debug overlay. */
    val BONES = intArrayOf(
        0, 1, 1, 2, 2, 3, 3, 4, // thumb
        0, 5, 5, 6, 6, 7, 7, 8, // index
        5, 9, 9, 10, 10, 11, 11, 12, // middle
        9, 13, 13, 14, 14, 15, 15, 16, // ring
        13, 17, 0, 17, 17, 18, 18, 19, 19, 20, // pinky + palm
    )
}

/**
 * One camera frame's hand, in the upright image as the player sees it (mirrored for the
 * front camera): x right and y down, both 0..1 of the image; z is MediaPipe's relative depth
 * (same scale as x, negative = closer to the camera than the wrist).
 *
 * [aspect] is the image's width / height, so distances can be measured in the same unit on
 * both axes (multiplying x and z by it gives units of image height).
 */
class HandFrame(
    val timeMs: Long,
    val x: FloatArray,
    val y: FloatArray,
    val z: FloatArray,
    val aspect: Float,
) {
    init {
        require(x.size == Lm.COUNT && y.size == Lm.COUNT && z.size == Lm.COUNT)
    }

    fun dist2d(a: Int, b: Int): Float {
        val dx = (x[a] - x[b]) * aspect
        val dy = y[a] - y[b]
        return sqrt(dx * dx + dy * dy)
    }

    /**
     * Size of the hand, in image heights, that doesn't change when the fingers bend: wrist to
     * the middle knuckle, or across the knuckles (scaled to the same length) when the hand
     * points at the camera and the first one gets foreshortened.
     */
    fun palmSize(): Float = max(dist2d(Lm.WRIST, Lm.MIDDLE_MCP), 1.4f * dist2d(Lm.INDEX_MCP, Lm.PINKY_MCP))

    /** Centre of the palm (wrist and the four knuckles), image coordinates 0..1. */
    fun palmX(): Float = (x[0] + x[5] + x[9] + x[13] + x[17]) / 5f
    fun palmY(): Float = (y[0] + y[5] + y[9] + y[13] + y[17]) / 5f
}
