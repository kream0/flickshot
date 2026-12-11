<h1 align="center">FlickShot</h1>

<p align="center">A 2D shooter you play with your hand in the air: aim with your palm, <b>flick</b> your index finger to fire. Hand tracking runs on the phone with Google's MediaPipe Hand Landmarker. Built for the Nothing Phone (4a) Pro, styled after Nothing OS (black, white dots, one red).<br>
<b><a href="https://github.com/kream0/flickshot/releases/latest/download/flickshot.apk">Download the latest APK</a></b> · Android 9.0+ · arm64</p>

> First version: a proof of concept to find out how well a camera can read a flick and what it feels like to play that way.

## Play

1. Stand the phone up (or hold it in one hand), screen facing you, 40–60 cm away.
2. Raise your other hand in front of the front camera: the crosshair follows your **palm**.
3. **Flick** to fire: a pichenette of the index finger (fold it under the thumb, snap it out), or a quick snap of the wrist. The shot goes where the crosshair was *before* the flick, so the flick itself doesn't spoil your aim.

Enemies scroll down from the top; each one that reaches the dotted line at the bottom costs a life (3 lives). A shot is instant and snaps onto the nearest enemy close to the crosshair (red brackets show which one). Consecutive hits raise the multiplier (×2 every 5 hits, up to ×5); a miss resets it. The game speeds up over about a minute. Drones take one hit, weavers sway, brutes take three.

Everything is hands-free: a flick starts the game and restarts it after a game over. If the hand leaves the camera, the game pauses until it comes back. Without camera access the game is played by touch.

## Settings

The **⋯** button (top right) pauses the game and opens the settings:

- **Flick → Trigger:** the speed a fingertip must reach to fire. The meter above it shows your fingertip speed live, with your peak and the trigger as a red mark: flick a few times, the bar must pass the mark; move your hand around to aim, it must stay below.
- **Aim → Hand travel:** how much of the camera image covers the screen (less = smaller hand movements). The camera preview shows that area as a frame. **Aim with:** palm (steadier) or index fingertip (finer).
- **Camera:** front or back, fastest frame rate (60 fps where the camera allows it: a flick lasts about 60 ms, so more frames make it easier to catch), hand model on GPU or CPU, camera preview, technical info (camera fps, hand results per second, inference time, live flick meter).
- **Game:** fire by touch too, sounds, vibrations, language (French by default, or English).
- **Updates.**

## How the flick is detected

MediaPipe returns 21 points per hand for every camera frame. The detector (`engine/FlickDetector.kt`) follows the index and middle fingertips **relative to the wrist**, divided by the size of the hand (wrist to middle knuckle, or across the knuckles when the hand points at the camera):

- moving the whole hand to aim, or towards / away from the camera, leaves those vectors unchanged: no shot;
- a finger snapping, or the hand snapping from the wrist, moves them fast: when that speed (in hand lengths per second, measured over ~70 ms) passes the trigger, it fires;
- one flick = one shot: the hand must calm down (and 200 ms pass) before the next, and a fast move back in the opposite direction (the finger returning) is ignored;
- a gap of up to 160 ms in tracking (motion blur mid-flick) is bridged; jumps faster than any hand (tracking glitches) are ignored;
- the shot is aimed where the crosshair was when the motion started.

The crosshair is smoothed with a 1€ filter (steady when still, no lag when sweeping). The engine is plain Kotlin and tested on the JVM with a synthetic hand (`app/src/test`): still hand with jitter, slow drift, fast aiming sweeps, the hand coming closer, slow finger curls → no shot; pichenette at 30 and 60 fps, slower snap, wrist flick, tracking lost mid-flick → exactly one shot; flick + quick rebound → one shot; two flicks → two.

## How it works

| Piece | Where |
| --- | --- |
| Flick detection, aim filter and mapping | `engine/FlickDetector.kt`, `engine/Aim.kt`, `engine/Hand.kt` |
| Game (enemies, waves, aim assist, score) | `engine/Game.kt` |
| Camera → MediaPipe (CameraX RGBA frames, upright and mirrored, live-stream mode, GPU with CPU fallback, 60 fps when available) | `hand/HandPipeline.kt` |
| Drawing (dot-matrix sprites, crosshair, tracers) | `ui/Render.kt` |
| Screens, HUD, camera preview with landmarks, settings | `ui/App.kt`, `ui/SettingsPanel.kt` |
| Sound effects (synthesised at start-up, no audio files) and vibrations | `fx/Sfx.kt` |
| Self-updater | `update/Updater.kt` |

The hand model (`hand_landmarker.task`, Apache 2.0) isn't in the repo: the build downloads it from Google's MediaPipe model bucket and checks its SHA-256. Fonts: Doto and Space Mono (OFL, see `licenses/`).

## Privacy

No account, no ads, no analytics. Camera frames are processed on the phone and never stored or sent. The only network call is the update check on GitHub.

## Updates and releases

The app follows **published releases**: when you open it, it checks the latest release, downloads a newer APK in the background (checking its SHA-256 against `version.json`) and offers to install it.

To release, set `VERSION` to e.g. `0.2.0` and push: CI tags the commit `v0.2.0` and publishes the release with `flickshot.apk` + `version.json` (versionCode `v1.2.3` → `1002003`). A release can also come from a `vX.Y.Z` tag, a release published in the GitHub UI, or running the *Build APK* workflow by hand. Other pushes only build a test APK (in the run's artifacts, version `0.dev.<run>`).

Builds are signed with the public dev key in `keystore/` unless the repository has the `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` secrets.
