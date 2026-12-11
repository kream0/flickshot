package app.flickshot.engine

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** Enemies, drawn as dot-matrix sprites ('#' = dot, 'o' = red core). */
enum class Kind(val hp: Int, val radius: Float, val score: Int, val sprite: List<String>) {
    DRONE(
        1, 44f, 100,
        listOf(
            "...#...",
            "..###..",
            ".##.##.",
            "##.o.##",
            ".##.##.",
            "..###..",
            "...#...",
        ),
    ),
    WEAVER(
        1, 42f, 150,
        listOf(
            "#.....#",
            "##...##",
            "###o###",
            ".#####.",
            "..#.#..",
        ),
    ),
    BRUTE(
        3, 66f, 350,
        listOf(
            ".#######.",
            "##.###.##",
            "####o####",
            "###...###",
            "#.#.#.#.#",
            ".#.....#.",
        ),
    ),
}

class Enemy(
    val kind: Kind,
    var x: Float,
    var y: Float,
    val speed: Float,
    /** Weavers sway around this x. */
    val baseX: Float,
    val swayPhase: Float,
) {
    var hp = kind.hp
    /** Seconds left of the white "hit" flash. */
    var flash = 0f
    var age = 0f
    val r get() = kind.radius
}

/** The line of a shot, from the cannon to where it landed. */
class Tracer(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val hit: Boolean) {
    var age = 0f
}

class Particle(var x: Float, var y: Float, var vx: Float, var vy: Float, val life: Float, val size: Float, val red: Boolean) {
    var age = 0f
}

class Popup(val x: Float, var y: Float, val text: String, val red: Boolean) {
    var age = 0f
}

class Star(var x: Float, var y: Float, val layer: Int)

enum class Phase { TITLE, PLAYING, PAUSED, OVER }

sealed interface GameEvent {
    data class Fired(val hit: Boolean) : GameEvent
    data class Killed(val kind: Kind, val combo: Int) : GameEvent
    data object Damaged : GameEvent
    data object LifeLost : GameEvent
    data class GameOver(val score: Int, val newBest: Boolean) : GameEvent
    data object Started : GameEvent
}

/**
 * The game, in world units: the screen is [W] wide and [h] tall (set by [resize]), y down.
 * Enemies scroll down from the top; one that reaches the base line costs a life. A shot is
 * instant (hitscan) and snaps to the nearest enemy within [ASSIST] of the aim, because a
 * hand in the air is less precise than a finger on glass.
 */
class Game(seed: Long = System.nanoTime(), var best: Int = 0) {
    private val rng = Random(seed)

    var h = 2000f
        private set
    val baseY get() = h - 170f
    val cannonX get() = W / 2f
    val cannonY get() = h - 80f

    var phase = Phase.TITLE
        private set
    /** Seconds since the phase began. */
    var phaseTime = 0f
        private set

    var score = 0
        private set
    var lives = MAX_LIVES
        private set
    var combo = 0
        private set
    var bestCombo = 0
        private set
    var shots = 0
        private set
    var hits = 0
        private set
    var kills = 0
        private set
    /** Seconds of actual play (drives the difficulty). */
    var elapsed = 0f
        private set

    val enemies = ArrayList<Enemy>()
    val tracers = ArrayList<Tracer>()
    val particles = ArrayList<Particle>()
    val popups = ArrayList<Popup>()
    val stars = ArrayList<Star>()

    /** Screen shake amplitude and red flash after a life is lost (both decay). */
    var shake = 0f
        private set
    var hurt = 0f
        private set
    /** Muzzle flash at the cannon (decays). */
    var muzzle = 0f
        private set

    private var spawnIn = 0f
    private val events = ArrayList<GameEvent>()

    init {
        repeat(90) { stars += Star(rng.nextFloat() * W, rng.nextFloat() * h, it % 3) }
    }

    fun resize(height: Float) {
        if (height <= 0f || height == h) return
        val k = height / h
        h = height
        stars.forEach { it.y *= k }
    }

