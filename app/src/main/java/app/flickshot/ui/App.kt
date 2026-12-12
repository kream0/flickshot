package app.flickshot.ui

import android.os.SystemClock
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.flickshot.Language
import app.flickshot.L10n
import app.flickshot.MainActivity
import app.flickshot.Prefs
import app.flickshot.engine.Game
import app.flickshot.engine.GameEvent
import app.flickshot.engine.Kind
import app.flickshot.engine.Phase
import app.flickshot.fx.Sound
import app.flickshot.hand.PipelineStats
import app.flickshot.tr
import app.flickshot.update.UpdateState
import kotlin.math.min

/** How long without a hand before the game pauses. */
private const val HAND_GRACE_MS = 700L
/** Over the lock screen, the screen may turn off after this long without a hand or a touch. */
private const val LOCK_IDLE_MS = 30_000L
/** How long a tap shows the score and the unlock button over the lock screen. */
private const val REVEAL_MS = 4_000L

@Composable
fun FlickShotApp(act: MainActivity) {
    val prefs = act.settings.current
    val granted = act.cameraGranted.value
    val stats by act.pipeline.stats.collectAsState()
    val update by act.updater.state.collectAsState()
    val owner = LocalLifecycleOwner.current

    // Settings → tracker / camera / language.
    LaunchedEffect(prefs.flickThreshold, prefs.ignoreFolds, prefs.zoom, prefs.aimSource) {
        act.pipeline.withTracker {
            it.flick.threshold = prefs.flickThreshold
            it.flick.rejectFolds = prefs.ignoreFolds
            it.aim.zoom = prefs.zoom
            it.aim.source = prefs.aimSource
        }
    }
    LaunchedEffect(prefs.gpu) { act.pipeline.setGpu(prefs.gpu) }
    LaunchedEffect(granted, prefs.frontCamera, prefs.highFps) {
        if (granted == true) act.pipeline.bind(owner, prefs.frontCamera, prefs.highFps)
    }
    LaunchedEffect(prefs.language) { L10n.french = prefs.language == Language.FRENCH }
    LaunchedEffect(prefs.lockMode) { act.setLockMode(prefs.lockMode) }

    val game = remember { Game(best = prefs.best) }
    var settingsOpen by remember { mutableStateOf(false) }
    var frameNanos by remember { mutableLongStateOf(0L) }
    var touchAim by remember { mutableStateOf(Offset(Game.W / 2f, 1200f)) }
    val handMode = granted == true && stats.error == null
    val currentPrefs by rememberUpdatedState(prefs)
    val currentHandMode by rememberUpdatedState(handMode)

    // Lock mode, phone locked: the game is shown over the lock screen. Black, the crosshair and
    // faint enemies only; a tap shows the score and an unlock button for a few seconds, and
    // never fires (the phone may be touched by accident). Settings and updates wait for unlock.
    val overLock = prefs.lockMode && act.locked.value
    val currentOverLock by rememberUpdatedState(overLock)
    var revealUntil by remember { mutableLongStateOf(0L) }
    var lastTouch by remember { mutableLongStateOf(0L) }
    LaunchedEffect(overLock) {
        if (overLock) settingsOpen = false
        revealUntil = 0L
    }

    fun feedback(ev: GameEvent) {
        val p = currentPrefs
        val sfx = if (p.sound) act.sfx else null
        val hx = if (p.haptics) act.haptics else null
        when (ev) {
            is GameEvent.Fired -> {
                sfx?.play(Sound.SHOT, 0.55f, if (ev.hit) 1f else 0.85f)
                hx?.tick()
            }
            GameEvent.Damaged -> sfx?.play(Sound.HIT, 0.8f)
            is GameEvent.Killed -> {
                if (ev.kind == Kind.BRUTE) sfx?.play(Sound.BIG_KILL) else sfx?.play(Sound.KILL, 0.9f, 1f + min(ev.combo, 12) * 0.035f)
                hx?.thud()
            }
            GameEvent.LifeLost -> {
                sfx?.play(Sound.LIFE)
                hx?.buzz()
            }
            is GameEvent.GameOver -> {
                sfx?.play(Sound.OVER)
                if (ev.newBest) act.settings.update { it.copy(best = ev.score) }
                // Over the lock screen, the score shows by itself at the end of a game.
                if (currentOverLock) revealUntil = SystemClock.uptimeMillis() + REVEAL_MS
            }
            GameEvent.Started -> sfx?.play(Sound.START, 0.7f)
        }
    }

    // The game loop: one step per displayed frame.
    LaunchedEffect(Unit) {
        var last = 0L
        var lockCheck = 0L
        while (true) {
            withFrameNanos { now ->
                val dt = if (last == 0L) 0f else (now - last) / 1e9f
                last = now
                val up = SystemClock.uptimeMillis()
                if (up - lockCheck > 1000) {
                    lockCheck = up
                    act.refreshLocked()
                }
                // Over the lock screen, keep the screen on only while someone plays: a phone woken
                // in a pocket mustn't keep the screen and the camera running.
                val active = maxOf(act.pipeline.lastHandUptime, lastTouch, act.resumedUptime)
                act.keepScreenOn(!currentOverLock || up - active < LOCK_IDLE_MS)
                val shots = act.pipeline.drainShots()
                if (!settingsOpen) {
                    val present = !currentHandMode || SystemClock.uptimeMillis() - act.pipeline.lastHandUptime < HAND_GRACE_MS
                    game.setHandPresent(present)
                    if (currentHandMode) for (s in shots) game.fire(s.x * Game.W, s.y * game.h)
                    game.update(dt)
                    game.drainEvents().forEach(::feedback)
                }
                frameNanos = now
            }
        }
    }

    val text = rememberTextMeasurer()
    Box(Modifier.fillMaxSize().background(C.Black)) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { pos ->
                        lastTouch = SystemClock.uptimeMillis()
                        if (currentOverLock) {
                            revealUntil = lastTouch + REVEAL_MS
                            return@detectTapGestures
                        }
                        val s = size.width / Game.W
                        val w = Offset(pos.x / s, pos.y / s)
                        when (game.phase) {
                            Phase.TITLE, Phase.OVER -> game.fire(w.x, w.y)
                            Phase.PLAYING -> if (currentPrefs.touchFire || !currentHandMode) {
                                touchAim = w
                                game.fire(w.x, w.y)
                            }
                            Phase.PAUSED -> Unit
                        }
                    }
                },
        ) {
            frameNanos // redraw every frame
            var camera: CameraLayer? = null
            val aim = if (handMode) {
                act.pipeline.withTracker { t ->
                    // The crosshair is mapped onto this canvas, like the camera image under it.
                    if (size.height > 0f) t.aim.screenAspect = size.width / size.height
                    // The frame and the hand found in it, read together.
                    val bmp = act.pipeline.shownFrame
                    if (bmp != null) {
                        camera = CameraLayer(
                            image = bmp.asImageBitmap(),
                            map = t.aim.mapping(bmp.width.toFloat() / bmp.height),
                            opacity = prefs.cameraOpacity,
                            hand = t.lastFrame,
                            showHand = prefs.debug,
                        )
                    }
                    AimView(t.aimX * Game.W, t.aimY * game.h, t.handVisible, true)
                }
            } else {
                AimView(touchAim.x, touchAim.y, true, true)
            }
            if (overLock) drawGame(game, aim, text, frameNanos / 1e9f, ghost = true)
            else drawGame(game, aim, text, frameNanos / 1e9f, camera)
        }

        if (overLock) {
            LockReveal(act, game, stats, revealUntil, frameNanos)
        } else {
            Hud(game, frameNanos, onSettings = { settingsOpen = true })

            Column(
                Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(top = 64.dp, end = 12.dp),
                horizontalAlignment = Alignment.End,
            ) {
                if (prefs.debug) DebugInfo(act, stats, frameNanos)
            }

            PhaseOverlay(act, game, prefs, granted, stats, handMode, frameNanos)

            UpdateBanner(act, update, Modifier.align(Alignment.BottomCenter))

            if (settingsOpen) SettingsPanel(act, prefs, update, frameNanos, onClose = { settingsOpen = false })
        }
    }
}

