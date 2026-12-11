package app.flickshot

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.flickshot.engine.AimSource

enum class Language { FRENCH, ENGLISH }

/** Everything the player can tune, saved in SharedPreferences. */
data class Prefs(
    val language: Language = Language.FRENCH,
    /** Fingertip speed that fires (palm lengths / s); lower = more sensitive. */
    val flickThreshold: Float = 7f,
    /** Folding a finger in (the wind-up) never fires; off, any fast finger move does. */
    val ignoreFolds: Boolean = true,
    /** Part of the camera image on each side that's out of reach (bigger = less hand travel). */
    val aimMargin: Float = 0.2f,
    val aimSource: AimSource = AimSource.PALM,
    val frontCamera: Boolean = true,
    val highFps: Boolean = true,
    val gpu: Boolean = true,
    val showCamera: Boolean = true,
    /** On while the game is a proof of concept: the numbers are what tuning needs. */
    val debug: Boolean = true,
    val touchFire: Boolean = false,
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
            aimMargin = sp.getFloat("aimMargin", d.aimMargin),
            aimSource = runCatching { AimSource.valueOf(sp.getString("aimSource", d.aimSource.name)!!) }.getOrDefault(d.aimSource),
            frontCamera = sp.getBoolean("frontCamera", d.frontCamera),
            highFps = sp.getBoolean("highFps", d.highFps),
            gpu = sp.getBoolean("gpu", d.gpu),
            showCamera = sp.getBoolean("showCamera", d.showCamera),
            debug = sp.getBoolean("debug", d.debug),
            touchFire = sp.getBoolean("touchFire", d.touchFire),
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
            .putFloat("aimMargin", p.aimMargin)
            .putString("aimSource", p.aimSource.name)
            .putBoolean("frontCamera", p.frontCamera)
            .putBoolean("highFps", p.highFps)
            .putBoolean("gpu", p.gpu)
            .putBoolean("showCamera", p.showCamera)
            .putBoolean("debug", p.debug)
            .putBoolean("touchFire", p.touchFire)
            .putBoolean("sound", p.sound)
            .putBoolean("haptics", p.haptics)
            .putBoolean("autoUpdate", p.autoUpdate)
            .putInt("best", p.best)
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
