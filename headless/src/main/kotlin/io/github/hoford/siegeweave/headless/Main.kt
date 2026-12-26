package io.github.hoford.siegeweave.headless

import io.github.hoford.siegeweave.ai.Commander
import io.github.hoford.siegeweave.content.ContentLoader
import io.github.hoford.siegeweave.content.GameContent
import io.github.hoford.siegeweave.sim.CommandRejected
import io.github.hoford.siegeweave.sim.CommandSchedule
import io.github.hoford.siegeweave.sim.DifficultyDef
import io.github.hoford.siegeweave.sim.MatchSetup
import io.github.hoford.siegeweave.sim.Outcome
import io.github.hoford.siegeweave.sim.RivalProfile
import io.github.hoford.siegeweave.sim.SimConfig
import io.github.hoford.siegeweave.sim.Simulation
import java.util.stream.IntStream
import kotlin.random.Random

/** The stand-in player: a steady all-rounder at the Normal difficulty's pace. */
val STAND_IN: RivalProfile = RivalProfile("Stand-in", 1000, 1000, 1000)

/** Keep tactical skill, but allow time to read the map, steer and use the build and army menus. */
private fun pacedPlayer(
    seat: Int,
    seed: Long,
): Commander {
    val variation = Random(seed * 31 + seat)
    // Keep this benchmark independent of the difficulty being tuned.
    val skill =
        DifficultyDef(
            id = "paced",
            name = "Paced",
            decisionTicks = variation.nextInt(75, 121),
            incomeMilli = 1000,
            coopIncomeMilli = 1000,
            attackStrength = 40,
            maxStructures = 45,
            plansMazes = true,
        )
    return Commander(
        seat,
        skill,
        STAND_IN,
        steerTicks = variation.nextInt(7, 10),
        startTick = variation.nextInt(60, 151),
    )
}

/** One finished (or timed out) match. */
class Result(
    val sim: Simulation,
    val hash: Long,
    val peakUnits: Int,
    val rejected: Map<String, Int>,
)

/** Plays a match with bots in every seat. */
fun play(
    content: GameContent,
    mission: Int,
    difficulty: String,
    players: Int,
    seed: Long,
    maxTicks: Int = 30 * 60 * SimConfig.TICK_HZ,
    paced: Boolean = false,
): Result {
    val def = content.mission(mission)
    val sim = Simulation(MatchSetup(content.catalog, def, content.difficulty(difficulty), seed, players))
    val bots =
        List(players) {
            if (paced) pacedPlayer(it, seed) else Commander(it, content.difficulty("normal"), STAND_IN)
        } +
            Commander(SimConfig.RIVAL_SEAT, content.difficulty(difficulty), def.rival)
    // Lockstep queues both phones' orders, including the host-controlled rival.
    val delay = if (paced && players == 2) SimConfig.COMMAND_DELAY_TICKS else 0
    val schedule = CommandSchedule()
    var peak = 0
    val rejected = sortedMapOf<String, Int>()
    while (!sim.finished && sim.tick < maxTicks) {
        for (bot in bots) {
            for (command in bot.decide(sim)) schedule.add(sim.tick + delay, command)
        }
        sim.step(schedule.take(sim.tick))
        peak = maxOf(peak, sim.units.count)
        for (e in sim.events) {
            if (e is CommandRejected) rejected.merge("${e.command::class.simpleName}:${e.reason}", 1, Int::plus)
        }
    }
    return Result(sim, sim.stateHash(), peak, rejected)
}

/**
 * Plays matches without graphics.
 *
 * `--mission N` `--difficulty easy|normal|hard` `--players 1|2` `--seeds N` `--detail` `--bench` `--paced`
 *
 * `--balance --seeds N --first-seed S` runs the entire campaign with paced allies in both modes.
 */
fun main(args: Array<String>) {
    fun option(name: String): String? = args.indexOf("--$name").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }
    val content = ContentLoader.load()
    println("content ${content.hash.take(12)}, ${content.missions.size} missions")
    val seeds = option("seeds")?.toInt() ?: 4
    require(seeds > 0)
    val first = option("first-seed")?.toLong() ?: 1L
    val difficulties = option("difficulty")?.let { listOf(content.difficulty(it)) } ?: content.difficulties
    if ("--balance" in args) {
        balance(content, difficulties, first, seeds)
        return
    }
    val missions = option("mission")?.let { listOf(it.toInt()) } ?: content.missions.map { it.number }
    val players = option("players")?.toInt() ?: 1
    val started = System.nanoTime()
    var ticks = 0L
    for (m in missions) {
        for (difficulty in difficulties) {
            val d = difficulty.id
            val results = List(seeds) { play(content, m, d, players, first + it, paced = "--paced" in args) }
            ticks += results.sumOf { it.sim.tick.toLong() }
            val wins = results.count { it.sim.outcome == Outcome.ALLIES_WON }
            val open = results.count { !it.sim.finished }
            val minutes = results.map { it.sim.tick / 60.0 / SimConfig.TICK_HZ }
            println(
                "mission %d %-6s won %d of %d%s  minutes %s  peak units %d".format(
                    m,
                    d,
                    wins,
                    seeds,
                    if (open > 0) " ($open unfinished)" else "",
                    minutes.joinToString(" ") { "%.1f".format(it) },
                    results.maxOf { it.peakUnits },
                ),
            )
            if ("--detail" in args) results.forEach(::detail)
        }
    }
    val seconds = (System.nanoTime() - started) / 1e9
    if ("--bench" in args) println("%,d ticks in %.2f s: %,.0f a second".format(ticks, seconds, ticks / seconds))
}

private fun detail(r: Result) {
    val sim = r.sim
    println("  seed ${sim.setup.seed}: ${sim.outcome}, hash %016x, rejected ${r.rejected}".format(r.hash))
    for (team in 0 until SimConfig.TEAMS) {
        val s = sim.stats[team]
        val standing =
            sim.structures
                .filter { it.team == team }
                .groupingBy { it.def.id }
                .eachCount()
        println(
            "    ${"AB"[team]} core ${sim.coreHp(
                team,
            ) / 1000} flux ${sim.flux(team)} mined ${s.fluxMined} built ${s.built} " +
                "lost ${s.structuresLost} launched ${s.launched} kills ${s.kills} ships ${s.shipsLost} $standing",
        )
    }
}

/** Independent matches run in parallel. Retain only the outcomes so large samples fit in memory. */
private fun balance(
    content: GameContent,
    difficulties: List<DifficultyDef>,
    first: Long,
    seeds: Int,
) {
    println("Paced allies, seeds $first through ${first + seeds - 1}")
    for (players in 1..2) {
        for (difficulty in difficulties) {
            val outcomes =
                IntStream
                    .range(0, content.missions.size * seeds)
                    .parallel()
                    .map { index ->
                        val mission = content.missions[index % content.missions.size]
                        val seed = first + index / content.missions.size
                        val sim = play(content, mission.number, difficulty.id, players, seed, paced = true).sim
                        when {
                            sim.outcome == Outcome.ALLIES_WON -> 1
                            sim.finished -> 0
                            else -> -1
                        }
                    }.toArray()
            val wins = IntArray(content.missions.size)
            for (i in outcomes.indices) if (outcomes[i] == 1) wins[i % wins.size]++
            println(
                "%dp %-6s wins by mission [%s] total %d/%d (%.1f%%), unfinished %d".format(
                    players,
                    difficulty.id,
                    wins.joinToString(),
                    wins.sum(),
                    outcomes.size,
                    100.0 * wins.sum() / outcomes.size,
                    outcomes.count { it < 0 },
                ),
            )
        }
    }
}