    /** Events since the last call (sounds, vibrations, saving the best score). */
    fun drainEvents(): List<GameEvent> {
        if (events.isEmpty()) return emptyList()
        val out = events.toList()
        events.clear()
        return out
    }

    val multiplier: Int get() = min(1 + combo / 5, 5)
    val accuracy: Float get() = if (shots == 0) 0f else hits.toFloat() / shots

    fun start() {
        enemies.clear(); tracers.clear(); particles.clear(); popups.clear()
        score = 0; lives = MAX_LIVES; combo = 0; bestCombo = 0
        shots = 0; hits = 0; kills = 0; elapsed = 0f
        spawnIn = 1.0f
        shake = 0f; hurt = 0f
        setPhase(Phase.PLAYING)
        events += GameEvent.Started
    }

    /**
     * A flick (or a tap). Starts the game from the title or game-over screen (after a short
     * pause so the last frantic flicks don't restart it), shoots while playing.
     */
    fun fire(ax: Float, ay: Float) {
        when (phase) {
            Phase.TITLE -> if (phaseTime > 0.4f) start()
            Phase.OVER -> if (phaseTime > RESTART_DELAY) start()
            Phase.PAUSED -> Unit
            Phase.PLAYING -> shoot(ax, ay)
        }
    }

    /** Hand lost / found while playing: freeze the action until it comes back. */
    fun setHandPresent(present: Boolean) {
        if (phase == Phase.PLAYING && !present) setPhase(Phase.PAUSED)
        else if (phase == Phase.PAUSED && present) setPhase(Phase.PLAYING)
    }

    fun update(dtRaw: Float) {
        val dt = dtRaw.coerceIn(0f, 0.05f)
        phaseTime += dt
        val playing = phase == Phase.PLAYING
        val scroll = if (phase == Phase.PAUSED) 0.15f else 1f

        // Background: three layers of stars scrolling down at different speeds.
        for (s in stars) {
            s.y += (40f + 70f * s.layer) * dt * scroll * (if (playing) 1f + elapsed / 90f else 1f)
            if (s.y > h) {
                s.y -= h
                s.x = rng.nextFloat() * W
            }
        }

        if (playing) {
            elapsed += dt
            spawnIn -= dt
            if (spawnIn <= 0f) {
                spawn()
                spawnIn = spawnInterval() * (0.75f + rng.nextFloat() * 0.5f)
            }
            val it = enemies.iterator()
            while (it.hasNext()) {
                val e = it.next()
                e.age += dt
                e.y += e.speed * dt
                if (e.kind == Kind.WEAVER) {
                    e.x = (e.baseX + sin(e.age * 2.6f + e.swayPhase) * 170f).coerceIn(e.r, W - e.r)
                }
                if (e.y - e.r > baseY) {
                    it.remove()
                    loseLife(e)
                }
            }
        }

        for (e in enemies) e.flash = max(0f, e.flash - dt)
        tracers.forEach { it.age += dt }
        tracers.removeAll { it.age > TRACER_LIFE }
        for (p in particles) {
            p.age += dt
            p.x += p.vx * dt
            p.y += p.vy * dt
            val drag = 1f - 2.8f * dt
            p.vx *= drag
            p.vy *= drag
        }
        particles.removeAll { it.age > it.life }
        for (p in popups) {
            p.age += dt
            p.y -= 90f * dt
        }
        popups.removeAll { it.age > 0.9f }
        shake = max(0f, shake - dt * 60f)
        hurt = max(0f, hurt - dt * 1.8f)
        muzzle = max(0f, muzzle - dt * 8f)
    }

    /** Seconds between spawns: 1.5 s at the start, down to 0.42 s after about a minute. */
    fun spawnInterval(): Float = max(0.42f, 1.5f - elapsed * 0.018f)

    /** Enemy speed (world units / s): crosses the screen in ~14 s at first, ~5 s at full speed. */
    fun enemySpeed(): Float = h * min(1f / 14f + elapsed * 0.0022f, 1f / 5f)

