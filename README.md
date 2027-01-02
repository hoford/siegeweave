# Siegeweave Forge

## Forge 5.4 · Shared map and spectators

Choose **TWO PILOTS** for two pilots on one screen. With two controllers, each pilot has a separate Flight panel. **Wi-Fi viewers** starts on in the briefing and host lobby. Switch it off on untrusted networks. The host can also stop sharing from Pause. Up to three viewers can use **WATCH** on the same trusted network. [Shared play, controls and host load](docs/SHARED-PLAY.md)

## Forge 5.4 · Match recordings

The Forge playtest saves one compressed action log per match on the solo or host device. For co-op, install the same 5.4 build everywhere and let guests know the host records all seats. The files stay local until copied. [Download, replay and review matches](docs/MATCH-REVIEW.md).

## Pilot powers

Tap **Powers** beside Army, then choose Overdrive, Shield, Gravity or EMP. On a controller, click the left stick to open and cycle, then click the right stick to activate. Each pilot recharges independently in 90 seconds. [Power tactics](docs/CAMPAIGN-GUIDE.md#pilot-powers) · [Balance checks](docs/CAMPAIGN-BALANCE.md)

Build the unlocked playtest with `./gradlew -PopenCampaign=true :app:assembleForge`. Use the same 5.4 build on every device. The new co-op commands require protocol 4.

## Previous release · Forge 5.2

**[Download the Android APK](https://github.com/Jason-Hoford/siegeweave/releases/download/forge-v0.0.1-5.2/Siegeweave-Forge-5.2.apk)** · [Release notes and checksum](https://github.com/Jason-Hoford/siegeweave/releases/tag/forge-v0.0.1-5.2) · [21-mission strategy guide](docs/CAMPAIGN-GUIDE.md)

For the archived release, install 5.2 on every phone in the room. Keep your current Forge installation in place when updating so your saves stay on the phone. This playtest uses a development signing key.

### Play together over Wi-Fi

![Android host menu with two and three-player Wi-Fi rooms](docs/coop/pick52.png)


1. Connect every phone to the same trusted home Wi-Fi network.
2. One person taps **Host** and chooses **Wi-Fi / 2 players** or **Wi-Fi / 3 players**, counting the host.
3. Each guest taps **Join → Wi-Fi / Find a room** and selects the same room. If discovery is unavailable, enter the full address and port shown on the host.
4. The host compares each six-digit number with the corresponding guest and accepts each separately. The first guest in a trio waits while the second joins.
5. Pick a mission, sketch a plan and tap **Ready** on each phone. Check the ready count. All three pilots share the core, Flux and army reserve. The third ship starts between the other two.

Bluetooth still supports two players. If only two people are available, choose a two-player room from the start. [Connection tips and test checklist](docs/COOP-PLAYTEST.md)

### Final Flight and the workshop

![Ember shown in the Android workshop](docs/forge/workshop-51.png)

### What to try

- **Campaign** keeps the existing three-set selector, all 21 missions, gates, blue lava and the expanded roster from [the upstream campaign update](https://github.com/hoford/siegeweave/commit/56d82af). First Light, Rift Circuit and Ashen Stars use the same battle rules as that update.
- **Field Guide** opens a workshop. Select a troop or structure to see its artwork, stats, role, strengths and weaknesses. Controls and Strategy are still available in the top tabs.
- **Settings** opens the cockpit. Open Controller and press a face button to light it on the diagram. Tap two assignments to swap them. Match X still handles pads with reversed labels.
- **Co-op** opens a launch bay with the connection choices on the left. Two-player matches retain the original lockstep scheduling.
- **Briefing and Pause** keep the actual map visible. Counterstrike uses an ice backdrop behind its briefing card. Pausing dims the battlefield and softens it when Android can capture the game surface.
- **After the battle** watch the core fall, then compare both teams as the counters roll up. Victory has a 14-second soundtrack tied to Sound effects. Tap to skip or use Back during playback. The host still chooses the next mission in co-op.

The team score adds 1 point per Flux mined, 10 per enemy unit destroyed and 25 per structure built. Launches and ship losses are shown for context. This score is for display only. Campaign progress is recorded before the animation and skipping preserves the totals.

### 21-mission campaign

Build with `./gradlew :app:assembleForge`. Install `app/build/outputs/apk/forge/app-forge.apk` on **all** devices for co-op. Install over 4.6 with the same signing key to keep campaign progress. Wins on Relay Junction and Twin Foundries move to missions 9 and 16. New missions unlock as you win the preceding battle.

For playtesting, build with `./gradlew -PopenCampaign=true :app:assembleForge`. The unlocked APK opens all 21 missions in solo and for the co-op host on every launch. It records actual wins only. Reinstall a standard Forge build to restore normal progression.

Choose a set on the campaign screen. Each introduces a new troop, with up to six types available in any battle.

| Set | Missions | What to watch for |
| --- | --- | --- |
| First Light | 1–7 | Darts accelerate in hostile Drag Fields. Watch the exits of matching gates. |
| Rift Circuit | 8–14 | Menders repair nearby troops. Watch the countdown before launching across blue lava. |
| Ashen Stars | 15–21 | Ember bombers attack turrets. Cover the direct flight path while defending ground detours. |

**[Archived Forge 4.5 APK (5 MB)](https://github.com/Jason-Hoford/siegeweave/releases/download/forge-v0.0.1-4.5/Siegeweave-Forge-4.5.apk)** · [Watch the 20-second comparison](https://github.com/Jason-Hoford/siegeweave/releases/download/forge-v0.0.1-1/Before-and-after.mp4) · [Gameplay at normal speed](https://github.com/Jason-Hoford/siegeweave/releases/download/forge-v0.0.1-1/Real-Time.mp4)

## Controller setup

![Android controller check with X highlighted](docs/forge/controller-51.png)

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

**Draw before Ready.** In the solo briefing or co-op lobby, drag directly on the map. Your routes appear in teal and the other pilots’ in gold and violet. Tap to mark a spot. Undo removes your last stroke. Clear Mine leaves your partner’s marks intact. Plans are temporary and disappear when you start or switch maps.

![Sketching a route in Counterstrike before starting](docs/forge/plan.png)

**Fly within 1.2 tiles of landed ore.** It pulls in over half a second and trails behind you. Tow it to a friendly refinery with space to unload automatically. Both sides have the same pickup range and earn the same Flux for equivalent ore and refinery tiers. Starting funds and passive income still depend on difficulty.

**Adjust steering.** Settings now offers a larger joystick and higher sensitivity. The stick stays anchored while you drag. Steering cancels older unsent build destinations. Tapping the idle joystick no longer queues a building under your finger.

**Check the Field Guide** from the title screen or Pause. Compare all nine troops and eight structures before choosing your production.



### Campaign strategy and balance

[Read the solo and co-op guide for all 21 missions](docs/CAMPAIGN-GUIDE.md) for opening purchases, attack timing, tower counters and ways to split duties.

**Stuck on Counterstrike?** You start with a refinery. Put two Sentinels where their fire overlaps, leave a gap in the barriers and place a Drag Field ahead of it. Breakers slow on the approach and drill at full speed once they reach a wall.

**Mission help** — Open **Field Guide → Strategy** for Plan, Defend, Attack and maps 01–21. Use **Strategy** in the solo briefing, co-op lobby or Pause menu to jump to the selected mission. Back returns to the previous screen. Browsing a guide page does not select a different mission.

In Forge 5.4 the rival uses [strategic memory](docs/ai/memory/README.md) to respond to changes in tactics during each match. Solo, two-player and three-player games have separate rival income settings. The rival has an opening delay of 8 seconds on Easy, 6 on Normal and 4 on Hard. All co-op devices need matching game content. These changes require a new build and are not in the linked 4.5 APK.

[Campaign simulation results](docs/CAMPAIGN-BALANCE.md) · [Structure matchups](docs/forge/structures.png) · [Controller guide](docs/GAMEPAD.md)

## Play together


Install the same APK on every phone. Choose **Host** on one and **Join** on each guest. Start with **Wi-Fi** on the same trusted home network. Tap the room with the matching number, compare the six digits and accept on the host. If the list is empty, enter the address shown on the host, including the port.

**No router?** Choose **Bluetooth** on both. Allow nearby devices, let the host be visible and select the host’s phone. The host can renew visibility without leaving the waiting screen.

[Co-op checklist and troubleshooting](docs/COOP-PLAYTEST.md) · [What changed and how we tested it](docs/COOP-TESTS.md)

<img src="docs/coop/pick52.png" width="560" alt="Android connection choices for local Wi-Fi or nearby Bluetooth">

## Install and play solo

This visual fork of [hoford’s Siegeweave](https://github.com/hoford/siegeweave) keeps the original gameplay and animated artwork.
Open the APK on Android 8 or newer, then choose **Siegeweave Forge → Play Solo → First Outpost** in landscape.
This development-signed playtest installs alongside the original with separate progress.

[Release and checksum](https://github.com/Jason-Hoford/siegeweave/releases/tag/forge-v0.0.1-5.2) · [Screenshots, build instructions and test notes](FORGE.md)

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

In menus, move either stick, click R3 to select and click L3 to go back. In connection lists, push against the top or bottom to scroll. Open **Settings → Controller** from the title or pause menu. Select two buttons to swap their actions. Tap the flight or cursor control to invert its vertical axis independently. Changes save automatically. **Reset Defaults** restores normal vertical movement and these assignments.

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
