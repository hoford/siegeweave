# Campaign balance

The goal is for players to win roughly 80% of Easy games, 70% of Normal games and 60% of Hard games in each mode. These are tuning targets across repeated attempts. The game never selects a winner or changes difficulty during a match.

See the [illustrated campaign guide](CAMPAIGN-GUIDE.md) for opening plans and wave counters.

## Results

Each mission cell shows allied wins in 100 games with the selected settings. The 4,200 games use seeds 1001–1100 for every combination. I reran the affected combinations while tuning and retained the results for unchanged settings. The last row uses new seeds 2001–2020 for Easy and Normal and 2001–2100 for Hard. I expanded the Hard sample after its first 20 seeds showed a larger gap between modes. I retested Relay Junction with both seed sets after adjusting its co-op budget, so that mission influenced the final tuning in both samples. Both samples weight the seven missions equally. Draws and timeouts count as non-wins.

| Mission | Solo Easy | Solo Normal | Solo Hard | Co-op Easy | Co-op Normal | Co-op Hard |
|---|---:|---:|---:|---:|---:|---:|
| 1. First Outpost | 96% | 87% | 69% | 72% | 69% | 63% |
| 2. The Bend | 94% | 65% | 61% | 89% | 67% | 59% |
| 3. Counterstrike | 81% | 88% | 62% | 73% | 76% | 67% |
| 4. Crosswind | 78% | 75% | 72% | 84% | 58% | 67% |
| 5. The Divide | 83% | 56% | 57% | 94% | 84% | 61% |
| 6. Relay Junction | 86% | 77% | 50% | 90% | 75% | 61% |
| 7. Twin Foundries | 73% | 59% | 49% | 87% | 78% | 57% |
| **Tuning sample** | 84.4% | 72.4% | 60.0% | 84.1% | 72.4% | 62.1% |
| **Fresh sample** | 81.4% | 76.4% | 59.3% | 83.6% | 75.0% | 62.0% |

The overall rates track the goals more closely than individual missions do. Twin Foundries and Relay Junction are the toughest on solo Hard in the tuning sample. Crosswind co-op Normal produced fewer wins than Hard. More rival resources can change what it builds and where it flies, so the difficulty order can reverse on a particular map. In 100 games, a win rate near 70% has about nine percentage points of sampling uncertainty either way at the 95% level, even before allowing for differences between bots and humans.

## What changes in the game

| Rival pilot | Easy | Normal | Hard |
|---|---:|---:|---:|
| Wait before issuing orders | 8 s | 6 s | 4 s |
| Time between tactical decisions | 3 s | 2.5 s | 2 s |
| Steering and build checks at 30 ticks/s | 9 ticks | 8 ticks | 7 ticks |

Previously the rival checked steering and building every four ticks. Normal and Hard made tactical decisions every 1.5 and 1.1 seconds. The opening wait gives players time to orient themselves. Existing buildings still work immediately, including both enemy factories on Twin Foundries. The rival now uses the same base attack threshold across difficulties so Easy no longer asks for the smallest first wave. Mission aggression still affects the size of that wave.

Starting Flux and passive income use the difficulty multiplier times the mission multiplier for the selected team size. The game rounds down in thousandths before applying the share. Two pilots share a wallet, but can tow two separate loads. The Divide gives a second hauler access to rich ore, so its co-op multiplier is larger. Identical ore and refinery tiers still pay both teams equally. Unit damage, movement, tower stats and human controls are unchanged.

## What the stand-ins measure

Each allied pilot waits 2–5 seconds to start, checks steering and build range every 7–9 ticks, and makes tactical decisions every 2.5–4 seconds. Each seat draws its own timing once per seed and keeps it across difficulties. Solo commands apply immediately. Co-op queues orders from both allies and the rival for three ticks (100 ms), the normal lockstep delay.

These stand-ins still read the whole battlefield, aim precisely, and can issue multiple orders in one decision. They do not reproduce touch errors, variable network delays, learning, communication or an agreed division of labor. Both allied bots use the same general strategy. They do not follow the guide or actively switch bridges. The results estimate performance for this model. Human win rates require playtests.

## Run locally

From the project root, build the desktop simulator and run the campaign without an emulator.

```sh
./gradlew -q :headless:installDist
headless/build/install/headless/bin/headless --balance --seeds 100 --first-seed 1001
headless/build/install/headless/bin/headless --balance --seeds 20 --first-seed 2001
headless/build/install/headless/bin/headless --balance --difficulty hard --seeds 80 --first-seed 2021
```

The runner prints one line per mode and difficulty. The seven counts follow mission order. Use a different first seed for a new sample. To inspect a particular match, include the seed and request details.

```sh
headless/build/install/headless/bin/headless --paced --mission 3 --difficulty hard --players 2 --first-seed 1001 --seeds 1 --detail
```

For human validation, record the mission, difficulty, team size, control method, experience, attempt number, outcome and first major setback. Count each co-op match once. Compare first attempts separately from retries. A team that consistently loses before building its first defense needs a different adjustment from one that survives but cannot break the rival's defenses.