/**
 * Over the lock screen: nothing until a tap (or the end of a game), then for a few seconds the
 * score, the lives, a hint and a button that asks the system to unlock.
 */
@Composable
private fun LockReveal(act: MainActivity, game: Game, stats: PipelineStats, until: Long, frame: Long) {
    frame
    val left = until - SystemClock.uptimeMillis()
    if (left <= 0) return
    val alpha = (left / 500f).coerceIn(0f, 1f)
    Column(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 28.dp, vertical = 48.dp)
            .graphicsLayer { this.alpha = alpha },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Bottom,
    ) {
        if (game.phase == Phase.OVER) Text("GAME OVER", style = T.Mid.copy(color = C.Red))
        Text("${game.score}", style = T.Big)
        Text(tr("BEST ${game.best}", "RECORD ${game.best}"), style = T.Label)
        if (game.phase == Phase.PLAYING || game.phase == Phase.PAUSED) {
            Spacer(Modifier.height(10.dp))
            Row {
                repeat(Game.MAX_LIVES) { i ->
                    Box(
                        Modifier
                            .padding(horizontal = 3.dp)
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(if (i < game.lives) C.Red else C.Outline),
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        val hint = when {
            stats.error != null -> stats.error
            game.phase == Phase.PAUSED -> tr("Show your hand to the camera", "Montre ta main à la caméra")
            game.phase == Phase.PLAYING -> tr("Phone locked", "Téléphone verrouillé")
            else -> tr("Flick to play", "Flick pour jouer")
        }
        Text(hint, style = T.Small, textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        Pill(tr("UNLOCK", "DÉVERROUILLER"), onClick = act::unlock)
    }
}

@Composable
private fun Hud(game: Game, frame: Long, onSettings: () -> Unit) {
    frame
    Row(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text("${game.score}", style = T.Big)
            Text(tr("BEST ${game.best}", "RECORD ${game.best}"), style = T.Label)
        }
        Column(horizontalAlignment = Alignment.End) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (game.phase == Phase.PLAYING || game.phase == Phase.PAUSED) {
                    if (game.multiplier > 1) {
                        Text("×${game.multiplier}", style = T.Mid.copy(color = C.Red))
                        Spacer(Modifier.width(12.dp))
                    }
                    repeat(Game.MAX_LIVES) { i ->
                        Box(
                            Modifier
                                .padding(horizontal = 3.dp)
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(if (i < game.lives) C.Red else C.Outline),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                }
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(C.SurfaceHigh)
                        .clickable(onClick = onSettings),
                    contentAlignment = Alignment.Center,
                ) {
                    // Three dots: Nothing-style menu button.
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        repeat(3) { Box(Modifier.size(4.dp).clip(CircleShape).background(C.White)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DebugInfo(act: MainActivity, stats: PipelineStats, frame: Long) {
    frame
    val (speed, peak, threshold) = act.pipeline.withTracker { Triple(it.detector.speed, it.detector.peak, it.flick.threshold) }
    val foldPeak = act.pipeline.withTracker { it.detector.foldPeak }
    Column(
        Modifier
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(C.Black.copy(alpha = 0.55f))
            .padding(8.dp)
            .width(150.dp),
        horizontalAlignment = Alignment.End,
    ) {
        Text(
            "cam %.0f fps (%s)\nmain %.0f/s · %.0f ms\n%s · %s".format(
                stats.cameraFps, stats.fpsRange, stats.handFps, stats.inferenceMs, stats.delegate, stats.resolution,
            ),
            style = T.Small, textAlign = TextAlign.End,
        )
        Spacer(Modifier.height(4.dp))
        FlickMeter(speed, peak, threshold, Modifier.fillMaxWidth().height(10.dp), foldPeak)
        Text(
            tr("v %.1f · peak %.1f / %.1f\nfold %.1f (ignored)", "v %.1f · pic %.1f / %.1f\nrepli %.1f (ignoré)")
                .format(speed, peak, threshold, foldPeak),
            style = T.Small, textAlign = TextAlign.End,
        )
    }
}

/**
 * Fingertip speed against the firing threshold (red mark), with the recent peak (grey mark)
 * and, below, the peak of a finger folding in, which never fires (dark bar).
 */
@Composable
fun FlickMeter(speed: Float, peak: Float, threshold: Float, modifier: Modifier, foldPeak: Float = 0f) {
    Canvas(modifier.clip(RoundedCornerShape(5.dp)).background(C.SurfaceHigh)) {
        val max = threshold * 2.5f
        val w = size.width
        if (foldPeak > 0f) {
            val fh = size.height * 0.3f
            drawRect(C.Faint, topLeft = Offset(0f, size.height - fh), size = Size(w * (foldPeak / max).coerceIn(0f, 1f), fh))
        }
        drawRect(C.White, size = Size(w * (speed / max).coerceIn(0f, 1f), size.height * 0.7f))
        val px = w * (peak / max).coerceIn(0f, 1f)
        drawRect(C.Dim, topLeft = Offset(px - 1.5f, 0f), size = Size(3f, size.height))
        val tx = w * (threshold / max)
        drawRect(C.Red, topLeft = Offset(tx - 2f, 0f), size = Size(4f, size.height))
    }
}

@Composable
private fun PhaseOverlay(
    act: MainActivity,
    game: Game,
    prefs: Prefs,
    granted: Boolean?,
    stats: PipelineStats,
    handMode: Boolean,
    frame: Long,
) {
    frame
    val blink by rememberInfiniteTransition(label = "blink").animateFloat(
        initialValue = 1f, targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "blink",
    )
    val handSeen = handMode && SystemClock.uptimeMillis() - act.pipeline.lastHandUptime < HAND_GRACE_MS
    val cta = if (handMode) tr("FLICK TO PLAY", "FLICK POUR JOUER") else tr("TAP TO PLAY", "TOUCHE POUR JOUER")

    // Between games, the camera image is dimmed a little more under the text.
    if (game.phase != Phase.PLAYING) Box(Modifier.fillMaxSize().background(C.Black.copy(alpha = 0.35f)))

    when (game.phase) {
        Phase.TITLE -> Column(
            Modifier.fillMaxSize().padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("FLICK", style = T.Huge)
            Text("SHOT", style = T.Huge.copy(color = C.Red))
            Spacer(Modifier.height(24.dp))
            Steps(
                listOf(
                    tr("Stand the phone up, screen facing you, 40–60 cm away.", "Pose le téléphone debout, écran vers toi, à 40–60 cm."),
                    tr("Raise a hand in front of the camera, palm towards the screen: the crosshair sits on your thumb, as you see it on screen.", "Lève la main devant la caméra, paume vers l'écran : le viseur se place sur ton pouce, tel que tu le vois à l'écran."),
                    tr("Flick your index finger out (fold it under the thumb, snap it) or snap your hand sideways to fire.", "Pichenette de l'index (replié sous le pouce, puis détendu) ou petit coup sec de la main sur le côté pour tirer."),
                ),
            )
            Spacer(Modifier.height(20.dp))
            if (granted == false) {
                Text(
                    tr("No camera access: playing by touch.", "Pas d'accès à la caméra : on joue au toucher."),
                    style = T.Body.copy(color = C.Dim), textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(8.dp))
                Pill(tr("ALLOW THE CAMERA", "AUTORISER LA CAMÉRA"), onClick = act::requestCamera)
                Spacer(Modifier.height(16.dp))
            } else if (stats.error != null) {
                Text(stats.error, style = T.Body.copy(color = C.Red), textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
            } else if (handMode) {
                HandChip(handSeen)
                Spacer(Modifier.height(16.dp))
            }
            Text(cta, style = T.Mid.copy(color = C.White.copy(alpha = blink)))
            if (game.best > 0) {
                Spacer(Modifier.height(10.dp))
                Text(tr("BEST ${game.best}", "RECORD ${game.best}"), style = T.Label)
            }
        }

        Phase.PAUSED -> Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(tr("HAND LOST", "MAIN PERDUE"), style = T.Big.copy(color = C.Red.copy(alpha = blink)))
            Spacer(Modifier.height(8.dp))
            Text(tr("Show your hand to the camera", "Montre ta main à la caméra"), style = T.Body)
        }

        Phase.OVER -> Column(
            Modifier.fillMaxSize().padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("GAME", style = T.Huge)
            Text("OVER", style = T.Huge.copy(color = C.Red))
            Spacer(Modifier.height(20.dp))
            Text("${game.score}", style = T.Big)
            if (game.score > 0 && game.score >= game.best) Text(tr("NEW BEST!", "NOUVEAU RECORD !"), style = T.Label.copy(color = C.Red))
            Spacer(Modifier.height(12.dp))
            Text(
                tr(
                    "${game.kills} kills · accuracy ${(game.accuracy * 100).toInt()}% · best combo ${game.bestCombo}",
                    "${game.kills} abattus · précision ${(game.accuracy * 100).toInt()} % · combo max ${game.bestCombo}",
                ),
                style = T.Small, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            if (game.phaseTime > Game.RESTART_DELAY) Text(cta, style = T.Mid.copy(color = C.White.copy(alpha = blink)))
        }

        Phase.PLAYING -> if (game.elapsed < 2.5f) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("GO!", style = T.Huge.copy(color = C.Red.copy(alpha = 1f - game.elapsed / 2.5f)))
            }
        }
    }
}

@Composable
private fun Steps(lines: List<String>) {
    Column(Modifier.fillMaxWidth()) {
        lines.forEachIndexed { i, line ->
            Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
                Text("${i + 1}", style = T.Mid.copy(color = C.Red), modifier = Modifier.width(28.dp))
                Text(line, style = T.Body)
            }
        }
    }
}

@Composable
private fun HandChip(seen: Boolean) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(C.SurfaceHigh)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (seen) C.Ok else C.Red))
        Spacer(Modifier.width(8.dp))
        Text(
            if (seen) tr("HAND DETECTED", "MAIN DÉTECTÉE") else tr("SHOW YOUR HAND", "MONTRE TA MAIN"),
            style = T.Label.copy(color = C.White),
        )
    }
}

@Composable
fun Pill(label: String, onClick: () -> Unit, accent: Boolean = false) {
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(if (accent) C.Red else C.White)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
    ) {
        Text(label, style = T.Label.copy(color = if (accent) C.White else C.Black, shadow = null))
    }
}

@Composable
private fun UpdateBanner(act: MainActivity, state: UpdateState, modifier: Modifier) {
    val (label, action) = when (state) {
        is UpdateState.Ready -> tr("v${state.remote.versionName} ready", "v${state.remote.versionName} prête") to
            (tr("INSTALL", "INSTALLER") to { act.updater.install(act) })
        is UpdateState.Available -> tr("v${state.remote.versionName} available", "v${state.remote.versionName} disponible") to
            (tr("DOWNLOAD", "TÉLÉCHARGER") to { act.updater.startDownload() })
        else -> return
    }
    Row(
        modifier
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(12.dp)
            .clip(RoundedCornerShape(50))
            .background(C.SurfaceHigh)
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = T.Body)
        Spacer(Modifier.width(12.dp))
        Pill(action.first, onClick = action.second, accent = true)
    }
}
