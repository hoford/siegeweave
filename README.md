# Siegeweave Forge

**[Download the Android APK (5 MB)](https://github.com/Jason-Hoford/siegeweave/releases/download/forge-v0.0.1-4.5/Siegeweave-Forge-4.5.apk)** · [Watch the 20-second comparison](https://github.com/Jason-Hoford/siegeweave/releases/download/forge-v0.0.1-1/Before-and-after.mp4) · [Gameplay at normal speed](https://github.com/Jason-Hoford/siegeweave/releases/download/forge-v0.0.1-1/Real-Time.mp4)

## Forge 4.5 · Controller update

Install the APK above over the previous Forge test build to keep your progress. **Both phones need Forge 4.5 for co-op.**

| Default controls | Action |
| --- | --- |
| X / Square | Open Army, then press again to deploy |
| Y / Triangle | Inspect a structure or choose and confirm production |
| LB / RB | Cycle buildings, troop types or 25%, 50% and 100% deployment |
| RT / R2 | Build under the ship |
| LT / L2 | Upgrade the friendly structure under the ship |
| A / Cross · B / Circle | Select at cursor · Cancel |

**Check X and Y** in Settings → Controller. Press X and watch Button Check. If it reads Y, select Match X and press the physical X once. Tap any two rows to swap actions. [Full controller guide](docs/GAMEPAD.md)

![Controller assignments, triggers and stick settings](docs/forge/controller-45.png)

**Deploy from the battlefield.** The preview shows how many troops can leave reserve given the space on the field. Press X again to send them or B to cancel. On touch, tap Army and then a percentage.

**Change production.** Fly over a fabricator, press Y and browse unlocked troops with LB or RB. The preview and troop cards use the current factory speed. Press Y again to confirm. Changing types restarts production.

## Planning and mining

**Draw before Ready.** In the solo briefing or co-op lobby, drag directly on the map. Your routes appear in teal and your partner’s in gold. Tap to mark a spot. Undo removes your last stroke. Clear Mine leaves your partner’s marks intact. Plans are temporary and disappear when you start or switch maps.

![Sketching a route in Counterstrike before starting](docs/forge/plan.png)

**Fly within 1.2 tiles of landed ore.** It pulls in over half a second and trails behind you. Tow it to a friendly refinery with space to unload automatically. Both sides have the same pickup range and earn the same Flux for equivalent ore and refinery tiers. Starting funds and passive income still depend on difficulty.

**Adjust steering.** Settings now offers a larger joystick and higher sensitivity. The stick stays anchored while you drag. Steering cancels older unsent build destinations. Tapping the idle joystick no longer queues a building under your finger.

**Check the Field Guide** from the title screen or Pause. All six troops and eight structures have strengths and weaknesses. Combat animations and troop damage are unchanged.

![Troop matchups](docs/forge/field-guide.png)

### Campaign strategy and balance

[Read the solo and co-op guide for all seven missions](docs/CAMPAIGN-GUIDE.md) for opening purchases, attack timing, tower counters and ways to split duties.

**Stuck on Counterstrike?** You start with a refinery. Put two Sentinels where their fire overlaps, leave a gap in the barriers and place a Drag Field ahead of it. Breakers slow on the approach and drill at full speed once they reach a wall.

The current source gives the rival an opening delay of 8 seconds on Easy, 6 on Normal and 4 on Hard. Starting Flux and passive income are tuned separately for solo and co-op. Both phones need matching game content. These changes require a new build and are not in the linked 4.5 APK.

[Campaign simulation results](docs/CAMPAIGN-BALANCE.md) · [Structure matchups](docs/forge/structures.png) · [Controller guide](docs/GAMEPAD.md)

## Play together


Install the same APK on both phones. Choose **Host Game** on one and **Join Game** on the other. Start with **Wi-Fi** on the same trusted home network. Tap the room with the matching number, compare the six digits and accept on the host. If the list is empty, enter the address shown on the host, including the port.

**No router?** Choose **Bluetooth** on both. Allow nearby devices, let the host be visible and select the host’s phone. The host can renew visibility without leaving the waiting screen.

[Two-phone checklist and troubleshooting](docs/COOP-PLAYTEST.md) · [What changed and how we tested it](docs/COOP-TESTS.md)

<img src="docs/coop/connection.png" width="560" alt="Android connection choices for local Wi-Fi or nearby Bluetooth">

## Install and play solo

This visual fork of [hoford’s Siegeweave](https://github.com/hoford/siegeweave) keeps the original gameplay and animated artwork.
Open the APK on Android 8 or newer, then choose **Siegeweave Forge → Play Solo → First Outpost** in landscape.
This development-signed playtest installs alongside the original with separate progress.

[Release and checksum](https://github.com/Jason-Hoford/siegeweave/releases/tag/forge-v0.0.1-4.5) · [Screenshots, build instructions and test notes](FORGE.md)

![Forge running First Outpost on Android](docs/forge/outpost.webp)

A swarm-and-maze strategy game for Android, for one or two players, in the spirit of *Comet Crash*. Fly a ship, tow
minerals to refineries, build towers that bend the enemy's road, let fabricators fill a reserve, then launch the
swarm at the rival's core. Play alone against the rival, or with a friend on a second phone sharing one base.

The design is in [`Siegeweave_Development_Plan.md`](Siegeweave_Development_Plan.md); where the game differs from it
is listed in [`CLAUDE.md`](CLAUDE.md). The engine follows Red Signal's.

## Build and run

You need a JDK (17 or newer), the Android SDK, Node.js and Python 3. `local.properties` holds three paths:
`sdk.dir`, `androidx.repo` (a local Maven repository with the RemoteCompose player) and `rc.tool` (`rc.mjs`, the
RemoteCompose compiler). Red Signal's README says how to make the last two.

    ./gradlew build                      # everything, with tests, lint and format checks
    ./gradlew :app:installDebug          # put it on a phone or emulator

Extras for `adb shell am start -n io.github.hoford.siegeweave/.app.MainActivity`:

| Extra | Does |
|---|---|
| `--ei mission 7` | starts that mission at once |
| `--es difficulty easy` | `easy`, `normal` or `hard` |
| `--ez autoplay true` | a bot plays your ship |
| `--ei speed 4` | 1 to 4, solo only |
| `--ez unlock true` | opens every mission |
| `--es coop host --ei tcp 27183` | debug builds: hosts over TCP instead of Bluetooth |
| `--es coop join --ei tcp 27183 --es tcpHost 10.0.2.2` | debug builds: joins over TCP |

## Xbox and PS4 controllers

Pair a Bluetooth Xbox controller or DualShock 4 in Android Settings. In a build from this checkout, move either stick in the menus to reveal the cyan cursor. The linked Forge 4.5 APK includes these controls.

Open **Settings → Controller** from the title or pause menu. Select two buttons to swap their actions. Tap the flight or cursor control to invert its vertical axis independently. Changes save automatically. **Reset Defaults** restores normal vertical movement and these assignments.

| Xbox | PS4 | Default action |
| --- | --- | --- |
| Left stick | Left stick | Fly during play |
| Right stick | Right stick | Move the cursor |
| A | Cross | Tap at the cursor, including menus, build buttons and map tiles |
| B | Circle | Cancel a choice or go back |
| X | Square | Open Army or confirm deployment |
| Y | Triangle | Interact with a structure or confirm production |
| LB / RB | L1 / R1 | Cycle structures, troops or deployment percentages |
| LT | L2 | Upgrade the friendly structure under your ship |
| RT | R2 | Build under your ship |
| Menu | Options | Pause or resume |

For building, select a structure and then click a tile. Use touch for drag, pinch and long-press gestures. Android permission prompts and connection dialogs use the phone’s normal controls.

## How to play

- Left thumb: put it down anywhere on the left and fly.
- Fly within 1.2 tiles of a landed mineral to collect it automatically, then tow it to a refinery.
- Tap something in the build bar, then tap or drag on the map. Your ship flies over and builds.
- Tap a structure for its card: upgrade, recycle, or choose what a fabricator makes.
- Open **Army**, choose which troops to include, then send 25%, 50% or all.
- Drag the right side to look round, pinch to zoom, hold to ping the map for your partner.

Dots show the route each side's swarm will take. You can bend it but never close it.

## Changing things

- Numbers: `content/*.json`. Maps: the `grid` in `content/missions/*.json`.
- Art: SVGs in `assets/art/Siegeweave_SVG_Assets`, then `python3 assets/tools/build_art.py` (and `build_icon.py` for
  the launcher icon). `assets/art/ART_BRIEF.md` says what each file must contain.
- Sounds: `assets/tools/gen_sfx.py`. Panels and menus: `ui-rc/tools/build-docs.mjs`.
- Balance: `./gradlew -q :headless:installDist && headless/build/install/headless/bin/headless --balance --seeds 20`
