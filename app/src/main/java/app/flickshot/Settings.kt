package app.flickshot

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.flickshot.engine.AimConfig
import app.flickshot.engine.AimSource

enum class Language { FRENCH, ENGLISH }

/** Everything the player can tune, saved in SharedPreferences. */
data class Prefs(
    val language: Language = Language.FRENCH,
    /** Fingertip speed that fires (palm lengths / s); lower = more sensitive. */
    val flickThreshold: Float = 7f,
    /** Folding a finger in (the wind-up) never fires; off, any fast finger move does. */
    val ignoreFolds: Boolean = true,
    /** What the crosshair sits on. */
    val aimSource: AimSource = AimSource.THUMB,
    /**
     * How much the camera image is enlarged to fill the screen (and the hand with it): higher means
     * less hand travel to cross the screen, but the hand leaves the image sooner at the edges.
     */
    val zoom: Float = AimConfig.DEFAULT_ZOOM,
    val frontCamera: Boolean = true,
    val highFps: Boolean = true,
    val gpu: Boolean = true,
    /** The front camera behind the game: 0 = black background, 1 = the camera at full brightness. */
    val cameraOpacity: Float = 0.6f,
    /** On while the game is a proof of concept: the numbers are what tuning needs. */
    val debug: Boolean = true,
    val touchFire: Boolean = false,
    /**
     * Lock mode: the game shows over the lock screen (the phone stays locked), on black with
     * only the crosshair and faint enemies.
     */
    val lockMode: Boolean = false,
    val sound: Boolean = true,
    val haptics: Boolean = true,
    val autoUpdate: Boolean = true,
    val best: Int = 0,
)

class Settings(context: Context) {
    private val sp = context.getSharedPreferences("flickshot", Context.MODE_PRIVATE)

    var current by mutableStateOf(load())
        private set

    fun update(change: (Prefs) -> Prefs) {
        val next = change(current)
        if (next == current) return
        current = next
        save(next)
    }

    private fun load(): Prefs {
        val d = Prefs()
        return Prefs(
            language = runCatching { Language.valueOf(sp.getString("language", d.language.name)!!) }.getOrDefault(d.language),
            flickThreshold = sp.getFloat("flickThreshold", d.flickThreshold),
            ignoreFolds = sp.getBoolean("ignoreFolds", d.ignoreFolds),
            // New keys in 0.2: 0.1 saved the palm as the aim and a margin instead of a zoom.
            aimSource = runCatching { AimSource.valueOf(sp.getString("aimSource2", d.aimSource.name)!!) }.getOrDefault(d.aimSource),
            zoom = sp.getFloat("zoom", d.zoom).coerceIn(AimConfig.MIN_ZOOM, AimConfig.MAX_ZOOM),
            frontCamera = sp.getBoolean("frontCamera", d.frontCamera),
            highFps = sp.getBoolean("highFps", d.highFps),
            gpu = sp.getBoolean("gpu", d.gpu),
            cameraOpacity = sp.getFloat("cameraOpacity", d.cameraOpacity).coerceIn(0f, 1f),
            debug = sp.getBoolean("debug", d.debug),
            touchFire = sp.getBoolean("touchFire", d.touchFire),
            lockMode = sp.getBoolean("lockMode", d.lockMode),
            sound = sp.getBoolean("sound", d.sound),
            haptics = sp.getBoolean("haptics", d.haptics),
            autoUpdate = sp.getBoolean("autoUpdate", d.autoUpdate),
            best = sp.getInt("best", d.best),
        )
    }

    private fun save(p: Prefs) {
        sp.edit()
            .putString("language", p.language.name)
            .putFloat("flickThreshold", p.flickThreshold)
            .putBoolean("ignoreFolds", p.ignoreFolds)
            .putString("aimSource2", p.aimSource.name)
            .putFloat("zoom", p.zoom)
            .putBoolean("frontCamera", p.frontCamera)
            .putBoolean("highFps", p.highFps)
            .putBoolean("gpu", p.gpu)
            .putFloat("cameraOpacity", p.cameraOpacity)
            .putBoolean("debug", p.debug)
            .putBoolean("touchFire", p.touchFire)
            .putBoolean("lockMode", p.lockMode)
            .putBoolean("sound", p.sound)
            .putBoolean("haptics", p.haptics)
            .putBoolean("autoUpdate", p.autoUpdate)
            .putInt("best", p.best)
            .remove("aimSource").remove("aimMargin").remove("showCamera")
            .apply()
    }
}

/**
 * The app speaks French (the default) or English. Each piece of UI text is written in both
 * languages where it's used: `tr("Play", "Jouer")`. The language is Compose state, so
 * switching it redraws everything in place.
 */
object L10n {
    var french by mutableStateOf(true)
}

fun tr(en: String, fr: String): String = if (L10n.french) fr else en
