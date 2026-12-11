package app.flickshot.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.flickshot.engine.Enemy
import app.flickshot.engine.Game
import app.flickshot.engine.Kind
import app.flickshot.engine.Phase
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** What the crosshair looks like this frame. */
class AimView(val x: Float, val y: Float, val visible: Boolean, val active: Boolean)

/** Pre-parsed dot sprites: (col, row, isCore) relative to the centre, in dot pitches. */
private class Sprite(kind: Kind) {
    val cols = kind.sprite.maxOf { it.length }
    val rows = kind.sprite.size
    val dots: List<Triple<Float, Float, Boolean>> = buildList {
        kind.sprite.forEachIndexed { r, line ->
            line.forEachIndexed { c, ch ->
                if (ch != '.') add(Triple(c - (cols - 1) / 2f, r - (rows - 1) / 2f, ch == 'o'))
            }
        }
    }
}

private val sprites = Kind.entries.associateWith { Sprite(it) }
private val shakeRng = Random(3)

/**
 * Draws the game. World units are scaled so [Game.W] fills the width; the game's height is
 * set from the canvas so the world matches the screen's shape.
 */
fun DrawScope.drawGame(game: Game, aim: AimView, text: TextMeasurer, timeS: Float) {
    val s = size.width / Game.W
    game.resize(size.height / s)

    drawRect(C.Black)
    if (game.hurt > 0f) drawRect(C.Red.copy(alpha = 0.28f * game.hurt))

    val shake = game.shake
    val ox = if (shake > 0f) (shakeRng.nextFloat() * 2 - 1) * shake * s else 0f
    val oy = if (shake > 0f) (shakeRng.nextFloat() * 2 - 1) * shake * s else 0f

    translate(ox, oy) {
        withTransform({ scale(s, s, Offset.Zero) }) {
            // Stars scrolling down: the parallax that makes the field move.
            for (st in game.stars) {
                val a = 0.18f + 0.22f * st.layer
                drawCircle(C.White.copy(alpha = a), radius = 1.6f + st.layer * 1.1f, center = Offset(st.x, st.y))
            }

            // Base line: a row of dots the enemies must not cross.
            val baseColor = if (game.hurt > 0f) C.Red else C.Faint
            var bx = 12f
            while (bx < Game.W) {
                drawCircle(baseColor, radius = 3.2f, center = Offset(bx, game.baseY))
                bx += 26f
            }

            // Aim assist: brackets on the enemy a shot would hit now.
            val locked = if (aim.visible && game.phase == Phase.PLAYING) game.assistTarget(aim.x, aim.y) else null

            for (e in game.enemies) drawEnemy(e, timeS, e === locked)

            for (t in game.tracers) {
                val k = 1f - t.age / Game.TRACER_LIFE
                drawLine(
                    C.White.copy(alpha = k),
                    Offset(t.x0, t.y0), Offset(t.x1, t.y1),
                    strokeWidth = 3f + 7f * k, cap = StrokeCap.Round,
                )
                drawCircle(
                    (if (t.hit) C.Red else C.White).copy(alpha = k),
                    radius = 14f + 40f * (1f - k), center = Offset(t.x1, t.y1),
                    style = Stroke(width = 5f),
                )
            }

            for (p in game.particles) {
                val k = 1f - p.age / p.life
                drawCircle((if (p.red) C.Red else C.White).copy(alpha = k), radius = p.size * (0.5f + 0.5f * k), center = Offset(p.x, p.y))
            }

            for (p in game.popups) {
                val k = 1f - p.age / 0.9f
                val style = TextStyle(
                    fontFamily = Fonts.Dot, fontWeight = FontWeight.Black,
                    fontSize = (36f).sp, color = (if (p.red) C.Red else C.White).copy(alpha = k),
                )
                val layout = text.measure(p.text, style)
                // Text is measured in pixels: undo the world scale for it.
                withTransform({ scale(1f / s, 1f / s, Offset(p.x, p.y)) }) {
                    drawText(layout, topLeft = Offset(p.x - layout.size.width / 2f, p.y - layout.size.height / 2f))
                }
            }

            drawCannon(game, aim)
            if (game.phase == Phase.PLAYING || game.phase == Phase.PAUSED) drawCrosshair(aim, locked != null)
        }
    }
}

