package app.flickshot.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GameTest {

    private fun Game.tick(seconds: Float, dt: Float = 1f / 60f) {
        var t = 0f
        while (t < seconds) {
            update(dt)
            t += dt
        }
    }

    private fun started(seed: Long = 1): Game = Game(seed).apply {
        resize(2000f)
        tick(0.5f)
        fire(500f, 1000f)
        assertEquals(Phase.PLAYING, phase)
        drainEvents()
    }

    @Test
    fun flickStartsTheGame() {
        val g = Game(1)
        g.tick(0.5f)
        g.fire(0f, 0f)
        assertEquals(Phase.PLAYING, g.phase)
        assertTrue(g.drainEvents().contains(GameEvent.Started))
    }

    @Test
    fun enemiesScrollDownAndCostALifeAtTheBase() {
        val g = started()
        g.tick(3f)
        assertTrue("enemies spawned", g.enemies.isNotEmpty())
        val e = g.enemies.first()
        val y0 = e.y
        g.tick(0.5f)
        assertTrue("enemy moved down", e.y > y0)
        g.tick(20f)
        assertTrue("lives lost: ${g.lives}", g.lives < Game.MAX_LIVES)
    }

    @Test
    fun shotNearAnEnemySnapsOntoItAndKillsIt() {
        val g = started()
        g.tick(3f)
        val e = g.enemies.first { it.kind == Kind.DRONE }
        // Aim a bit off: the assist should still hit it.
        g.fire(e.x + e.r + 40f, e.y)
        assertTrue(e !in g.enemies)
        assertEquals(100, g.score)
        assertEquals(1, g.combo)
        val ev = g.drainEvents()
        assertTrue(ev.contains(GameEvent.Fired(hit = true)))
        assertTrue(ev.any { it is GameEvent.Killed })
    }

    @Test
    fun missResetsTheCombo() {
        val g = started()
        g.tick(3f)
        g.fire(g.enemies.first().x, g.enemies.first().y)
        assertEquals(1, g.combo)
        g.fire(500f, g.h - 300f) // nothing down there yet
        assertEquals(0, g.combo)
        assertEquals(2, g.shots)
        assertEquals(1, g.hits)
    }

    @Test
    fun handLostPausesAndFreezesTheAction() {
        val g = started()
        g.tick(3f)
        g.setHandPresent(false)
        assertEquals(Phase.PAUSED, g.phase)
        val ys = g.enemies.map { it.y }
        g.tick(2f)
        assertEquals(ys, g.enemies.map { it.y })
        g.setHandPresent(true)
        assertEquals(Phase.PLAYING, g.phase)
    }

    @Test
    fun threeLeaksEndTheGameAndRestartWaitsALittle() {
        val g = started()
        var t = 0f
        while (g.phase == Phase.PLAYING && t < 80f) {
            g.update(1f / 60f)
            t += 1f / 60f
        }
        assertEquals(Phase.OVER, g.phase)
        assertEquals(0, g.lives)
        g.fire(0f, 0f) // too soon: the last frantic flicks don't restart
        assertEquals(Phase.OVER, g.phase)
        g.tick(Game.RESTART_DELAY + 0.1f)
        g.fire(0f, 0f)
        assertEquals(Phase.PLAYING, g.phase)
        assertEquals(Game.MAX_LIVES, g.lives)
    }

    @Test
    fun aPerfectShooterSurvivesTwoMinutes() {
        // A bot that flicks at the lowest enemy 3 times a second: the difficulty curve must
        // stay beatable for a decent player.
        val g = started(seed = 5)
        var cooldown = 0f
        var t = 0f
        while (t < 120f && g.phase == Phase.PLAYING) {
            g.update(1f / 60f)
            t += 1f / 60f
            cooldown -= 1f / 60f
            if (cooldown <= 0f) {
                g.enemies.maxByOrNull { it.y }?.let { g.fire(it.x, it.y); cooldown = 1f / 3f }
            }
        }
        println("Bot: ${g.score} points, ${g.kills} kills, lives ${g.lives}, phase ${g.phase}, spawn every ${g.spawnInterval()} s")
        assertEquals(Phase.PLAYING, g.phase)
    }

    @Test
    fun aLazyShooterLosesWithinTwoMinutes() {
        val g = started(seed = 5)
        var cooldown = 0f
        var t = 0f
        while (t < 120f && g.phase == Phase.PLAYING) {
            g.update(1f / 60f)
            t += 1f / 60f
            cooldown -= 1f / 60f
            if (cooldown <= 0f) {
                g.enemies.maxByOrNull { it.y }?.let { g.fire(it.x, it.y); cooldown = 1.2f }
            }
        }
        println("Lazy bot lasted ${"%.0f".format(g.elapsed)} s with ${g.score} points")
        assertEquals(Phase.OVER, g.phase)
    }
}
