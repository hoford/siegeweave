package io.github.hoford.siegeweave.ai

import io.github.hoford.siegeweave.sim.Build
import io.github.hoford.siegeweave.sim.Command
import io.github.hoford.siegeweave.sim.Deploy
import io.github.hoford.siegeweave.sim.DifficultyDef
import io.github.hoford.siegeweave.sim.Fx
import io.github.hoford.siegeweave.sim.Move
import io.github.hoford.siegeweave.sim.Navigation
import io.github.hoford.siegeweave.sim.Ore
import io.github.hoford.siegeweave.sim.RivalProfile
import io.github.hoford.siegeweave.sim.SetProduction
import io.github.hoford.siegeweave.sim.Ship
import io.github.hoford.siegeweave.sim.SimConfig
import io.github.hoford.siegeweave.sim.Simulation
import io.github.hoford.siegeweave.sim.Structure
import io.github.hoford.siegeweave.sim.StructureDef
import io.github.hoford.siegeweave.sim.StructureKind
import io.github.hoford.siegeweave.sim.Targets
import io.github.hoford.siegeweave.sim.Tether
import io.github.hoford.siegeweave.sim.UnitSpecial
import io.github.hoford.siegeweave.sim.Upgrade

/**
 * A pilot played by rules. It is the rival in every match, and the stand-in player for demos and for balance runs.
 *
 * It only gives commands, through one ship, under the same limits as a person: it has to fly to what it builds
 * and tow its own minerals. It looks at what is on the field and at buildings, never at the other side's
 * wallet or reserve.
 *
 * Call [decide] once a tick. It runs on one phone only, so it need not be deterministic, though it is.
 */