private fun DrawScope.drawEnemy(e: Enemy, timeS: Float, locked: Boolean) {
    val sp = sprites.getValue(e.kind)
    val pitch = 2f * e.r / max(sp.cols, sp.rows)
    val pulse = 1f + 0.06f * sin(timeS * 6f + e.swayPhase)
    val dot = pitch * 0.36f * pulse
    val flash = e.flash > 0f
    for ((cx, cy, core) in sp.dots) {
        val color = when {
            flash -> C.Red
            core -> C.Red
            else -> C.White
        }
        drawCircle(color, radius = dot, center = Offset(e.x + cx * pitch, e.y + cy * pitch))
    }
    // Damage: the brute loses brightness as it loses hit points.
    if (e.hp < e.kind.hp) {
        drawCircle(C.Black.copy(alpha = 0.35f * (1f - e.hp.toFloat() / e.kind.hp)), radius = e.r, center = Offset(e.x, e.y))
    }
    if (locked) {
        val r = e.r + 18f
        val l = r * 0.45f
        val w = 5f
        for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
            val cx = e.x + sx * r
            val cy = e.y + sy * r
            drawLine(C.Red, Offset(cx, cy), Offset(cx - sx * l, cy), strokeWidth = w, cap = StrokeCap.Round)
            drawLine(C.Red, Offset(cx, cy), Offset(cx, cy - sy * l), strokeWidth = w, cap = StrokeCap.Round)
        }
    }
}

private fun DrawScope.drawCannon(game: Game, aim: AimView) {
    val cx = game.cannonX
    val cy = game.cannonY
    val angle = atan2(aim.y - cy, aim.x - cx).let { if (it > -0.15f) -0.15f else it }.coerceAtLeast(-Math.PI.toFloat() + 0.15f)
    val len = 70f
    // Barrel: a row of dots towards the aim.
    for (i in 0..5) {
        val d = 18f + i * (len / 5f)
        drawCircle(C.White, radius = 7f, center = Offset(cx + cos(angle) * d, cy + sin(angle) * d))
    }
    // Turret: a half ring of dots.
    for (i in 0..8) {
        val a = Math.PI.toFloat() + i * (Math.PI.toFloat() / 8f)
        drawCircle(C.White, radius = 6f, center = Offset(cx + cos(a) * 38f, cy + sin(a) * 38f))
    }
    drawCircle(C.Red, radius = 10f, center = Offset(cx, cy))
    if (game.muzzle > 0f) {
        val mx = cx + cos(angle) * (len + 26f)
        val my = cy + sin(angle) * (len + 26f)
        drawCircle(C.White.copy(alpha = game.muzzle), radius = 26f * game.muzzle + 8f, center = Offset(mx, my))
    }
}

private fun DrawScope.drawCrosshair(aim: AimView, locked: Boolean) {
    val alpha = if (aim.visible) 1f else 0.25f
    val color = (if (locked) C.Red else C.White).copy(alpha = alpha)
    val r = if (locked) 38f else 50f
    drawCircle(color, radius = r, center = Offset(aim.x, aim.y), style = Stroke(width = 5f))
    val gap = r + 8f
    val tick = 22f
    drawLine(color, Offset(aim.x - gap - tick, aim.y), Offset(aim.x - gap, aim.y), strokeWidth = 5f, cap = StrokeCap.Round)
    drawLine(color, Offset(aim.x + gap, aim.y), Offset(aim.x + gap + tick, aim.y), strokeWidth = 5f, cap = StrokeCap.Round)
    drawLine(color, Offset(aim.x, aim.y - gap - tick), Offset(aim.x, aim.y - gap), strokeWidth = 5f, cap = StrokeCap.Round)
    drawLine(color, Offset(aim.x, aim.y + gap), Offset(aim.x, aim.y + gap + tick), strokeWidth = 5f, cap = StrokeCap.Round)
    drawCircle(C.Red.copy(alpha = alpha), radius = 9f, center = Offset(aim.x, aim.y))
}

/** Lines between the 21 hand points, in a box of [box] at [origin] (points are 0..1 of the image). */
fun DrawScope.drawHand(xs: FloatArray, ys: FloatArray, origin: Offset, box: Size, bones: IntArray, color: Color) {
    fun p(i: Int) = Offset(origin.x + xs[i] * box.width, origin.y + ys[i] * box.height)
    var i = 0
    while (i < bones.size) {
        drawLine(color, p(bones[i]), p(bones[i + 1]), strokeWidth = 2.5f, cap = StrokeCap.Round)
        i += 2
    }
    for (k in xs.indices) {
        val tip = k == 8 || k == 12
        drawCircle(if (tip) C.Red else C.White, radius = if (tip) 4.5f else 3f, center = p(k))
    }
}
