package app.flickshot

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import app.flickshot.fx.Haptics
import app.flickshot.fx.Sfx
import app.flickshot.hand.HandPipeline
import app.flickshot.ui.FlickShotApp
import app.flickshot.update.Updater

class MainActivity : ComponentActivity() {

    lateinit var settings: Settings
        private set
    lateinit var pipeline: HandPipeline
        private set
    lateinit var sfx: Sfx
        private set
    lateinit var haptics: Haptics
        private set
    lateinit var updater: Updater
        private set

    /** Camera permission: null = not asked yet / pending. */
    val cameraGranted = mutableStateOf<Boolean?>(null)

    /**
     * The phone is locked (with lock mode on, the game is then shown over the lock screen).
     * Re-read on resume and about once a second by the game loop.
     */
    val locked = mutableStateOf(false)
    /** Uptime (ms) of the last onResume: waking the screen over the lock screen counts. */
    var resumedUptime = 0L
        private set
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private var keepingScreenOn = true

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraGranted.value = granted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }

        settings = Settings(this)
        L10n.french = settings.current.language == Language.FRENCH
        setLockMode(settings.current.lockMode)
        pipeline = HandPipeline(this)
        sfx = Sfx(this)
        haptics = Haptics(this)
        updater = Updater(this, lifecycleScope) { settings.current.autoUpdate }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            cameraGranted.value = true
        } else {
            askCamera.launch(Manifest.permission.CAMERA)
        }

        setContent { FlickShotApp(this) }
        handleIntent(intent)
    }

    fun requestCamera() = askCamera.launch(Manifest.permission.CAMERA)

    /** Lock mode: show the game over the lock screen when it's the app in front as the phone locks. */
    fun setLockMode(on: Boolean) = setShowWhenLocked(on)

    fun refreshLocked() {
        val now = runCatching { keyguard?.isKeyguardLocked == true }.getOrDefault(false)
        if (locked.value != now) locked.value = now
    }

    /** Asks the system to unlock (fingerprint, PIN…); the game stays in front once unlocked. */
    fun unlock() {
        val km = keyguard ?: return
        km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = refreshLocked()
            override fun onDismissCancelled() = refreshLocked()
            override fun onDismissError() = refreshLocked()
        })
    }

    /** Over the lock screen the screen is let go when nobody plays, so it can turn itself off. */
    fun keepScreenOn(on: Boolean) {
        if (on == keepingScreenOn) return
        keepingScreenOn = on
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onResume() {
        super.onResume()
        resumedUptime = SystemClock.uptimeMillis()
        refreshLocked()
        updater.checkIfDue()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == ACTION_INSTALL_STATUS) updater.onInstallStatus(this, intent)
    }

    override fun onDestroy() {
        pipeline.close()
        sfx.release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_INSTALL_STATUS = "app.flickshot.INSTALL_STATUS"
    }
}
