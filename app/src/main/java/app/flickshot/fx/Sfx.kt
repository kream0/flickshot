package app.flickshot.fx

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

enum class Sound { SHOT, HIT, KILL, BIG_KILL, LIFE, START, OVER }

/**
 * Sound effects synthesised at start-up (no audio files to ship): a few milliseconds of maths
 * per sound, written as WAV into the cache and played through a low-latency SoundPool.
 */
class Sfx(context: Context) {
    private val pool = SoundPool.Builder()
        .setMaxStreams(8)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()
    private val ids = HashMap<Sound, Int>()

    init {
        val dir = File(context.cacheDir, "sfx").apply { mkdirs() }
        for (s in Sound.entries) {
            val f = File(dir, "${s.name.lowercase()}-v1.wav")
            if (!f.exists()) writeWav(f, synth(s))
            ids[s] = pool.load(f.path, 1)
        }
    }

    fun play(s: Sound, volume: Float = 1f, rate: Float = 1f) {
        val id = ids[s] ?: return
        pool.play(id, volume, volume, 1, 0, rate.coerceIn(0.5f, 2f))
    }

    fun release() = pool.release()

    private fun synth(s: Sound): FloatArray = when (s) {
        // A short laser "pew": a square-ish sweep down with a click of noise.
        Sound.SHOT -> Osc().let { o ->
            render(0.11f) { t, r ->
                val tone = softSquare(o.next(1500f * exp(-t * 22f) + 260f))
                (tone * 0.55f + (r.nextFloat() * 2 - 1) * 0.25f * exp(-t * 90f)) * exp(-t * 26f)
            }
        }
        Sound.HIT -> Osc().let { o ->
            render(0.07f) { t, r -> ((r.nextFloat() * 2 - 1) * 0.6f + sin(o.next(900f)) * 0.4f) * exp(-t * 60f) }
        }
        // Explosion: noise through a falling low-pass, plus a thump.
        Sound.KILL -> boom(0.32f, 1f)
        Sound.BIG_KILL -> boom(0.6f, 0.65f)
        Sound.LIFE -> Osc().let { o ->
            render(0.45f) { t, _ -> softSquare(o.next(420f * exp(-t * 3.5f) + 60f)) * 0.7f * exp(-t * 4f) }
        }
        Sound.START -> notes(floatArrayOf(523f, 659f, 784f, 1047f), 0.075f)
        Sound.OVER -> notes(floatArrayOf(392f, 311f, 262f, 196f), 0.14f)
    }

    /** A phase accumulator, so frequency sweeps sound right. */
    private class Osc {
        private var p = 0f
        fun next(freq: Float): Float {
            p += 2f * PI.toFloat() * freq / RATE
            if (p > 2f * PI.toFloat()) p -= 2f * PI.toFloat()
            return p
        }
    }

    private fun boom(len: Float, pitch: Float): FloatArray {
        var lp = 0f
        val o = Osc()
        return render(len) { t, r ->
            val k = (0.5f * exp(-t * 7f) + 0.03f)
            lp += k * ((r.nextFloat() * 2 - 1) - lp)
            val thump = sin(o.next((140f * exp(-t * 9f) + 40f) * pitch)) * exp(-t * 10f)
            (lp * 1.8f + thump * 0.7f) * exp(-t * 6f / len)
        }
    }

    private fun notes(freqs: FloatArray, each: Float): FloatArray {
        val o = Osc()
        return render(each * freqs.size + 0.1f) { t, _ ->
            val i = (t / each).toInt().coerceAtMost(freqs.size - 1)
            val local = t - i * each
            softSquare(o.next(freqs[i])) * 0.45f * exp(-local * 9f)
        }
    }

    private fun softSquare(p: Float): Float {
        val s = sin(p)
        return (s + sin(3 * p) / 3f + sin(5 * p) / 5f) * 0.8f
    }

    private fun render(seconds: Float, fn: (Float, Random) -> Float): FloatArray {
        val n = (seconds * RATE).toInt()
        val r = Random(42)
        return FloatArray(n) { i ->
            val t = i / RATE.toFloat()
            val fade = ((n - i) / (RATE * 0.004f)).coerceAtMost(1f) // no click at the end
            (fn(t, r) * fade).coerceIn(-1f, 1f)
        }
    }

    private fun writeWav(f: File, samples: FloatArray) {
        val tmp = File(f.path + ".tmp")
        RandomAccessFile(tmp, "rw").use { out ->
            out.setLength(0)
            val dataLen = samples.size * 2
            fun i32(v: Int) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
            fun i16(v: Int) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte()))
            out.writeBytes("RIFF"); i32(36 + dataLen); out.writeBytes("WAVE")
            out.writeBytes("fmt "); i32(16); i16(1); i16(1); i32(RATE); i32(RATE * 2); i16(2); i16(16)
            out.writeBytes("data"); i32(dataLen)
            val buf = ByteArray(dataLen)
            for (i in samples.indices) {
                val v = (samples[i] * 32000f).toInt()
                buf[i * 2] = v.toByte()
                buf[i * 2 + 1] = (v shr 8).toByte()
            }
            out.write(buf)
        }
        tmp.renameTo(f)
    }

    private companion object {
        const val RATE = 44100
    }
}

/** Short vibrations: a tick for each shot, a thud for a kill, a long buzz for a lost life. */
class Haptics(context: Context) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    fun tick() = predefined(if (Build.VERSION.SDK_INT >= 29) VibrationEffect.EFFECT_TICK else -1, 12)
    fun thud() = predefined(if (Build.VERSION.SDK_INT >= 29) VibrationEffect.EFFECT_HEAVY_CLICK else -1, 30)
    fun buzz() = oneShot(220, 255)

    private fun predefined(effect: Int, fallbackMs: Long) {
        val v = vibrator ?: return
        if (Build.VERSION.SDK_INT >= 29 && effect >= 0) v.vibrate(VibrationEffect.createPredefined(effect))
        else oneShot(fallbackMs, 200)
    }

    private fun oneShot(ms: Long, amplitude: Int) {
        vibrator?.vibrate(VibrationEffect.createOneShot(ms, amplitude))
    }
}
