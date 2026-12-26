# Siegeweave Forge

A local Android design study based on `hoford/siegeweave` at `6fb0c35`. It runs the same campaign, simulation, opponents and input handling. The original author’s ships, cores, minerals, buildings, units, sound effects and their animation data are unchanged.

![Forge main menu on Android](docs/forge/title.webp)

## Play it

1. Copy [Siegeweave-Forge-4.5.apk](https://github.com/Jason-Hoford/siegeweave/releases/download/forge-v0.0.1-4.5/Siegeweave-Forge-4.5.apk) from the release page to an Android 8.0 or newer device. Install only a copy from a trusted source. Android may ask whether the particular file manager can install apps.
2. Launch **Siegeweave Forge**, identified by a blue ship over an orange sun. Choose **Play Solo → First Outpost → Start**. The original app and existing saves remain separate.
3. Fly with the left thumb. Tow a mineral to the refinery, then select a Sentinel, place it, upgrade it and launch a wave. Check how quickly you can tell what you own and what you can afford. Try changing Particle effects in Settings.
4. For co-op, use this same build on both devices. The original Bluetooth host and join flow is still available. Paired-phone testing remains open.

The local build uses the Android development key and has debugging disabled. It is intended for private testing. Matching package and signing key are needed for in-place updates. Removing Forge also removes its local campaign progress.

## What changed

![Campaign with live-data map prints](docs/forge/campaign.webp)

**Menus.** The title and campaign have original AI-generated illustrations, optimized to two JPEGs totaling about 487 KB. Android places one decorative image behind the current menu. The interactive layer, including buttons, text, icons, meters and the seven miniature maps, stays in RemoteCompose. The menu generator reads each mission grid at build time. Locks and completion marks use the existing campaign variables.

![First Outpost briefing](docs/forge/briefing.webp)

**Equipment.** Icon and name are paired in the briefing, build tray and army tray. The health bars have ten divisions, the results have team headings and the settings panel keeps each switch near its label. The small-screen tutorial leaves room for the minimap. The joystick uses the same center, radius and input response as before.

![First Outpost on Android](docs/forge/outpost.webp)

**Terrain.** First Outpost uses worn deck panels, vents and caution markings. The Bend and Crosswind use moss, olive ground and limestone. Counterstrike and The Divide use blue or teal ice. Relay Junction and Twin Foundries use violet fissures. The shader uses the original terrain distance channels, with added directional lighting and a distinct landing pad. Each picture is baked once per map and rebuilt if the rendering context is lost. The original fallback path remains.

![Twin Foundries on Android](docs/forge/foundries.webp)

**Combat.** Engine light follows the live RemoteCompose ship on the UI thread. A small pooled Android view draws the light and shadow at the same position and angle as its actor. Core lights, stationary ore halos, a traveling tow pulse, stronger shot cores and impact flares use the libGDX renderer. The environmental particles follow the existing particle setting. The original path dots, range display and build validity cues remain. There are no additional predictions or placement suggestions.

![Level two Sentinel after a manual upgrade](docs/forge/upgrade.webp)

## Source guide

| Area | Entry point |
| --- | --- |
| Separate ID, label, icon and signing | `app/build.gradle.kts` and `app/src/forge/res` |
| Menu background and phone layout | `app/…/GameUi.kt`, `app/src/main/res/drawable-nodpi` |
| Interactive documents and actions | `ui-rc/tools/build-docs.mjs` |
| Engine light on the ship's frame | `ui-rc/…/CharacterLayer.kt` |
| Terrain, shadows, particles, shots, map surround | `render/…/Terrain.kt`, `WorldRenderer.kt`, `MatchScreen.kt` |
| Shared drawing atlas and precomputed 48-segment rings | `render/…/RenderAssets.kt`, `RingMesh.kt` |
| Mask classification and continuous ring geometry | `render/src/test/…/TerrainTest.kt`, `RingMeshTest.kt` |

## Build from source

Use the SDK, RemoteCompose player and compiler setup described in the [project README](README.md). With those local dependencies in place, run from the project root on Windows.

```powershell
.\gradlew.bat format
.\gradlew.bat build :app:assembleForge
adb install -r app/build/outputs/apk/forge/app-forge.apk
adb shell am start -S -W -f 0x10008000 -n io.github.hoford.siegeweave.forge/io.github.hoford.siegeweave.app.MainActivity
```

The Forge package suffix is independent of the activity class. For a repeatable way to inspect the last map without unlocking anything in the campaign, append `--ei mission 7 --ez autoplay true --ei speed 1 --es difficulty normal` to the launch command. Each run uses a new seed. Autoplay does not earn campaign victories.

## Verification

The complete Gradle build passed, including module checks, lint, formatting and 47 unit tests. The APK signature was verified. No source under `sim`, `content`, `ai`, `net` or `assets` changed relative to the base commit. The Android 36.1 emulator was used in landscape at 1600 × 720 and 1280 × 720. The narrower screen was checked during iteration. Manual taps covered the campaign, settings, pause, starting a match, building, upgrading and recycling a Sentinel.

The final APK completed all seven bot matches at normal difficulty and 1× speed on the 1600 × 720 emulator. The tablet check opened all seven briefings at 1536 × 960. Use landscape orientation. At tablet density the emulator initially opened in portrait, cropping the illustration. A physical rotation to landscape is recommended. Returning from the Android Home screen left a solo match paused, and tapping Resume advanced the same match again. This passed in both Twin Foundries and Relay Junction, with particles enabled and disabled respectively.

### Normal speed, final build

| Mission | Speed | Result | Game time | Core HP, allies / rival | Peak units | Peak structures | Median fps | Low fps |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1  First Outpost | 1× | Win | 8:18 | 75 / 0 | 189 | 56 | 43.0 | 27.2 |
| 2  The Bend | 1× | Win | 7:10 | 1405 / 0 | 266 | 77 | 24.5 | 8.2 |
| 3  Counterstrike | 1× | Win | 8:29 | 388 / 0 | 234 | 86 | 23.3 | 7.4 |
| 4  Crosswind | 1× | Loss | 6:57 | 0 / 359 | 143 | 61 | 24.1 | 8.1 |
| 5  The Divide | 1× | Win | 11:36 | 1260 / 0 | 362 | 68 | 18.7 | 5.6 |
| 6  Relay Junction | 1× | Win | 10:41 | 781 / 0 | 202 | 86 | 19.5 | 7.3 |
| 7  Twin Foundries | 1× | Loss | 6:51 | 0 / 1020 | 234 | 67 | 20.1 | 4.9 |

These are samples from the game's five-second log, including screen capture overhead. Peaks refer to the highest sampled counts. Median and low are the median and minimum of interval frame rates during active play, excluding the first interval and the result screen. They are not individual frame times. The emulator can slow noticeably under load. These numbers are not a physical-phone benchmark or a controlled comparison of builds.

### Accelerated run, earlier playtest

| Mission | Speed | Result | Game time | Core HP, allies / rival | Peak units | Peak structures | Median fps | Low fps |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1  First Outpost | 2× | Win | 5:48 | 880 / 0 | 90 | 45 | 44.8 | 21.2 |
| 2  The Bend | 2× | Loss | 16:13 | 0 / 214 | 795 | 90 | 34.8 | 22.4 |
| 3  Counterstrike | 2× | Loss | 9:59 | 0 / 973 | 229 | 90 | 40.8 | 21.6 |
| 4  Crosswind | 2× | Win | 7:15 | 78 / 0 | 143 | 65 | 44.5 | 16.3 |
| 5  The Divide | 2× | Win | 10:50 | 801 / 0 | 353 | 67 | 35.3 | 20.1 |
| 6  Relay Junction | 2× | Win | 15:23 | 1200 / 0 | 387 | 83 | 28.9 | 6.9 |
| 7  Twin Foundries | 2× | Win | 10:04 | 723 / 0 | 454 | 75 | 18.2 | 4.2 |

This pass preceded the launcher icon and ring batching changes. The recordings show real matches in the Android app. Differences in the outcome are expected because the seeds and match conditions differ. The 2× results cannot establish a performance improvement.

In a separate check, the desktop simulator ran the same 84 scenarios on the original revision and Forge. All outcomes and final state hashes matched across seven missions, three difficulties, two seeds and one- and two-player bot configurations.

### Open checks

Test both Bluetooth roles on actual devices, confirm the menu fits with display cutouts and large system font settings, and profile a long game on a lower-end phone. The playtest is signed locally with a development key.
