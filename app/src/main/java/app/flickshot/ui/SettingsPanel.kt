package app.flickshot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.flickshot.Language
import app.flickshot.MainActivity
import app.flickshot.Prefs
import app.flickshot.engine.AimConfig
import app.flickshot.engine.AimSource
import app.flickshot.tr
import app.flickshot.update.UpdateState
import kotlin.math.roundToInt

@Composable
fun SettingsPanel(act: MainActivity, prefs: Prefs, update: UpdateState, frame: Long, onClose: () -> Unit) {
    fun set(change: (Prefs) -> Prefs) = act.settings.update(change)

    Box(
        Modifier
            .fillMaxSize()
            // See-through enough to watch the camera zoom and brightness change behind it.
            .background(C.Black.copy(alpha = 0.84f))
            // Swallow taps so they don't reach the game underneath.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("SETTINGS", "RÉGLAGES"), style = T.Big, modifier = Modifier.weight(1f))
                Pill(tr("BACK", "RETOUR"), onClick = onClose)
            }

            Section(tr("FLICK", "FLICK"))
            frame
            val (speed, peak) = act.pipeline.withTracker { it.detector.speed to it.detector.peak }
            val foldPeak = act.pipeline.withTracker { it.detector.foldPeak }
            Text(
                tr(
                    "Flick a few times: the bar must pass the red mark. Move your hand around to aim: it must stay below.",
                    "Fais quelques pichenettes : la barre doit dépasser le trait rouge. Déplace la main pour viser : elle doit rester en dessous.",
                ),
                style = T.Small,
            )
            Spacer(Modifier.height(10.dp))
            FlickMeter(speed, peak, prefs.flickThreshold, Modifier.fillMaxWidth().height(14.dp), foldPeak)
            Spacer(Modifier.height(4.dp))
            Text(
                tr("peak %.1f · fold %.1f (ignored)", "pic %.1f · repli %.1f (ignoré)").format(peak, foldPeak),
                style = T.Small,
            )
            SliderRow(
                label = tr("Trigger", "Déclenchement"),
                value = prefs.flickThreshold,
                range = 3f..14f,
                display = "%.1f".format(prefs.flickThreshold),
                hint = tr("lower = more sensitive", "plus bas = plus sensible"),
            ) { v -> set { it.copy(flickThreshold = v) } }
            Toggle(tr("Ignore fingers folding in", "Ignorer le doigt qui se replie"), prefs.ignoreFolds) { v -> set { it.copy(ignoreFolds = v) } }
            Text(
                tr(
                    "On: only snapping a finger out (or the hand sideways) fires, not the wind-up. Off: any fast finger move fires, a trigger pull too.",
                    "Activé : seul le doigt qui se détend (ou la main sur le côté) tire, pas l'armement. Désactivé : tout mouvement rapide du doigt tire, une gâchette aussi.",
                ),
                style = T.Small,
            )

            Section(tr("AIM", "VISÉE"))
            Choice(
                tr("Aim with", "Viser avec"),
                listOf(
                    tr("THUMB", "POUCE") to AimSource.THUMB,
                    tr("INDEX", "INDEX") to AimSource.INDEX_TIP,
                    tr("PALM", "PAUME") to AimSource.PALM,
                ),
                prefs.aimSource,
            ) { v -> set { it.copy(aimSource = v) } }
            SliderRow(
                label = tr("Camera zoom", "Zoom caméra"),
                value = prefs.zoom,
                range = AimConfig.MIN_ZOOM..AimConfig.MAX_ZOOM,
                display = "×%.2f".format(prefs.zoom),
                hint = tr(
                    "higher = less hand travel to cross the screen, but the hand leaves the camera sooner at the edges",
                    "plus haut = moins de mouvement de main pour traverser l'écran, mais la main sort plus vite du champ sur les bords",
                ),
            ) { v -> set { it.copy(zoom = v) } }

            Section(tr("CAMERA", "CAMÉRA"))
            Choice(
                tr("Camera", "Caméra"),
                listOf(tr("FRONT", "AVANT") to true, tr("BACK", "ARRIÈRE") to false),
                prefs.frontCamera,
            ) { v -> set { it.copy(frontCamera = v) } }
            Toggle(tr("Fastest frame rate (60 fps)", "Cadence max (60 images/s)"), prefs.highFps) { v -> set { it.copy(highFps = v) } }
            Choice(
                tr("Hand model on", "Modèle de main sur"),
                listOf("GPU" to true, "CPU" to false),
                prefs.gpu,
            ) { v -> set { it.copy(gpu = v) } }
            SliderRow(
                label = tr("Camera behind the game", "Caméra en fond"),
                value = prefs.cameraOpacity,
                range = 0f..1f,
                display = "${(prefs.cameraOpacity * 100).roundToInt()} %",
                hint = tr("0 % = black background", "0 % = fond noir"),
            ) { v -> set { it.copy(cameraOpacity = v) } }
            Toggle(tr("Technical info (and the hand's points)", "Infos techniques (et les points de la main)"), prefs.debug) { v -> set { it.copy(debug = v) } }

            Section(tr("GAME", "JEU"))
            Toggle(tr("Fire by touch too", "Tir au toucher aussi"), prefs.touchFire) { v -> set { it.copy(touchFire = v) } }
            Toggle(tr("Sounds", "Sons"), prefs.sound) { v -> set { it.copy(sound = v) } }
            Toggle(tr("Vibrations", "Vibrations"), prefs.haptics) { v -> set { it.copy(haptics = v) } }
            Choice(
                tr("Language", "Langue"),
                listOf("FRANÇAIS" to Language.FRENCH, "ENGLISH" to Language.ENGLISH),
                prefs.language,
            ) { v -> set { it.copy(language = v) } }

            Section(tr("LOCK MODE", "MODE VERROUILLÉ"))
            Toggle(tr("Play with the phone locked", "Jouer téléphone verrouillé"), prefs.lockMode) { v -> set { it.copy(lockMode = v) } }
            Text(
                tr(
                    "Start the game, lock the phone with the power button, then wake the screen: the game shows instead of the lock screen, on black with only the crosshair and faint enemies, and the phone stays locked. A flick starts a game; a tap shows the score and an UNLOCK button. With no hand for 30 s the screen turns off.",
                    "Lance le jeu, verrouille le téléphone avec le bouton marche/arrêt, puis rallume l'écran : le jeu s'affiche à la place de l'écran de verrouillage, sur fond noir avec seulement le viseur et des ennemis à peine visibles, et le téléphone reste verrouillé. Un flick lance une partie ; une touche affiche le score et un bouton DÉVERROUILLER. Sans main pendant 30 s, l'écran s'éteint.",
                ),
                style = T.Small,
            )

            Section(tr("UPDATES", "MISES À JOUR"))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(act.updater.currentVersion, style = T.Body)
                    Text(
                        when (update) {
                            UpdateState.Idle -> ""
                            UpdateState.Checking -> tr("checking…", "vérification…")
                            UpdateState.UpToDate -> tr("up to date", "à jour")
                            is UpdateState.Available -> tr("v${update.remote.versionName} available", "v${update.remote.versionName} disponible")
                            is UpdateState.Downloading -> tr("downloading ${(update.progress * 100).toInt()}%", "téléchargement ${(update.progress * 100).toInt()} %")
                            is UpdateState.Ready -> tr("v${update.remote.versionName} ready to install", "v${update.remote.versionName} prête à installer")
                            is UpdateState.Failed -> update.message
                        },
                        style = T.Small,
                    )
                }
                if (update is UpdateState.Ready) Pill(tr("INSTALL", "INSTALLER"), onClick = { act.updater.install(act) }, accent = true)
                else Pill(tr("CHECK", "VÉRIFIER"), onClick = { act.updater.checkIfDue(force = true) })
            }
            Toggle(tr("Download updates automatically", "Télécharger les mises à jour automatiquement"), prefs.autoUpdate) { v -> set { it.copy(autoUpdate = v) } }

            Spacer(Modifier.height(24.dp))
            Text(
                tr(
                    "Hand tracking: Google MediaPipe Hand Landmarker (21 points), on the phone. Nothing leaves the phone.",
                    "Suivi de la main : Google MediaPipe Hand Landmarker (21 points), sur le téléphone. Rien ne sort du téléphone.",
                ),
                style = T.Small,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(22.dp))
    Text(title, style = T.Label.copy(color = C.Red))
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun SliderRow(label: String, value: Float, range: ClosedFloatingPointRange<Float>, display: String, hint: String, onChange: (Float) -> Unit) {
    Column(Modifier.padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = T.Body, modifier = Modifier.weight(1f))
            Text(display, style = T.Body.copy(color = C.Dim))
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = C.White,
                activeTrackColor = C.Red,
                inactiveTrackColor = C.Outline,
            ),
        )
        Text(hint, style = T.Small)
    }
}

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onChange(!value) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = T.Body, modifier = Modifier.weight(1f))
        // A dot switch: red when on.
        Box(
            Modifier
                .width(44.dp)
                .height(24.dp)
                .clip(RoundedCornerShape(50))
                .background(if (value) C.Red else C.Outline)
                .padding(3.dp),
            contentAlignment = if (value) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(Modifier.size(18.dp).clip(CircleShape).background(C.White))
        }
    }
}

@Composable
private fun <V> Choice(label: String, options: List<Pair<String, V>>, selected: V, onSelect: (V) -> Unit) {
    Column(Modifier.padding(vertical = 8.dp)) {
        Text(label, style = T.Body)
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(C.SurfaceHigh)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            for ((name, v) in options) {
                val on = v == selected
                Box(
                    Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (on) C.White else C.SurfaceHigh)
                        .clickable { onSelect(v) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(name, style = T.Label.copy(color = if (on) C.Black else C.Dim, shadow = null))
                }
            }
        }
    }
}