class Commander(
    private val seat: Int,
    private val skill: DifficultyDef,
    private val profile: RivalProfile,
    private val steerTicks: Int = if (seat == SimConfig.RIVAL_SEAT) skill.steerTicks else 4,
    private val startTick: Int = if (seat == SimConfig.RIVAL_SEAT) skill.startTicks else 0,
) {
    private val team = SimConfig.teamOf(seat)
    private val enemy = 1 - team

    private class Plan(
        val type: Int,
        val x: Int,
        val y: Int,
        val expires: Int,
    )

    private var plan: Plan? = null
    private var target: Int = 0
    private var lastDx = 0
    private var lastDy = 0
    private var pickupAfter = 0
    private var waitUntil = 0
    private var nextThought = seat * 7
    private var attacks = 0
    private var flyersSeen = 0
    private val out = ArrayList<Command>()

    fun decide(sim: Simulation): List<Command> {
        out.clear()
        if (sim.finished || sim.tick < startTick) return out
        val ship = sim.ships[seat]
        if (sim.tick >= nextThought) {
            nextThought = sim.tick + skill.decisionTicks
            think(sim, ship)
        }
        if (!ship.alive) {
            plan = null
            target = 0
        } else if (sim.tick % steerTicks == seat % steerTicks) {
            fly(sim, ship)
        }
        if (ship.alive && sim.tick >= pickupAfter && ship.cargo == 0 && sim.oreInReach(ship) != null) {
            out += Tether(seat)
            pickupAfter = sim.tick + ORDER_TICKS
        }
        return out
    }

    // ---- Flying -------------------------------------------------------------------------------------------

    private fun fly(
        sim: Simulation,
        ship: Ship,
    ) {
        val home = sim.map.coreCenterX(team) to sim.map.coreCenterY(team)
        if (ship.hp < sim.rules.shipHp * 2 / 5) {
            steer(ship, home.first, home.second, Fx.ONE)
            return
        }
        if (ship.cargo != 0) {
            val refinery = nearestRefinery(sim, ship.x, ship.y)
            if (refinery != null) {
                steer(ship, refinery.centerX, refinery.centerY, Fx.HALF)
                return
            }
        }
        val p = plan
        if (p != null) {
            val x = Fx.center(p.x)
            val y = Fx.center(p.y)
            if (sim.tick > p.expires || sim.structureOn(p.x, p.y) != null) {
                plan = null
            } else {
                steer(ship, x, y, sim.rules.buildRadius / 2)
                if (sim.tick < waitUntil) return
                if (sim.buildProblem(seat, p.type, p.x, p.y) == null) {
                    out += Build(seat, p.type, p.x, p.y)
                    waitUntil = sim.tick + ORDER_TICKS
                }
                return
            }
        }
        if (ship.cargo != 0) return
        val ore = sim.ore(target)?.takeIf { it.carrier < 0 } ?: chooseOre(sim, ship)
        target = ore?.id ?: 0
        if (ore == null) {
            steer(ship, home.first, home.second, 2 * Fx.ONE)
            return
        }
        steer(ship, ore.x, ore.y, Fx.HALF)
    }

    /** Heads for ([x], [y]), stopping within [close] of it. Says nothing if the course has not changed. */
    private fun steer(
        ship: Ship,
        x: Int,
        y: Int,
        close: Int,
    ) {
        val dx = x - ship.x
        val dy = y - ship.y
        val distance = Fx.dist(dx, dy)
        var mx = 0
        var my = 0
        if (distance > close) {
            mx = (dx.toLong() * Move.MAX / distance).toInt()
            my = (dy.toLong() * Move.MAX / distance).toInt()
        }
        if (mx == lastDx && my == lastDy) return
        lastDx = mx
        lastDy = my
        out += Move(seat, mx, my)
    }

    private fun nearestRefinery(
        sim: Simulation,
        x: Int,
        y: Int,
    ): Structure? =
        sim.structures
            .filter { it.team == team && it.def.kind == StructureKind.REFINERY && it.queued < sim.rules.refineryQueue }
            .minByOrNull { Fx.dist2(it.centerX - x, it.centerY - y) }

    /** The mineral that pays best for the flying it takes, leaving out those under enemy guns. */
    private fun chooseOre(
        sim: Simulation,
        ship: Ship,
    ): Ore? {
        var best: Ore? = null
        var bestRate = 0L
        for (ore in sim.ores) {
            if (ore.carrier >= 0 || guarded(sim, ore.x, ore.y)) continue
            val refinery = nearestRefinery(sim, ore.x, ore.y) ?: return null
            // The way back is slower than the way out.
            val way =
                Fx.dist(ore.x - ship.x, ore.y - ship.y).toLong() +
                    Fx.dist(ore.x - refinery.centerX, ore.y - refinery.centerY).toLong() * 5 / 3 + Fx.ONE
            val rate = ore.value.toLong() * Fx.ONE * 100 / way
            if (rate > bestRate) {
                best = ore
                bestRate = rate
            }
        }
        return best
    }

    private fun guarded(
        sim: Simulation,
        x: Int,
        y: Int,
    ): Boolean =
        sim.structures.any {
            it.team == enemy && it.stats.targets and Targets.SHIP != 0 &&
                Fx.dist(it.centerX - x, it.centerY - y) < it.stats.range + Fx.HALF
        }

    // ---- Thinking -----------------------------------------------------------------------------------------

    private fun think(
        sim: Simulation,
        ship: Ship,
    ) {
        for (i in 0 until sim.units.count) {
            if (sim.units.team[i] == enemy && sim.catalog.units[sim.units.type[i]].air) flyersSeen++
        }
        setProduction(sim)
        launch(sim)
        if (plan != null || !ship.alive) return
        val want = nextWant(sim) ?: return
        if (want.upgrade != null) {
            if (want.upgrade.def.tiers[want.upgrade.tier + 1]
                    .cost <=
                sim.flux(team)
            ) {
                out += Upgrade(seat, want.upgrade.id)
            }
            return
        }
        // Set off a little before the Flux is in, so the trip is not wasted time.
        val cost =
            sim.catalog.structures[want.type]
                .tiers[0]
                .cost
        if (sim.flux(team) < cost * 4 / 5) return
        val site = site(sim, want.type) ?: return
        plan = Plan(want.type, site % sim.map.width, site / sim.map.width, sim.tick + PLAN_TICKS)
    }

    private class Want(
        val type: Int,
        val upgrade: Structure? = null,
    )

    /** What falls furthest short of what this moment of the match calls for. */
    private fun nextWant(sim: Simulation): Want? {
        val mine = sim.structures.filter { it.team == team }
        val minutes = sim.tick * 100 / (60 * SimConfig.TICK_HZ)
        val refineries = mine.count { it.def.kind == StructureKind.REFINERY }
        val fabricators = mine.count { it.def.kind == StructureKind.FABRICATOR }
        val guns = mine.filter { it.def.kind == StructureKind.TURRET || it.def.kind == StructureKind.SLOW }
        if (refineries == 0) return of(sim, StructureKind.REFINERY)

        // All in hundredths of a structure. Pressure is what can be seen marching or being made against it.
        val marching = (0 until sim.units.count).count { sim.units.team[it] == enemy }
        val factories = sim.structures.count { it.team == enemy && it.def.kind == StructureKind.FABRICATOR }
        val wantGuns = (200 + minutes * 13 / 10 + factories * 110 + marching * 5) * profile.defense / 1000
        val wantFactories = minOf(1000, (110 + minutes * 7 / 10) * profile.attack / 1000)
        val wantRefineries = minOf(300, (100 + minutes / 4) * profile.economy / 1000)

        val full = mine.size >= skill.maxStructures
        var best: Want? = null
        // Upgrades wait until everything is nearly as it should be, or there is no more room.
        var shortest = if (full) -1 else 115

        fun weigh(
            have: Int,
            want: Int,
            make: () -> Want?,
        ) {
            val share = have * 10_000 / maxOf(1, want)
            if (share < shortest) {
                make()?.let {
                    best = it
                    shortest = share
                }
            }
        }
        weigh(guns.sumOf { it.tier + 1 }, wantGuns) { gun(sim, guns) }
        weigh(fabricators, wantFactories) { of(sim, StructureKind.FABRICATOR) }
        weigh(refineries, wantRefineries) { of(sim, StructureKind.REFINERY) }
        return best ?: improve(sim, mine)
    }

    private fun of(
        sim: Simulation,
        kind: StructureKind,
    ): Want? =
        sim.catalog.structures.indices
            .firstOrNull { sim.catalog.structures[it].kind == kind && sim.mission.structures[it] }
            ?.let { Want(it) }

    /** The next weapon: mostly guns that hit the ground, a few against flyers, a wall where it pays. */
    private fun gun(
        sim: Simulation,
        guns: List<Structure>,
    ): Want? {
        val allowed =
            sim.catalog.structures.indices
                .filter { sim.mission.structures[it] }

        fun targets(type: Int) =
            sim.catalog.structures[type]
                .tiers[0]
                .targets

        val antiAir = allowed.firstOrNull { targets(it) and Targets.AIR != 0 && targets(it) and Targets.GROUND == 0 }
        val flyers =
            sim.catalog.units.indices
                .any { sim.mission.units[it] && sim.catalog.units[it].air }
        if (antiAir != null && flyers) {
            val have = guns.count { it.type == antiAir }
            val need =
                (if (guns.size >= 4) 1 else 0) + minOf(guns.size / 4, if (flyersSeen > 0) 1 + flyersSeen / 60 else 0)
            if (have < need) return Want(antiAir)
        }
        val wall = allowed.firstOrNull { sim.catalog.structures[it].kind == StructureKind.BARRIER }
        val walls = sim.structures.count { it.team == team && it.type == wall }
        if (wall != null && skill.plansMazes && guns.size >= 3 && walls < guns.size * 2 && site(sim, wall) != null) {
            return Want(wall)
        }
        val ground = allowed.filter { targets(it) and Targets.GROUND != 0 }
        val slow = allowed.firstOrNull { sim.catalog.structures[it].kind == StructureKind.SLOW }
        val mix = guns.count { it.type != antiAir }
        return when {
            slow != null && mix % 5 == 3 -> Want(slow)

            // Cheap guns first, then every other one something heavier.
            ground.size > 1 && mix >= 2 && mix % 2 == 0 -> Want(ground[1 + mix / 2 % (ground.size - 1)])

            else -> ground.firstOrNull()?.let { Want(it) }
        }
    }

    /** The standing structure whose next level is best worth having. */
    private fun improve(
        sim: Simulation,
        mine: List<Structure>,
    ): Want? =
        mine
            .filter { it.tier + 1 < it.def.tiers.size && it.def.kind != StructureKind.BARRIER }
            .maxByOrNull {
                val value =
                    when (it.def.kind) {
                        StructureKind.FABRICATOR -> 30 * profile.attack / 1000
                        StructureKind.REFINERY -> 40 * profile.economy / 1000
                        else -> 10 + it.kills
                    }
                value * 1000 / it.def.tiers[it.tier + 1].cost
            }?.let { Want(it.type, it) }

    // ---- Where --------------------------------------------------------------------------------------------

    private val route = IntArray(MAX_ROUTE)

    /** The best cell for a structure of [type], or null if there is nowhere sensible. */
    private fun site(
        sim: Simulation,
        type: Int,
    ): Int? {
        val def = sim.catalog.structures[type]
        val length = sim.nav.route(enemy, Navigation.NONE, route)
        return when (def.kind) {
            StructureKind.REFINERY, StructureKind.FABRICATOR -> yard(sim, def, length)
            StructureKind.BARRIER -> wall(sim, length)
            else -> battery(sim, def, length)
        }
    }

    private fun usable(
        sim: Simulation,
        cell: Int,
    ): Boolean =
        sim.siteProblem(team, cell % sim.map.width, cell / sim.map.width) == null &&
            sim.nav.routeLength(enemy, cell) < Navigation.UNREACHABLE

    /** Off the road near the core: refineries towards the minerals, factories away from the front. */
    private fun yard(
        sim: Simulation,
        def: StructureDef,
        length: Int,
    ): Int? {
        val map = sim.map
        val cx = map.coreX[team]
        val cy = map.coreY[team]
        val onRoute = BooleanArray(map.cells)
        for (i in 0 until length) onRoute[route[i]] = true
        val refinery = def.kind == StructureKind.REFINERY
        val others = sim.structures.filter { it.team == team && it.def.kind == def.kind }
        var best: Int? = null
        var bestScore = Int.MIN_VALUE
        for (y in cy - YARD..cy + YARD) {
            for (x in cx - YARD..cx + YARD) {
                if (!map.inside(x, y)) continue
                val cell = map.cell(x, y)
                if (onRoute[cell] || sim.siteProblem(team, x, y) != null) continue
                var score = 0
                if (refinery) {
                    for (i in map.oreSites.indices) {
                        if (map.oreZone[i] == enemy) continue
                        val d = steps(x - map.oreSites[i] % map.width, y - map.oreSites[i] / map.width)
                        score -= d * 10 / map.oreSites.size
                    }
                    // A second refinery is for a second neighbourhood.
                    for (o in others) if (steps(o.x - x, o.y - y) < 6) score -= 60
                } else {
                    score += steps(x - map.coreX[enemy], y - map.coreY[enemy]) * 10
                    score -= steps(x - cx, y - cy) * 6
                }
                if (score > bestScore && usable(sim, cell)) {
                    best = cell
                    bestScore = score
                }
            }
        }
        return best
    }

    private fun steps(
        dx: Int,
        dy: Int,
    ): Int = (if (dx < 0) -dx else dx) + (if (dy < 0) -dy else dy)

    /** Beside the enemy's way in, where a weapon covers the most of it and, if it can, makes it longer. */
    private fun battery(
        sim: Simulation,
        def: StructureDef,
        length: Int,
    ): Int? {
        val map = sim.map
        val range = def.tiers[0].range
        val reach = Fx.tile(range)
        val from = maxOf(0, length - DEFENSE_DEPTH)
        val antiAir = def.tiers[0].targets and Targets.GROUND == 0 && def.kind == StructureKind.TURRET
        val tried = BooleanArray(map.cells)
        var best: Int? = null
        var bestScore = 0
        for (i in from until length) {
            val rx = route[i] % map.width
            val ry = route[i] / map.width
            for (y in ry - 2..ry + 2) {
                for (x in rx - 2..rx + 2) {
                    if (!map.inside(x, y) || tried[map.cell(x, y)]) continue
                    val cell = map.cell(x, y)
                    tried[cell] = true
                    if (sim.siteProblem(team, x, y) != null) continue
                    var score = 0
                    for (k in from until length) {
                        val dx = route[k] % map.width - x
                        val dy = route[k] / map.width - y
                        // Ground close to home counts a little more: everything has to pass it.
                        if (dx * dx + dy * dy <= reach * reach) score += 10 + (k - from) / 4
                    }
                    if (antiAir) score = 200 - 8 * steps(x - map.coreX[team], y - map.coreY[team])
                    for (s in sim.structures) {
                        if (s.team != team || steps(s.x - x, s.y - y) > 4) continue
                        if (s.def.kind == StructureKind.TURRET) score += if (s.def === def) 2 else 6
                        if (def.kind == StructureKind.SLOW && s.def === def) score -= 60
                    }
                    if (score > bestScore && usable(sim, cell)) {
                        best = cell
                        bestScore = score
                    }
                }
            }
        }
        return best
    }

    /** On the road itself, where one block makes the way round longest. */
    private fun wall(
        sim: Simulation,
        length: Int,
    ): Int? {
        var best: Int? = null
        var bestGain = MIN_DETOUR - 1
        val standing = sim.nav.routeLength(enemy)
        for (i in maxOf(0, length - DEFENSE_DEPTH) until length) {
            val cell = route[i]
            if (sim.siteProblem(team, cell % sim.map.width, cell / sim.map.width) != null) continue
            val longer = sim.nav.routeLength(enemy, cell)
            if (longer < Navigation.UNREACHABLE && longer - standing > bestGain) {
                best = cell
                bestGain = longer - standing
            }
        }
        return best
    }

    // ---- The army -----------------------------------------------------------------------------------------

    /** Splits the factories over the unit types, leaning on what the enemy's guns are worst at. */
    private fun setProduction(sim: Simulation) {
        val factories = sim.structures.filter { it.team == team && it.def.kind == StructureKind.FABRICATOR }
        if (factories.isEmpty()) return
        val theirs = sim.structures.filter { it.team == enemy }
        val area = theirs.count { it.stats.splash > 0 }
        val antiAir = theirs.count { it.stats.targets and Targets.AIR != 0 }
        val guns = theirs.count { it.def.kind == StructureKind.TURRET }
        val walls = theirs.count { it.def.kind == StructureKind.BARRIER }
        val weights =
            IntArray(sim.catalog.units.size) { i ->
                val def = sim.catalog.units[i]
                when {
                    !sim.mission.units[i] -> 0
                    def.air -> maxOf(0, 4 - 2 * antiAir)
                    def.special == UnitSpecial.BREACH -> 1 + walls / 8
                    def.special == UnitSpecial.JAM -> if (guns >= 5) 2 else 0
                    def.special == UnitSpecial.SHIELD -> if (guns >= 5) 2 else 0
                    def.hp < TOUGH_HP -> maxOf(1, 4 - area)
                    else -> 2 + area
                }
            }
        val given = IntArray(weights.size)
        for (f in factories) {
            val unit = weights.indices.maxBy { weights[it] * 1000 / (given[it] + 1) }
            given[unit]++
            // Changing over loses the work in hand, so let a nearly finished unit out first.
            val needed = sim.catalog.units[f.product].productionTicks * 1000
            if (f.product != unit && f.progress < needed / 3) {
                out += SetProduction(seat, f.id, unit)
                return
            }
        }
    }

    /** Sends everything once the reserve is strong enough; each attack waits for a bigger one than the last. */
    private fun launch(sim: Simulation) {
        var strength = 0
        for (i in sim.catalog.units.indices) {
            strength += sim.reserve(team, i) * sim.catalog.units[i].productionTicks / SimConfig.TICK_HZ
        }
        val needed = skill.attackStrength * (10 + 4 * minOf(attacks, 12)) / 10 * 1000 / maxOf(1, profile.attack)
        if (strength < needed && sim.reserveTotal(team) < sim.rules.reserveCap) return
        var room = sim.rules.activeCap - sim.active(team)
        val counts =
            List(sim.catalog.units.size) { i -> minOf(sim.reserve(team, i), room).also { room -= it } }
        if (counts.sum() == 0) return
        out += Deploy(seat, counts)
        attacks++
    }

    private companion object {
        /** Longer than the lockstep delay, so an order is seen to land before the next one. */
        const val ORDER_TICKS = 8
        const val PLAN_TICKS = 12 * SimConfig.TICK_HZ
        const val MAX_ROUTE = 512
        const val YARD = 6

        /** How much of the enemy's way in, counted back from the core, is worth defending. */
        const val DEFENSE_DEPTH = 18
        const val MIN_DETOUR = 2
        const val TOUGH_HP = 50_000
    }
}
