# Campaign checks for Forge 4

The headless game ran three fixed seeds (1, 2 and 3) with one or two allied bots on each mission and difficulty. Each column shows allied wins out of three, before → after. These 252 simulations check game balance independently of touch input, network timing and human skill. They are a small comparison, not predicted player win rates.

| Mission | Solo Easy | Normal | Hard | Co-op Easy | Normal | Hard |
|---|---|---|---|---|---|---|
| 1. First Outpost | 3 → 3 | 3 → 3 | 3 → 3 | 3 → 3 | 2 → 3 | 0 → 0 |
| 2. The Bend | 3 → 3 | 2 → 3 | 1 → 0 | 1 → 3 | 0 → 2 | 0 → 1 |
| 3. Counterstrike | 0 → 3 | 2 → 3 | 0 → 2 | 2 → 3 | 3 → 3 | 0 → 3 |
| 4. Crosswind | 2 → 3 | 1 → 2 | 1 → 3 | 2 → 3 | 1 → 2 | 0 → 2 |
| 5. The Divide | 3 → 3 | 1 → 3 | 2 → 3 | 3 → 3 | 3 → 3 | 2 → 3 |
| 6. Relay Junction | 3 → 3 | 0 → 3 | 0 → 1 | 3 → 3 | 2 → 3 | 0 → 1 |
| 7. Twin Foundries | 2 → 3 | 2 → 3 | 1 → 1 | 3 → 3 | 2 → 3 | 0 → 2 |

## Reading the results

Easy got the largest safety margin. Hard still has difficult openings on missions 1 and 2, and outcomes vary by seed. Two allies share the same pool of Flux. A second ship can collect ore independently, so extra rival income does not guarantee fewer wins for a particular co-op team.

The rival receives these percentages of allied starting Flux and passive income before mission scaling.

| Difficulty | Solo | Co-op | Rival ore payout |
|---|---:|---:|---:|
| Easy | 45% | 53% | 50% |
| Normal | 86% | 102% | 85% |
| Hard | 125% | 149% | 95% |

Counterstrike now gives the allies a refinery. The Raider has a 0.73 income multiplier and less aggressive production. On Normal in co-op that means roughly 74% of your team’s starting and passive Flux, down from 125%. The rival still earns more than in solo on the same mission.

To repeat the current run, use the Gradle wrapper with `--console=plain :headless:run --args="--players 1 --seeds 3"` and again with `--players 2`.

## Android and co-op checks

The local build passed 61 automated tests. They cover the wider pickup radius, manual drop suppression, stick release, queued builds, bounded sketches and sketch messages through a simulated two-player link. The Android emulator ran the Counterstrike briefing and match, the guide from Pause, and the settings panel. Drawing a route, undoing a stroke and clearing the remaining ink were checked on the briefing map. In a live solo mission, flying into pickup range while Sentinel was selected showed Drop alongside Build without a manual Grab tap.

The emulator had Android System UI stalls. This run does not measure physical frame pacing, Bluetooth or latency between two real phones. For a device check, install the same APK on both phones, pick Counterstrike, draw different routes and verify that each phone sees the other in gold. Clear one route and confirm the other stays. When both players are ready, try collecting ore while a tower is selected, then drop the mineral and leave the area before returning.
