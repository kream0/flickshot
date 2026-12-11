package app.flickshot.update

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.util.Log
import android.widget.Toast
import androidx.core.content.IntentCompat
import app.flickshot.BuildConfig
import app.flickshot.MainActivity
import app.flickshot.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** `version.json`, published next to the APK by CI. */
data class RemoteVersion(
    val versionCode: Int,
    val versionName: String,
    val notes: String,
    val sha256: String,
    val size: Long,
    val apkUrl: String,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val remote: RemoteVersion) : UpdateState
    data class Downloading(val remote: RemoteVersion, val progress: Float) : UpdateState
    data class Ready(val remote: RemoteVersion, val file: File) : UpdateState
    data class Failed(val message: String) : UpdateState
}

/**
 * Self-updater for the sideloaded build (same scheme as the owner's other apps): polls the
 * repo's latest published GitHub release, downloads a newer APK in the background (checking
 * its SHA-256 against `version.json`), then hands it to the system installer.
 */
class Updater(
    private val context: Context,
    private val scope: CoroutineScope,
    private val autoDownload: () -> Boolean,
) {
    private val prefs = context.getSharedPreferences("flickshot_updater", Context.MODE_PRIVATE)
    private val dir = File(context.cacheDir, "updates").also { it.mkdirs() }
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private var job: Job? = null

    val currentVersion: String
        get() = if (BuildConfig.VERSION_NAME.contains("dev")) tr("test build #${BuildConfig.VERSION_CODE}", "version de test #${BuildConfig.VERSION_CODE}")
        else "v${BuildConfig.VERSION_NAME}"

    init {
        scope.launch(Dispatchers.IO) {
            dir.listFiles()?.forEach { f ->
                val code = f.name.removePrefix("flickshot-").substringBefore('.').toIntOrNull()
                if (code == null || code <= BuildConfig.VERSION_CODE) f.delete()
            }
        }
    }

    fun checkIfDue(force: Boolean = false) {
        val due = System.currentTimeMillis() - prefs.getLong("lastCheck", 0) > 60_000
        if (force || due) check(manual = force)
    }

    private fun check(manual: Boolean) {
        if (job?.isActive == true) return
        job = scope.launch {
            val previous = _state.value
            _state.value = UpdateState.Checking
            val remote = try {
                withContext(Dispatchers.IO) { fetchRemote() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "update check failed", e)
                _state.value = if (manual) UpdateState.Failed(e.message ?: tr("Couldn't reach GitHub", "Impossible de joindre GitHub")) else previous
                return@launch
            }
            prefs.edit().putLong("lastCheck", System.currentTimeMillis()).apply()
            if (remote.versionCode <= BuildConfig.VERSION_CODE) {
                _state.value = UpdateState.UpToDate
                if (manual) toast(tr("You're on the latest version", "Vous avez déjà la dernière version"))
                return@launch
            }
            existing(remote)?.let {
                _state.value = UpdateState.Ready(remote, it)
                return@launch
            }
            if (manual || autoDownload()) download(remote) else _state.value = UpdateState.Available(remote)
        }
    }

    fun startDownload() {
        val s = _state.value
        if (s is UpdateState.Available && job?.isActive != true) job = scope.launch { download(s.remote) }
    }

    private suspend fun download(remote: RemoteVersion) {
        _state.value = UpdateState.Downloading(remote, 0f)
        val target = File(dir, "flickshot-${remote.versionCode}.apk")
        try {
            withContext(Dispatchers.IO) {
                dir.listFiles()?.filter { it != target }?.forEach { it.delete() }
                val conn = open(remote.apkUrl.ifBlank { BASE_URL + "flickshot.apk" })
                try {
                    if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
                    val total = conn.contentLengthLong.takeIf { it > 0 } ?: remote.size
                    val digest = MessageDigest.getInstance("SHA-256")
                    val part = File(dir, target.name + ".part")
                    part.outputStream().use { out ->
                        conn.inputStream.use { input ->
                            val buffer = ByteArray(64 * 1024)
                            var done = 0L
                            var lastEmit = 0L
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                digest.update(buffer, 0, n)
                                done += n
                                val now = System.currentTimeMillis()
                                if (total > 0 && now - lastEmit > 250) {
                                    lastEmit = now
                                    _state.value = UpdateState.Downloading(remote, (done.toFloat() / total).coerceIn(0f, 1f))
                                }
                            }
                        }
                    }
                    val sha = digest.digest().joinToString("") { "%02x".format(it) }
                    if (remote.sha256.isNotBlank() && !sha.equals(remote.sha256, ignoreCase = true)) {
                        part.delete()
                        throw IOException(tr("Checksum mismatch", "Somme de contrôle incorrecte"))
                    }
                    target.delete()
                    if (!part.renameTo(target)) throw IOException(tr("Couldn't save the update", "Impossible d'enregistrer la mise à jour"))
                } finally {
                    conn.disconnect()
                }
            }
            _state.value = UpdateState.Ready(remote, target)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "update download failed", e)
            _state.value = UpdateState.Failed(e.message ?: tr("Download failed", "Échec du téléchargement"))
        }
    }

    /** Starts the system install flow (the first time, Android asks to allow installs from FlickShot). */
    fun install(activity: Activity) {
        val ready = _state.value as? UpdateState.Ready ?: return
        val pm = activity.packageManager
        if (!pm.canRequestPackageInstalls()) {
            toast(tr("Allow FlickShot to install updates, then tap Install again", "Autorisez FlickShot à installer des mises à jour, puis appuyez à nouveau sur Installer"))
            activity.startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            return
        }
        try {
            val installer = pm.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(activity.packageName)
                setSize(ready.file.length())
            }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                ready.file.inputStream().use { input ->
                    session.openWrite("flickshot.apk", 0, ready.file.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                val callback = PendingIntent.getActivity(
                    activity, sessionId,
                    Intent(activity, MainActivity::class.java).setAction(MainActivity.ACTION_INSTALL_STATUS),
                    flags,
                )
                session.commit(callback.intentSender)
            }
        } catch (e: Exception) {
            Log.w(TAG, "install failed", e)
            toast(tr("Couldn't start the installer: ${e.message}", "Impossible de lancer l'installateur : ${e.message}"))
        }
    }

    fun onInstallStatus(activity: Activity, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)?.let { activity.startActivity(it) }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> toast(tr("Update cancelled", "Mise à jour annulée"))
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: tr("unknown error", "erreur inconnue")
                toast(tr("Update failed: $msg", "Échec de la mise à jour : $msg"))
            }
        }
    }

    private fun fetchRemote(): RemoteVersion {
        val conn = open(BASE_URL + "version.json")
        try {
            if (conn.responseCode == 404) throw IOException(tr("No release published yet", "Aucune version publiée pour l'instant"))
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            val j = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            return RemoteVersion(
                versionCode = j.getInt("versionCode"),
                versionName = j.optString("versionName"),
                notes = j.optString("notes"),
                sha256 = j.optString("sha256"),
                size = j.optLong("size"),
                apkUrl = j.optString("apkUrl"),
            )
        } finally {
            conn.disconnect()
        }
    }

    /** GitHub redirects release downloads to its CDN; follow up to a few hops by hand. */
    private fun open(url: String): HttpURLConnection {
        var current = URL(url)
        repeat(5) {
            val c = current.openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.setRequestProperty("User-Agent", "FlickShot-updater")
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw IOException("Redirect without location")
                c.disconnect()
                current = URL(current, loc)
            } else {
                return c
            }
        }
        throw IOException("Too many redirects")
    }

    private fun existing(remote: RemoteVersion): File? =
        File(dir, "flickshot-${remote.versionCode}.apk").takeIf { it.exists() && it.length() > 0 }

    private fun toast(msg: String) {
        scope.launch(Dispatchers.Main) { Toast.makeText(context, msg, Toast.LENGTH_LONG).show() }
    }

    companion object {
        private const val TAG = "Updater"
        val BASE_URL: String = "https://github.com/${BuildConfig.UPDATE_REPO}/releases/latest/download/"
    }
}