    private fun spawn() {
        val roll = rng.nextFloat()
        val kind = when {
            elapsed > 30f && roll < 0.12f -> Kind.BRUTE
            elapsed > 12f && roll < 0.35f -> Kind.WEAVER
            else -> Kind.DRONE
        }
        val speed = enemySpeed() * when (kind) {
            Kind.BRUTE -> 0.6f
            Kind.WEAVER -> 0.9f
            Kind.DRONE -> 0.85f + rng.nextFloat() * 0.35f
        }
        val margin = kind.radius + if (kind == Kind.WEAVER) 170f else 20f
        val x = margin + rng.nextFloat() * (W - 2 * margin)
        enemies += Enemy(kind, x, -kind.radius, speed, x, rng.nextFloat() * 2f * PI.toFloat())
    }

    /** The enemy a shot at (ax, ay) would hit: the closest one within [ASSIST] of its edge. */
    fun assistTarget(ax: Float, ay: Float): Enemy? {
        var target: Enemy? = null
        var bestD = Float.MAX_VALUE
        for (e in enemies) {
            val d = hypot(e.x - ax, e.y - ay) - e.r
            if (d < ASSIST && d < bestD && e.y > -e.r * 0.5f) {
                bestD = d
                target = e
            }
        }
        return target
    }

    private fun shoot(ax: Float, ay: Float) {
        shots++
        muzzle = 1f
        val target = assistTarget(ax, ay)
        if (target == null) {
            tracers += Tracer(cannonX, cannonY, ax, ay, hit = false)
            if (combo >= 5) popups += Popup(ax, ay, "×0", red = true)
            combo = 0
            events += GameEvent.Fired(hit = false)
            return
        }
        hits++
        combo++
        bestCombo = max(bestCombo, combo)
        tracers += Tracer(cannonX, cannonY, target.x, target.y, hit = true)
        events += GameEvent.Fired(hit = true)
        target.hp--
        target.flash = 0.12f
        if (target.hp > 0) {
            burst(target.x, target.y, 5, target.r * 0.6f, red = false)
            events += GameEvent.Damaged
            return
        }
        enemies.remove(target)
        kills++
        val points = target.kind.score * multiplier
        score += points
        popups += Popup(target.x, target.y - target.r, "+$points", red = multiplier > 1)
        burst(target.x, target.y, if (target.kind == Kind.BRUTE) 26 else 16, target.r, red = true)
        shake = max(shake, if (target.kind == Kind.BRUTE) 16f else 7f)
        events += GameEvent.Killed(target.kind, combo)
    }

    private fun loseLife(e: Enemy) {
        lives--
        combo = 0
        hurt = 1f
        shake = 22f
        burst(e.x, baseY, 12, e.r, red = true)
        events += GameEvent.LifeLost
        if (lives <= 0) {
            val newBest = score > best
            if (newBest) best = score
            setPhase(Phase.OVER)
            events += GameEvent.GameOver(score, newBest)
        }
    }

    private fun burst(x: Float, y: Float, n: Int, spread: Float, red: Boolean) {
        repeat(n) {
            val a = rng.nextFloat() * 2f * PI.toFloat()
            val v = 180f + rng.nextFloat() * 520f
            particles += Particle(
                x + cos(a) * spread * 0.3f, y + sin(a) * spread * 0.3f,
                cos(a) * v, sin(a) * v,
                life = 0.35f + rng.nextFloat() * 0.5f,
                size = 5f + rng.nextFloat() * 6f,
                red = red && rng.nextFloat() < 0.45f,
            )
        }
    }

    private fun setPhase(p: Phase) {
        phase = p
        phaseTime = 0f
    }

    companion object {
        const val W = 1000f
        const val MAX_LIVES = 3
        /** How far (world units, past the enemy's edge) a shot still snaps onto it. */
        const val ASSIST = 95f
        const val TRACER_LIFE = 0.18f
        const val RESTART_DELAY = 1.5f
    }
}
