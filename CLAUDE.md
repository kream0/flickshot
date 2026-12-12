# FlickShot — notes for Claude

## Working with the owner
- The owner does not do manual steps (GitHub UI, git commands, CI buttons). Do everything
  yourself; if an action truly needs their authorization, send them the exact link.
- They install and update from their phone (a Nothing Phone (4a) Pro): the in-app updater
  follows published releases.
- Sibling projects with the same CI, updater and design: kream0/glyphies, kream0/ytune.

## Releasing
- Bump `VERSION` and push to the working branch: CI tags that commit `vX.Y.Z` and publishes
  the release with `flickshot.apk` + `version.json`. Plain pushes only build a test APK.
- Release when a user-facing change is ready and they asked for it; say which version went out.

## Building
- This sandbox can't reach Google's Maven/SDK hosts (dl.google.com), so Android builds only run
  in GitHub Actions (`.github/workflows/build.yml`). Push, then read the run with `gh api`; the
  "Show compiler errors" step prints errors compactly.
- Toolchain pinned to Google's official MediaPipe hand landmarker sample (AGP 8.13.2,
  Kotlin 2.2.20, Gradle 8.14.3, tasks-vision 1.3.0 which needs minSdk 28, CameraX 1.5.3).
- The hand model is downloaded at build time (pinned SHA-256) into `app/models/` (gitignored).
- The engine (`engine/`) is plain Kotlin: compile it with a standalone kotlinc (GitHub release
  zip of JetBrains/kotlin) plus `/opt/gradle-*/lib/junit-4.13.2.jar` and hamcrest-core, and run
  the tests in `app/src/test` with `org.junit.runner.JUnitCore` before pushing. CI runs them too.

## Design rules
- Every UI string is written in both languages where it's used: `tr("English", "Français")`.
  French is the default.
- Colours from `C` (black, white, greys, one red `#D71921`); Doto for display text, Space Mono
  for labels. Enemies and the cannon are dot-matrix sprites.
- Hand coordinates: the upright camera image as the player sees it (mirrored for the front
  camera), x right / y down, 0..1. Speeds in the detector are in hand lengths per second.
- The front camera fills the screen behind the game. The background and the crosshair (on the
  thumb by default) both go through `ScreenMapping` (`engine/Aim.kt`), and the background is the
  frame the landmarks came from, published with them under the tracker lock: keep it that way
  (no separate CameraX Preview stream, which would drift from the landmarks). The zoom's floor
  is checked in `AimTest` (whole hand in view at the playfield's corners).
- Lock mode: the activity is shown over the keyguard (`setShowWhenLocked`, switched at runtime
  from the pref) while `KeyguardManager.isKeyguardLocked`. There, nothing that matters is
  reachable (no settings, no update install), taps never fire, and the screen is let go after
  30 s without a hand or touch. Apps can't draw over the real lock screen, and the camera stops
  with the screen.
- A pref whose meaning or default changes gets a new SharedPreferences key (0.2 moved to
  `aimSource2`, `zoom`, `cameraOpacity`), since `save()` writes every key.
- Hand tracking quality can't be tested here: when tuning the flick, change the engine, add a
  JVM test that reproduces the case, and ask the owner for the debug overlay values
  (Settings → Technical info) when something feels off on the phone.
