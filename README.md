<h1 align="center">FlickShot</h1>

<p align="center">A 2D shooter you play with your hand in the air, over the front camera's image: the crosshair sits on your <b>thumb</b>, <b>flick</b> your index finger to fire. Hand tracking runs on the phone with Google's MediaPipe Hand Landmarker. Built for the Nothing Phone (4a) Pro, styled after Nothing OS (black, white dots, one red).<br>
<b><a href="https://github.com/kream0/flickshot/releases/latest/download/flickshot.apk">Download the latest APK</a></b> · Android 9.0+ · arm64</p>

> First version: a proof of concept to find out how well a camera can read a flick and what it feels like to play that way.

## Play

1. Stand the phone up (or hold it in one hand), screen facing you, 40–60 cm away.
2. Raise your other hand in front of the front camera, palm towards the screen. The camera fills the screen behind the game, like a mirror, and the crosshair sits on your **thumb** as you see it there.
3. **Flick** to fire: a pichenette of the index finger (fold it under the thumb, snap it out), or a quick sideways snap of the hand from the wrist. Folding the finger in doesn't fire; snapping it out does. The shot goes where the crosshair was just *before* the flick, so the flick itself doesn't spoil your aim.

Enemies scroll down from the top; each one that reaches the dotted line at the bottom costs a life (3 lives). A shot is instant and snaps onto the nearest enemy close to the crosshair (red brackets show which one). Consecutive hits raise the multiplier (×2 every 5 hits, up to ×5); a miss resets it. The game speeds up over about a minute. Drones take one hit, weavers sway, brutes take three.

Everything is hands-free: a flick starts the game and restarts it after a game over. If the hand leaves the camera, the game pauses until it comes back. Without camera access the game is played by touch.

## Lock mode

Settings → **Lock mode → Play with the phone locked**. Start the game, lock the phone with the power button, then wake the screen: instead of the lock screen, the game shows on a black screen with only the crosshair and faint enemies (and faint shots). The phone stays locked: no notifications or apps, and swiping home or pressing back brings back the real lock screen.

- A flick starts and restarts games as usual. A tap never fires there (the phone may be touched by accident): it shows the score, the lives and an **UNLOCK** button for a few seconds (the system then asks for the fingerprint or PIN, and the game carries on unlocked). The score also shows at the end of a game.
- Settings, the technical info and update installs wait until the phone is unlocked.
- With no hand and no touch for 30 s, the screen is allowed to turn off as usual (the camera stops with it).

Android doesn't let an app draw on top of the real lock screen, and the camera can't run with the screen off: the game *replaces* the lock screen while the phone stays locked, and "black" is a lit screen drawing black (almost nothing lit on an OLED screen).

## Settings

The **⋯** button (top right) pauses the game and opens the settings:

