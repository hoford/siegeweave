# Forge controller guide

## Forge 5.4 joystick navigation

Move either stick or the D-pad in menus. Click the right stick (R3) to select and the left stick (L3) to go back. These menu shortcuts stay available even after you swap the face buttons. A/Cross and B/Circle follow your saved assignments.

In Host and Join, push against the top or bottom edge to scroll the list. Choose **Address keypad** for manual Wi-Fi entry with the controller. Android manages system permission and Bluetooth pairing prompts separately.

During play, fly with the left stick and aim the cursor with the right. Hold the assigned Select button while moving the cursor to drag the map or draw a battle plan. Start a map drag away from the flight stick area with no structure selected. Hold View/Select and move the right stick vertically to zoom. Use Menu/Options to pause and return to menu controls.

During flight, click L3 to open Powers. Flick the right stick sideways, use LB/RB or click L3 again to move the underline. Click R3 to activate or press Back to close. You can keep flying with the left stick. [Two pilots](SHARED-PLAY.md) share a camera that follows both ships. Hold View / Select for an overview. Each gamepad has independent menus. Spectators can follow a pilot or see the full map. Controllers without stick buttons can use the touch menu.

## Original Forge 4.5 controls

This build adapts [hoford’s controller implementation](https://github.com/hoford/siegeweave/commit/0df95c7c2a6f985fafb2a1de9da12f2d7a7e47cb) to the Forge 4 campaign and controls.

Pair a Bluetooth gamepad in Android Settings or connect a supported USB controller using a data cable and a USB host adapter. Host and Join connect two phones, not controllers.

Move either stick on the title screen. A cyan ring should appear. Aim it at Play Solo and press A or Cross. In a mission, the left stick flies and the right stick controls the cursor. Aim at a building button and press A, then aim at a tile and press A again. Touch gestures remain available.

| Xbox | PlayStation | Default |
|---|---|---|
| A | Cross | Tap under the cursor |
| B | Circle | Cancel placement, close a panel or go back |
| Y | Triangle | Inspect a structure, switch a relay or choose production |
| X | Square | Open or confirm army deployment |
| RT | R2 | Build under your ship |
| LT | L2 | Upgrade the friendly structure under your ship |
| Menu | Options | Pause or resume |
| LB / RB | L1 / R1 | Cycle structures, percentages or troop types |
| D-pad | D-pad | Steer or move the menu cursor |

**Build and upgrade.** Select with LB or RB, fly to a tile, and press RT. With nothing selected, RT first selects a structure. Aim and press A for a different tile. A mint outline means the upgrade is affordable. Amber means you need more Flux. LT spends the displayed cost immediately.

**Deploy.** Press X. Cycle 25%, 50% and 100% with LB or RB. The preview accounts for each included troop type and field capacity. Press X again to deploy or B to cancel. The share stays selected for this match. Touching a percentage sends it immediately.

![Battlefield after deployment with Y for production and X for Army](forge/army-45.png)

**Production.** Hover over a friendly fabricator and press Y. Fly freely while browsing unlocked units with LB or RB. The top strip previews the new troop and approximate build time. The lower underline marks current production. Press Y to confirm or B to keep current production. Changing type restarts progress. On touch, tap the fabricator and then the troop.

![Choosing a Bulwark at a fabricator](forge/production-45.png)

**Mining.** Fly within 1.2 tiles of landed ore. It pulls in over half a second, then trails the ship. Tow it to a friendly refinery. Both teams earn the same amount for the same ore at the same refinery tier. Difficulty still affects starting funds and passive income.

**Settings → Controller** lets you swap two actions, invert each stick vertically or restore defaults. The default flight direction in Forge follows screen coordinates. Use Invert Flight to reverse it. The settings screen shows whether Android detects a gamepad.

**Check your controller.** Press X or Square in Settings → Controller and look at Button Check. If the other button appears, choose Match X and press the physical X or Square once. The game saves the correction separately from the two actions. Reset defaults clears both the correction and custom assignments.

![Controller assignments and button check](forge/controller-45.png)

The controller handler uses the upstream radial dead zone and both Android right-stick axis conventions. Disconnecting or losing focus clears movement. Use matching builds on every device. Co-op checks the game version before starting.
