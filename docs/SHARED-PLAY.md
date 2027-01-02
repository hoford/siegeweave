# Forge 5.4 shared play

## Two pilots on one device

Choose **TWO PILOTS** on the title screen. Pick a mission and difficulty, then start. The battlefield fills the display behind the translucent controls. The camera follows the midpoint between pilots and pulls back if needed to keep both in frame. Hold View / Select on either gamepad or rest two fingers on the field for a temporary overview. Release to zoom back in. Both pilots share Flux, reserves and a core. Each has a ship and a separate 90-second power charge. The rival uses the same two-player settings as network co-op.

Pair two gamepads before starting, or use touch for P1 and a single gamepad for P2. Android determines the order of detected controllers. The cyan ring with one tick marks P1. The gold ring with two ticks marks P2. Move each stick briefly to see which ship is yours.

![Shared map with separate pilot controls](forge/shared-flight.png)

Each pilot sees their selected building, unit or power with its picture, name and role. The panel also shows building cost, power readiness or deployment percentage. With touch and a gamepad, the gamepad selection sits above the touch controls.

**Settings → Flight controls → Hide joystick** hides the left thumb indicator. Drag on the left to fly as usual. The choice is saved on this device. Switch it off to restore the indicator.

Both controllers start in Flight. Your panel shows your own choices and shortcuts. You can fly with a menu open. Deploying, activating a power or confirming production returns you to Flight. Build stays open for repeated placement. B cancels the current menu. With one pad, P1 keeps the touchscreen controls and P2 uses the controller. The table shows default gamepad mappings.

| Controller action | Xbox / PlayStation |
|---|---|
| Fly | Left stick or D-pad |
| Choose structure | LB and RB / L1 and R1 |
| Build or upgrade under ship | RT or LT / R2 or L2 |
| Choose an army share and launch | X / Square, cycle with bumpers, press X / Square again |
| Choose production over a factory | Y / Triangle, cycle with bumpers, press Y / Triangle again |
| Switch a nearby relay | Y / Triangle |
| Choose and activate a power | Click L3, flick the right stick left or right, click R3 |
| Confirm or cancel | A or B / Cross or Circle |
| Pause both pilots | Menu / Options |

## Watch from a big screen

1. Install the same build on the host and each viewing device. Connect them to the same trusted private Wi-Fi.
2. Check **Wi-Fi viewers** in the briefing or host lobby. It starts on and remembers your opt-out. Switch it off on untrusted networks. The live count appears when the first viewer joins. Pause to see the room address or stop sharing.
3. On the viewing device choose **WATCH**. Pick the advertised room. If discovery fails, enter the host's address and port with the address keypad.
4. The viewer starts in Fill with no controls over live play. Drag to inspect the cropped edges. Tap the field or press OK to show the score and camera bar for four seconds. Select Fill to recenter, Full map to see all edges at once, or a pilot to follow. Use left and right, then OK. Back shows or hides the controls. Select Leave to exit. If the stream drops, choose Retry or Leave.

![Live camera with controls hidden](forge/quiet-view.png)

![Viewer controls](forge/viewer-controls.png)

Anyone with a compatible build on the same private subnet can watch while sharing is enabled. There is no encryption or individual approval. A viewer cannot send orders or pause play. Camera changes are local. Sharing ends when the host leaves the match. Joining the next room requires another connection.

## Host load and limits

The host takes a compressed simulation snapshot when someone joins. After that it encodes the orders already executed each tick once and queues the same bytes for each viewer. Each writer has its own bounded queue of 240 ticks (eight seconds at normal speed). An overloaded viewer disconnects instead of stalling a player.

The three-viewer loopback test joined mission 16 after 300 ticks and sent four movement commands every tick for 900 ticks. All three viewers ended with the host's state hash. A fourth connection was refused. At 30 ticks per second the combined stream was 2,430 bytes/s (19.4 kbit/s) before TCP and Wi-Fi overhead. With 90 small TCP writes per second, allowing 40–60 bytes of TCP/IP headers per write gives about 48–63 kbit/s before acknowledgments and Wi-Fi framing. Initial snapshots, additional orders and accelerated games change those numbers. The development machine took about 9 microseconds per tick to encode and enqueue three copies. That timing excludes network I/O and initial snapshots. Phone CPU, battery use and physical Wi-Fi performance remain unmeasured.

Run the network check with `./gradlew :net:test --tests '*SpectatorTest'`. The panel screenshot uses simulated inputs on an Android emulator. The spectator screenshot uses a local test host. Check pairing and discovery on real hardware before release.