- **Flick → Trigger:** the speed a fingertip must reach to fire. The meter above it shows your fingertip speed live, with your peak and the trigger as a red mark: flick a few times, the bar must pass the mark; move your hand around to aim, it must stay below. The thin dark bar under it is a finger folding in, which never fires.
- **Flick → Ignore fingers folding in** (on by default): only snapping a finger out, or the hand sideways, fires; the wind-up of a pichenette doesn't. Off, any fast finger move fires, a trigger-pull curl or a hand snapping towards the screen too (but so can the wind-up).
- **Aim → Aim with:** thumb (the default), index fingertip or palm. **Camera zoom:** how much the camera image is enlarged to fill the screen, and the hand with it. Higher = less hand travel to cross the screen, but the hand leaves the camera's view sooner at the edges (×1.55 by default: in a simulation with a typical front camera's field of view, a whole hand stays in view down to about 40 cm with the thumb in any corner of the playfield; not yet checked on the phone).
- **Camera:** front or back, fastest frame rate (60 fps where the camera allows it: a flick lasts about 60 ms, so more frames make it easier to catch), hand model on GPU or CPU, **camera behind the game** (brightness of the camera image, 60 % by default, 0 % = black background), technical info (camera fps, hand results per second, inference time, live flick meter, and the hand's 21 points drawn over the camera image).
- **Game:** fire by touch too, sounds, vibrations, language (French by default, or English).
- **Lock mode:** play with the phone locked (see above).
- **Updates.**

## How the flick is detected

MediaPipe returns 21 points per hand for every camera frame. The detector (`engine/FlickDetector.kt`) follows the index and middle fingertips **relative to the wrist**, divided by the size of the hand (wrist to middle knuckle, or across the knuckles when the hand points at the camera):

- moving the whole hand to aim, or towards / away from the camera, leaves those vectors unchanged: no shot;
- a finger snapping out, or the hand snapping sideways from the wrist, moves them fast: when that speed (in hand lengths per second, measured against the newest frame at least 50 ms old, so a low frame rate doesn't let jitter through) passes the trigger, it fires;
- a finger folding in (the wind-up of a pichenette) doesn't: a fingertip moving mostly towards the wrist, or a finger bending fast, is ignored;
- one flick = one shot: the hand must calm down (and 200 ms pass) before the next, and a fast move back in the opposite direction (the finger returning) is ignored;
- a gap of up to 160 ms in tracking (motion blur mid-flick) is bridged; jumps faster than any hand (tracking glitches) are ignored;
- the shot is aimed where the crosshair was when the motion started (at most 150 ms earlier), so the thumb jumping as the index lets go of it doesn't move the shot.

The camera image and the crosshair go through the same mapping (`ScreenMapping` in `engine/Aim.kt`): the image fills the screen without stretching, magnified by the zoom, and the thumb's point in the image lands on the screen where the image shows the thumb. The background is the very frame the landmarks were found in, published with them, so the video and the crosshair stay in step. The crosshair is smoothed with a 1€ filter, tuned so it stays on the thumb in the image: steady when still, and less than 5 % of the screen width behind when the thumb crosses the screen in a second. The engine is plain Kotlin and tested on the JVM with a synthetic hand whose fingers fold at three joints (`app/src/test`): the crosshair on the thumb where the screen shows it, the whole hand staying in view at the playfield's corners at the default zoom, the crosshair keeping up with a thumb sweeping across or down the screen and holding still on a still one, the thumb springing back as the index lets go without moving the shot; still hand with jitter (also at 15–25 fps with uneven frame timing, and with very noisy depth), slow drift, fast aiming sweeps, the hand coming closer, finger folds → no shot; pichenette at 15 to 60 fps, slower snap, wrist flick, hand seen edge-on, tracking lost mid-flick, quick wind-up then snap → exactly one shot, at the snap; flick + quick rebound → one shot; two flicks → two.

**Technical info** is on by default in this first version: the camera frame rate, hand results per second, inference time, GPU/CPU, and the flick meter (with the peak held for a couple of seconds) are what's needed to tune the trigger on a real phone.

## How it works

| Piece | Where |
| --- | --- |
| Flick detection, aim filter and mapping | `engine/FlickDetector.kt`, `engine/Aim.kt`, `engine/Hand.kt` |
| Game (enemies, waves, aim assist, score) | `engine/Game.kt` |
| Camera → MediaPipe (CameraX RGBA frames about 800×600, upright and mirrored, live-stream mode, GPU with CPU fallback, 60 fps when available; each frame published with its landmarks) | `hand/HandPipeline.kt` |
| Drawing (camera background, dot-matrix sprites with dark halos, crosshair, tracers, hand points) | `ui/Render.kt` |
| Screens, HUD, settings, lock mode (shown over the lock screen with `setShowWhenLocked`) | `ui/App.kt`, `ui/SettingsPanel.kt`, `MainActivity.kt` |
| Sound effects (synthesised at start-up, no audio files) and vibrations | `fx/Sfx.kt` |
| Self-updater | `update/Updater.kt` |

The hand model (`hand_landmarker.task`, Apache 2.0) isn't in the repo: the build downloads it from Google's MediaPipe model bucket and checks its SHA-256. Fonts: Doto and Space Mono (OFL, see `licenses/`).

## Privacy

No account, no ads, no analytics. Camera frames are processed on the phone and never stored or sent. The only network call is the update check on GitHub.

## Updates and releases

The app follows **published releases**: when you open it, it checks the latest release, downloads a newer APK in the background (checking its SHA-256 against `version.json`) and offers to install it.

To release, set `VERSION` to e.g. `0.2.0` and push: CI tags the commit `v0.2.0` and publishes the release with `flickshot.apk` + `version.json` (versionCode `v1.2.3` → `1002003`). A release can also come from a `vX.Y.Z` tag, a release published in the GitHub UI, or running the *Build APK* workflow by hand. Other pushes only build a test APK (in the run's artifacts, version `0.dev.<run>`).

Builds are signed with the public dev key in `keystore/` unless the repository has the `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` secrets.
