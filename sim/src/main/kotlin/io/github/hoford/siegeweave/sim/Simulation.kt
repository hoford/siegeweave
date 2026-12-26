package io.github.hoford.siegeweave.sim

/**
 * One match, advanced a tick at a time by [step]. Integers only, with one seeded random generator and no clock,
 * so two phones that start from the same [setup] and apply the same commands stay identical.
 *
 * Tick order: commands; routes, if the ground changed; economy; movement; combat; losses and the result.
 */
class Simulation(
    val setup: MatchSetup,
) {
    val catalog: Catalog = setup.catalog
    val rules: RulesDef = catalog.rules
    val mission: MissionDef = setup.mission
    val map: BattleMap = mission.map
    val nav = Navigation(map, rules.breachCost)

    var tick: Int = 0
        private set
    var outcome: Outcome = Outcome.RUNNING
        private set
    val finished: Boolean get() = outcome != Outcome.RUNNING

    private val rng = SimRng(setup.seed)
    private var nextId = 1

    /** By seat; a seat nobody holds has a ship that never flies. */
    val ships: List<Ship> = List(SimConfig.SEATS) { Ship(it) }
    private val structureList = ArrayList<Structure>()
    val structures: List<Structure> get() = structureList
    private val structureAt = arrayOfNulls<Structure>(map.cells)
    private val oreList = ArrayList<Ore>()
    val ores: List<Ore> get() = oreList
    val units = UnitPool(rules.activeCap * SimConfig.TEAMS)
    val stats: List<TeamStats> = List(SimConfig.TEAMS) { TeamStats() }

    private val fluxes = IntArray(SimConfig.TEAMS) { mission.startingFlux }
    private val incomeAcc = IntArray(SimConfig.TEAMS)
    private val incomes = IntArray(SimConfig.TEAMS) { rules.incomeMilli }
    private val coreHps = IntArray(SimConfig.TEAMS) { rules.coreHp }

    /** Units made and waiting, and units ordered out but still inside, by team and type. */
    private val reserves = Array(SimConfig.TEAMS) { IntArray(catalog.units.size) }
    private val leaving = Array(SimConfig.TEAMS) { IntArray(catalog.units.size) }
    private val spawnTimer = IntArray(SimConfig.TEAMS)
    private var oreTimer = 0
    private var oreTurn = 0

    /** What a mineral is worth now, in thousandths of its first value. */
    var surgeMilli: Int = 1000
        private set

    private val eventList = ArrayList<SimEvent>()

    /** What happened in the last [step]. */
    val events: List<SimEvent> get() = eventList

    // Worked out from the state, never saved.
    private var topologyChanged = true
    private val slowMilli = Array(SimConfig.TEAMS) { IntArray(map.cells) { 1000 } }
    private val cellHead = IntArray(map.cells)
    private val cellNext = IntArray(units.capacity)
    private val shielders = Array(SimConfig.TEAMS) { IntArray(units.capacity) }
    private val shielderCount = IntArray(SimConfig.TEAMS)
    private val teamUnits = IntArray(SimConfig.TEAMS)
    private val mustReach = BooleanArray(map.cells)
    private val hasher = StateHasher()

    /** Unit types in the order they leave a core: the tough ones first, to soak up fire. */
    private val launchOrder: IntArray =
        catalog.units.indices
            .sortedByDescending { catalog.units[it].hp }
            .toIntArray()

    init {
        val share =
            if (setup.players == 1) {
                share(setup.difficulty.incomeMilli, mission.rival.income)
            } else {
                share(setup.difficulty.coopIncomeMilli, mission.rival.coopIncome)
            }
        incomes[SimConfig.RIVALS] = share(rules.incomeMilli, share)
        fluxes[SimConfig.RIVALS] = share(mission.startingFlux, share)
        for (ship in ships) {
            toCore(ship)
            ship.hp = rules.shipHp
            if (!seated(ship.seat)) ship.respawnTicks = NEVER
        }
        for (s in mission.start) {
            val made = place(s.type, s.team, s.x, s.y)
            made.tier = s.tier
            made.hp = made.stats.hp
            if (made.def.kind == StructureKind.FABRICATOR && s.product >= 0) made.product = s.product
        }
        refreshTopology()
        indexUnits()
        // One mineral on each side from the start, so nobody waits for the first.
        dropOre()
        dropOre()
        oreTimer = mission.oreEveryTicks
        eventList.clear()
    }

    // ---- Reading ------------------------------------------------------------------------------------------

    val solo: Boolean get() = setup.players == 1

    /** Whether anyone holds [seat] in this match. */
    fun seated(seat: Int): Boolean =
        seat == SimConfig.HOST_SEAT || seat == SimConfig.RIVAL_SEAT || (seat == SimConfig.JOINER_SEAT && !solo)

    fun flux(team: Int): Int = fluxes[team]

    fun coreHp(team: Int): Int = coreHps[team]

    /** Whether the match has run so long that both cores are failing. */
    val overloaded: Boolean get() = tick >= rules.overloadTicks

    fun reserve(
        team: Int,
        unit: Int,
    ): Int = reserves[team][unit]

    fun reserveTotal(team: Int): Int = reserves[team].sum()

    /** Units of [team] on the field or on their way out to it. */
    fun active(team: Int): Int = teamUnits[team] + leaving[team].sum()

    fun structure(id: Int): Structure? = structureList.firstOrNull { it.id == id }

    fun structureOn(
        x: Int,
        y: Int,
    ): Structure? = if (map.inside(x, y)) structureAt[map.cell(x, y)] else null

    fun ore(id: Int): Ore? = oreList.firstOrNull { it.id == id }

    fun refund(s: Structure): Int = share(s.invested, rules.refundMilli)

    /** Speed left to a ground unit of [team] in [cell] by the rival's slow fields, in thousandths. */
    fun slow(
        team: Int,
        cell: Int,
    ): Int = slowMilli[team][cell]

    /** The mineral [ship] could pick up now, or null. */
    fun oreInReach(ship: Ship): Ore? {
        var best: Ore? = null
        val reach = Fx.ONE * 6 / 5
        var bestDistance = square(reach)
        for (ore in oreList) {
            if (ore.carrier >= 0 || ore.fallTicks > 0) continue
            val d = Fx.dist2(ore.x - ship.x, ore.y - ship.y)
            if (d <= bestDistance) {
                best = ore
                bestDistance = d
            }
        }
        return best
    }

    /** Whether [ship] is over a bridge relay. */
    fun relayInReach(ship: Ship): Boolean =
        map.relays.any {
            Fx.dist2(Fx.center(it % map.width) - ship.x, Fx.center(it / map.width) - ship.y) <=
                square(rules.tetherRadius)
        }

    /** Why [seat] cannot build [type] on tile ([x], [y]) now, or null if it can. */
    fun buildProblem(
        seat: Int,
        type: Int,
        x: Int,
        y: Int,
    ): Reject? {
        val ship = ships[seat]
        if (!ship.alive) return Reject.SHIP_DOWN
        if (type !in catalog.structures.indices || !mission.structures[type]) return Reject.NOT_AVAILABLE
        if (!map.inside(x, y)) return Reject.BAD_TILE
        if (Fx.dist2(Fx.center(x) - ship.x, Fx.center(y) - ship.y) > square(rules.buildRadius)) return Reject.TOO_FAR
        val problem = siteProblem(ship.team, x, y)
        if (problem != null) return problem
        if (fluxes[ship.team] < catalog.structures[type].tiers[0].cost) return Reject.NOT_ENOUGH_FLUX
        return if (blocksRoute(map.cell(x, y), nav.bridgeUp)) Reject.WOULD_BLOCK_ROUTE else null
    }

    /** Why nothing of [team]'s can stand on tile ([x], [y]), leaving aside cost, reach and routes. */
    fun siteProblem(
        team: Int,
        x: Int,
        y: Int,
    ): Reject? {
        val cell = map.cell(x, y)
        return when {
            map.tile(cell) != Tile.OPEN -> Reject.BAD_TILE
            map.ingress[0].contains(cell) || map.ingress[1].contains(cell) -> Reject.KEEP_OUT
            structureAt[cell] != null -> Reject.OCCUPIED
            nearCore(1 - team, x, y) -> Reject.KEEP_OUT
            groundUnitIn(cell) -> Reject.UNITS_IN_WAY
            else -> null
        }
    }

    private fun nearCore(
        team: Int,
        x: Int,
        y: Int,
    ): Boolean {
        val dx = Fx.center(x) - map.coreCenterX(team)
        val dy = Fx.center(y) - map.coreCenterY(team)
        return Fx.dist2(dx, dy) < square(rules.coreKeepOut)
    }

    private fun groundUnitIn(cell: Int): Boolean {
        for (i in 0 until units.count) {
            if (!catalog.units[units.type[i]].air && cellOf(units.x[i], units.y[i]) == cell) return true
        }
        return false
    }

    /** Whether closing [extra], or raising bridge group [up], would cut the cores or any unit off. */
    private fun blocksRoute(
        extra: Int,
        up: Int,
    ): Boolean {
        mustReach.fill(false)
        for (i in 0 until units.count) {
            if (!catalog.units[units.type[i]].air) mustReach[cellOf(units.x[i], units.y[i])] = true
        }
        return !nav.stillConnected(extra, up, mustReach)
    }

    private fun cellOf(
        x: Int,
        y: Int,
    ): Int = map.cell(Fx.tile(x).coerceIn(0, map.width - 1), Fx.tile(y).coerceIn(0, map.height - 1))

    // ---- The tick -----------------------------------------------------------------------------------------

    /** Advances one tick, applying [commands] first in the order given. */
    fun step(commands: List<Command> = emptyList()) {
        eventList.clear()
        if (finished) {
            for (c in commands) eventList += CommandRejected(c, Reject.MATCH_OVER)
            return
        }
        for (c in commands) {
            val problem = apply(c)
            if (problem != null) eventList += CommandRejected(c, problem)
        }
        if (topologyChanged) refreshTopology()
        earn()
        moveShips()
        runStructures()
        spawn()
        moveUnits()
        indexUnits()
        runSpecials()
        fire()
        clearLosses()
        decide()
        tick++
    }

    // ---- Commands -----------------------------------------------------------------------------------------

    private fun apply(c: Command): Reject? {
        if (c.player !in 0 until SimConfig.SEATS || !seated(c.player)) return Reject.BAD_PLAYER
        val ship = ships[c.player]
        val team = ship.team
        return when (c) {
            is Move -> move(ship, c)
            is Build -> build(ship, c)
            is Upgrade -> own(team, c.id) { upgrade(it) }
            is Recycle -> own(team, c.id) { recycle(it) }
            is SetProduction -> own(team, c.id) { setProduction(it, c.unit) }
            is Tether -> tether(ship)
            is Deploy -> deploy(ship, c.counts)
            is SwitchBridges -> switchBridges(ship)
        }
    }

    private inline fun own(
        team: Int,
        id: Int,
        act: (Structure) -> Reject?,
    ): Reject? {
        val s = structure(id) ?: return Reject.NO_STRUCTURE
        return if (s.team != team) Reject.NOT_YOURS else act(s)
    }

    private fun move(
        ship: Ship,
        c: Move,
    ): Reject? {
        // A stick pushed into a corner is no faster than one pushed straight.
        val dx = c.dx.coerceIn(-Move.MAX, Move.MAX)
        val dy = c.dy.coerceIn(-Move.MAX, Move.MAX)
        val length = Fx.dist(dx, dy)
        ship.dx = if (length > Move.MAX) dx * Move.MAX / length else dx
        ship.dy = if (length > Move.MAX) dy * Move.MAX / length else dy
        return null
    }

    private fun build(
        ship: Ship,
        c: Build,
    ): Reject? {
        // Several builds can land on one tick, so routes must be judged against the latest ground.
        val problem = buildProblem(ship.seat, c.type, c.x, c.y)
        if (problem != null) return problem
        val cost = catalog.structures[c.type].tiers[0].cost
        fluxes[ship.team] -= cost
        val s = place(c.type, ship.team, c.x, c.y)
        s.invested = cost
        stats[ship.team].built++
        eventList += StructureBuilt(s.id, s.x, s.y, s.team)
        return null
    }

    private fun place(
        type: Int,
        team: Int,
        x: Int,
        y: Int,
    ): Structure {
        val s = Structure(nextId++, type, team, x, y, catalog.structures[type])
        s.hp = s.stats.hp
        if (s.def.kind == StructureKind.FABRICATOR) s.product = mission.units.indexOfFirst { it }
        insert(s)
        topologyChanged = true
        return s
    }

    private fun insert(s: Structure) {
        structureList += s
        structureAt[map.cell(s.x, s.y)] = s
        nav.occupied[map.cell(s.x, s.y)] = s.team + 1
    }

    private fun upgrade(s: Structure): Reject? {
        if (s.tier + 1 >= s.def.tiers.size) return Reject.MAX_TIER
        val next = s.def.tiers[s.tier + 1]
        if (fluxes[s.team] < next.cost) return Reject.NOT_ENOUGH_FLUX
        fluxes[s.team] -= next.cost
        s.invested += next.cost
        // The damage it has taken stays; only the new plating is fresh.
        s.hp += next.hp - s.stats.hp
        s.tier++
        topologyChanged = true
        eventList += StructureUpgraded(s.id, s.x, s.y)
        return null
    }

    private fun recycle(s: Structure): Reject? {
        // Damage lands after commands, so a structure still here at this point is standing.
        fluxes[s.team] += refund(s)
        remove(s, destroyed = false)
        return null
    }

    private fun remove(
        s: Structure,
        destroyed: Boolean,
    ) {
        structureList.remove(s)
        structureAt[map.cell(s.x, s.y)] = null
        nav.occupied[map.cell(s.x, s.y)] = 0
        topologyChanged = true
        if (destroyed) stats[s.team].structuresLost++
        eventList += StructureGone(s.id, s.x, s.y, s.type, s.team, destroyed)
    }

    private fun setProduction(
        s: Structure,
        unit: Int,
    ): Reject? {
        if (s.def.kind != StructureKind.FABRICATOR) return Reject.NO_STRUCTURE
        if (unit !in catalog.units.indices || !mission.units[unit]) return Reject.NOT_AVAILABLE
        if (s.product != unit) {
            s.product = unit
            s.progress = 0
        }
        return null
    }

    private fun tether(ship: Ship): Reject? {
        if (!ship.alive) return Reject.SHIP_DOWN
        // A delayed duplicate pickup command must never release the current load.
        if (ship.cargo != 0) return null
        val ore = oreInReach(ship) ?: return Reject.NOTHING_NEAR
        ore.carrier = ship.seat
        ore.pullTicks = SimConfig.TICK_HZ / 2
        ship.cargo = ore.id
        eventList += OreTethered(ship.seat)
        return null
    }

    private fun drop(ship: Ship) {
        ore(ship.cargo)?.carrier = -1
        ship.cargo = 0
    }

    private fun deploy(
        ship: Ship,
        counts: List<Int>,
    ): Reject? {
        val reserve = reserves[ship.team]
        if (counts.size != reserve.size || counts.any { it < 0 || it > rules.reserveCap }) return Reject.BAD_AMOUNT
        val total = counts.sum()
        if (total == 0) return Reject.BAD_AMOUNT
        if (counts.indices.any { counts[it] > reserve[it] }) return Reject.NOT_IN_RESERVE
        if (active(ship.team) + total > rules.activeCap) return Reject.FIELD_FULL
        for (i in counts.indices) {
            reserve[i] -= counts[i]
            leaving[ship.team][i] += counts[i]
        }
        stats[ship.team].launched += total
        eventList += ArmyLaunched(ship.seat, ship.team, total)
        return null
    }

    private fun switchBridges(ship: Ship): Reject? {
        if (!ship.alive) return Reject.SHIP_DOWN
        if (!relayInReach(ship)) return Reject.NOTHING_NEAR
        val up = 1 - nav.bridgeUp
        // Nobody is dropped into the chasm: the bridge that would go down has to be clear.
        for (cell in 0 until map.cells) {
            if (map.tile(cell).bridge && !map.walkable(cell, up) && groundUnitIn(cell)) return Reject.UNITS_IN_WAY
        }
        if (blocksRoute(Navigation.NONE, up)) return Reject.WOULD_BLOCK_ROUTE
        nav.bridgeUp = up
        topologyChanged = true
        eventList += BridgesSwitched(up)
        return null
    }

    // ---- Ground -------------------------------------------------------------------------------------------

    private fun refreshTopology() {
        topologyChanged = false
        nav.rebuild()
        for (field in slowMilli) field.fill(1000)
        for (s in structureList) {
            if (s.def.kind != StructureKind.SLOW) continue
            val field = slowMilli[1 - s.team]
            eachCellWithin(s.centerX, s.centerY, s.stats.range) { cell ->
                // The strongest field wins; they do not add up.
                field[cell] = minOf(field[cell], s.stats.slowMilli)
            }
        }
    }

    private inline fun eachCellWithin(
        x: Int,
        y: Int,
        radius: Int,
        visit: (Int) -> Unit,
    ) {
        val limit = square(radius)
        val top = maxOf(0, Fx.tile(y - radius))
        val bottom = minOf(map.height - 1, Fx.tile(y + radius))
        val left = maxOf(0, Fx.tile(x - radius))
        val right = minOf(map.width - 1, Fx.tile(x + radius))
        for (ty in top..bottom) {
            for (tx in left..right) {
                if (Fx.dist2(Fx.center(tx) - x, Fx.center(ty) - y) <= limit) visit(map.cell(tx, ty))
            }
        }
    }

    // ---- Economy ------------------------------------------------------------------------------------------

    private fun earn() {
        for (team in 0 until SimConfig.TEAMS) {
            incomeAcc[team] += incomes[team]
            while (incomeAcc[team] >= FLUX_UNIT) {
                incomeAcc[team] -= FLUX_UNIT
                fluxes[team]++
            }
        }
        if (tick > 0 && tick % rules.surgeTicks == 0) {
            surgeMilli += rules.surgeMilli
            eventList += OreSurge(surgeMilli)
        }
        if (tick == rules.overloadTicks) eventList += CoresOverloaded
        if (overloaded) {
            for (team in 0 until SimConfig.TEAMS) coreHps[team] = maxOf(0, coreHps[team] - rules.overloadDrain)
        }
        for (ore in oreList) {
            if (ore.fallTicks > 0 && --ore.fallTicks == 0) eventList += OreLanded(Fx.tile(ore.x), Fx.tile(ore.y))
        }
        if (--oreTimer <= 0) {
            oreTimer = mission.oreEveryTicks
            if (oreList.count { it.carrier < 0 } < mission.oreCap) dropOre()
        }
    }

    /** Sends a mineral down on a free site, taking turns between the allied third, the rival third and the middle. */
    private fun dropOre() {
        for (attempt in 0 until ZONES) {
            val zone = (oreTurn + attempt) % ZONES
            val free =
                map.oreSites.indices.filter { i ->
                    map.oreZone[i] == zone && oreList.none { cellOf(it.x, it.y) == map.oreSites[i] }
                }
            if (free.isEmpty()) continue
            val cell = map.oreSites[free[rng.nextInt(free.size)]]
            val ore = Ore(nextId++)
            ore.x = Fx.center(cell % map.width)
            ore.y = Fx.center(cell / map.width)
            ore.rich = map.tile(cell) == Tile.RICH_ORE
            ore.value = share(share(rules.oreValue, if (ore.rich) rules.richMilli else 1000), surgeMilli)
            ore.fallTicks = rules.oreFallTicks
            oreList += ore
            eventList += OreFalling(cell % map.width, cell / map.width)
            oreTurn = (zone + 1) % ZONES
            return
        }
    }

    private fun toCore(ship: Ship) {
        ship.x = map.coreCenterX(ship.team)
        ship.y = map.coreCenterY(ship.team)
        // Two pilots start side by side, not on top of each other.
        if (ship.seat == SimConfig.JOINER_SEAT) ship.y += Fx.ONE
        if (ship.seat == SimConfig.HOST_SEAT && !solo) ship.y -= Fx.ONE
    }

    private fun moveShips() {
        for (ship in ships) {
            if (!seated(ship.seat)) continue
            if (!ship.alive) {
                if (--ship.respawnTicks == 0) {
                    toCore(ship)
                    ship.hp = rules.shipHp
                    eventList += ShipReturned(ship.seat)
                }
                continue
            }
            val speed = if (ship.cargo != 0) rules.shipLoadedSpeed else rules.shipSpeed
            ship.x = (ship.x + speed * ship.dx / Move.MAX).coerceIn(Fx.HALF, (map.width shl Fx.SHIFT) - Fx.HALF)
            ship.y = (ship.y + speed * ship.dy / Move.MAX).coerceIn(Fx.HALF, (map.height shl Fx.SHIFT) - Fx.HALF)
            val home = Fx.dist2(ship.x - map.coreCenterX(ship.team), ship.y - map.coreCenterY(ship.team))
            val regen = if (home <= square(HOME_RADIUS)) rules.shipCoreRegen else rules.shipRegen
            ship.hp = minOf(rules.shipHp, ship.hp + regen / SimConfig.TICK_HZ)
            if (ship.cargo != 0) tow(ship)
        }
    }

    private fun tow(ship: Ship) {
        val ore = ore(ship.cargo)
        if (ore == null) {
            ship.cargo = 0
            return
        }
        // Ease in for half a second, then follow with drag. Integer steps keep peers in sync.
        val dx = ship.x - ore.x
        val dy = ship.y - ore.y
        val length = Fx.dist(dx, dy)
        val slack = Fx.ONE / 3
        if (length > slack) {
            val drag = 5 + ore.pullTicks * ore.pullTicks / 8
            val step = maxOf(1, (length - slack) / drag)
            ore.x += (dx.toLong() * step / length).toInt()
            ore.y += (dy.toLong() * step / length).toInt()
        }
        if (ore.pullTicks > 0 && --ore.pullTicks > 0) return
        for (s in structureList) {
            if (s.team != ship.team || s.def.kind != StructureKind.REFINERY || s.queued >= rules.refineryQueue) continue
            val reach = square(s.stats.range)
            if (Fx.dist2(ore.x - s.centerX, ore.y - s.centerY) > reach &&
                Fx.dist2(ship.x - s.centerX, ship.y - s.centerY) > reach
            ) {
                continue
            }
            // From here the mineral is the refinery's: it leaves the field, so it can only ever pay once.
            if (s.queued == 0) s.refineTicks = rules.refineTicks
            val value = share(ore.value, s.stats.yieldMilli)
            s.queue[s.queued++] = value
            oreList.remove(ore)
            ship.cargo = 0
            stats[ship.team].oreDelivered++
            eventList += OreDelivered(ship.seat, s.x, s.y)
            return
        }
    }

    private fun runStructures() {
        for (s in structureList) {
            val tier = s.stats
            if (s.cooldown > 0) s.cooldown--
            if (s.jamTicks > 0) s.jamTicks--
            if (tier.regen > 0) s.hp = minOf(tier.hp, s.hp + tier.regen / SimConfig.TICK_HZ)
            when (s.def.kind) {
                StructureKind.REFINERY -> {
                    refine(s)
                }

                StructureKind.FABRICATOR -> {
                    fabricate(s)
                }

                else -> {}
            }
        }
    }

    private fun refine(s: Structure) {
        if (s.queued == 0 || --s.refineTicks > 0) return
        val paid = s.queue[0]
        for (i in 1 until s.queued) s.queue[i - 1] = s.queue[i]
        s.queue[--s.queued] = 0
        s.refineTicks = if (s.queued > 0) rules.refineTicks else 0
        fluxes[s.team] += paid
        stats[s.team].fluxMined += paid
        eventList += FluxPaid(s.team, paid, s.x, s.y)
    }

    private fun fabricate(s: Structure) {
        if (s.product < 0) return
        val needed = catalog.units[s.product].productionTicks * 1000
        if (s.progress < needed) s.progress += share(s.stats.productionMilli, surgeMilli)
        // A full reserve holds the finished unit on the line until there is room.
        if (s.progress >= needed && reserveTotal(s.team) < rules.reserveCap) {
            s.progress -= needed
            reserves[s.team][s.product]++
        }
    }

    // ---- Units --------------------------------------------------------------------------------------------

    private fun spawn() {
        for (team in 0 until SimConfig.TEAMS) {
            if (spawnTimer[team] > 0) {
                spawnTimer[team]--
                continue
            }
            if (leaving[team].all { it == 0 }) continue
            spawnTimer[team] = rules.spawnTicks
            for (cell in map.ingress[team]) {
                if (nav.distance[team][cell] == Navigation.UNREACHABLE || units.count == units.capacity) continue
                val type = launchOrder.firstOrNull { leaving[team][it] > 0 } ?: break
                leaving[team][type]--
                units.add(
                    nextId++,
                    type,
                    team,
                    Fx.center(cell % map.width),
                    Fx.center(cell / map.width),
                    catalog.units[type].hp,
                )
            }
        }
    }

    private fun moveUnits() {
        var i = 0
        while (i < units.count) {
            units.lastX[i] = units.x[i]
            units.lastY[i] = units.y[i]
            if (units.cooldown[i] > 0) units.cooldown[i]--
            val def = catalog.units[units.type[i]]
            // A unit that strikes the core is spent, and the last one takes its place.
            if (if (def.air) fly(i, def) else walk(i, def)) units.remove(i) else i++
        }
    }

    /** Moves air unit [i] straight at the rival core. Returns true if it struck. */
    private fun fly(
        i: Int,
        def: UnitDef,
    ): Boolean {
        val goal = 1 - units.team[i]
        val dx = map.coreCenterX(goal) - units.x[i]
        val dy = map.coreCenterY(goal) - units.y[i]
        val distance = Fx.dist(dx, dy)
        if (distance <= Fx.ONE) {
            strike(i, def)
            return true
        }
        // Far out the flight keeps its spread; it closes up on the core.
        val spread = minOf(distance / 3, FLIGHT_SPREAD)
        val aimX = dx + (laneX(units.id[i]).toLong() * spread / LANE_WIDTH).toInt()
        val aimY = dy + (laneY(units.id[i]).toLong() * spread / LANE_WIDTH).toInt()
        advance(i, aimX, aimY, pace(i, def))
        return false
    }

    /** Moves ground unit [i] one step down its field. Returns true if it struck the core. */
    private fun walk(
        i: Int,
        def: UnitDef,
    ): Boolean {
        val team = units.team[i]
        val cell = cellOf(units.x[i], units.y[i])
        val breaching = def.special == UnitSpecial.BREACH
        val field = if (breaching) nav.breach[team] else nav.distance[team]
        if (field[cell] == 0) {
            strike(i, def)
            return true
        }
        if (field[cell] == Navigation.UNREACHABLE) return false
        val next = nav.descend(field, cell, units.id[i])
        if (breaching) {
            val wall = structureAt[next]
            if (wall != null) {
                if (units.cooldown[i] == 0) {
                    units.cooldown[i] = def.specialCooldownTicks
                    hurt(wall, def.specialPower)
                    eventList += BreachBlow(wall.x, wall.y)
                }
                return false
            }
        }
        val pace = (pace(i, def).toLong() * slowMilli[team][cell] / 1000).toInt()
        // A line between a point in this cell and one in the next stays inside the two, so nobody clips a wall.
        val dx = Fx.center(next % map.width) + laneX(units.id[i]) - units.x[i]
        val dy = Fx.center(next / map.width) + laneY(units.id[i]) - units.y[i]
        advance(i, dx, dy, pace)
        return false
    }

    /** Each unit keeps its own line down the road, so a swarm fills it instead of marching in single file. */
    private fun laneX(id: Int): Int = id * 7919 % (2 * LANE_STEPS + 1) * (LANE_WIDTH / LANE_STEPS) - LANE_WIDTH

    private fun laneY(id: Int): Int = id * 6101 % (2 * LANE_STEPS + 1) * (LANE_WIDTH / LANE_STEPS) - LANE_WIDTH

    /** Speed of unit [i], a few percent either way of its type's. */
    private fun pace(
        i: Int,
        def: UnitDef,
    ): Int = share(def.speed, 940 + units.id[i] * 31 % 121)

    private fun advance(
        i: Int,
        dx: Int,
        dy: Int,
        pace: Int,
    ) {
        val distance = Fx.dist(dx, dy)
        if (distance <= pace) {
            units.x[i] += dx
            units.y[i] += dy
        } else {
            units.x[i] += (dx.toLong() * pace / distance).toInt()
            units.y[i] += (dy.toLong() * pace / distance).toInt()
        }
    }

    private fun strike(
        i: Int,
        def: UnitDef,
    ) {
        val core = 1 - units.team[i]
        coreHps[core] = maxOf(0, coreHps[core] - def.impact)
        eventList += CoreHit(core, units.type[i], units.x[i], units.y[i])
    }

    /** Sorts the units into cells and lists the shield bearers, for this tick's combat. */
    private fun indexUnits() {
        cellHead.fill(-1)
        shielderCount.fill(0)
        teamUnits.fill(0)
        for (i in units.count - 1 downTo 0) {
            val cell = cellOf(units.x[i], units.y[i])
            cellNext[i] = cellHead[cell]
            cellHead[cell] = i
            val team = units.team[i]
            teamUnits[team]++
            if (catalog.units[units.type[i]].special == UnitSpecial.SHIELD) {
                shielders[team][shielderCount[team]++] = i
            }
        }
    }

    private fun runSpecials() {
        for (i in 0 until units.count) {
            val def = catalog.units[units.type[i]]
            if (def.special != UnitSpecial.JAM || units.cooldown[i] > 0) continue
            var any = false
            for (s in structureList) {
                if (s.team == units.team[i] || s.def.kind != StructureKind.TURRET) continue
                if (Fx.dist2(s.centerX - units.x[i], s.centerY - units.y[i]) > square(def.specialRange)) continue
                // Jams do not add up: a second pulse on a jammed turret is wasted.
                if (s.jamTicks > 0) continue
                s.jamTicks = def.specialTicks
                any = true
            }
            if (any) {
                units.cooldown[i] = def.specialCooldownTicks
                eventList += JamPulse(units.x[i], units.y[i], def.specialRange)
            }
        }
    }

    // ---- Combat -------------------------------------------------------------------------------------------

    private fun fire() {
        for (s in structureList) {
            if (s.def.kind != StructureKind.TURRET || s.cooldown > 0 || s.jamTicks > 0 || s.hp <= 0) continue
            val tier = s.stats
            // First whatever is marching on the core, then pilots, then buildings.
            val unit = if (teamUnits[1 - s.team] > 0) unitTarget(s, tier) else -1
            if (unit >= 0) {
                val x = units.x[unit]
                val y = units.y[unit]
                if (tier.splash > 0) blast(s, tier, x, y) else hurtUnit(s, unit, tier.damage)
                shot(s, tier, x, y)
                continue
            }
            val ship = if (tier.targets and Targets.SHIP != 0) shipTarget(s, tier) else null
            if (ship != null) {
                ship.hp -= tier.damage
                shot(s, tier, ship.x, ship.y)
                continue
            }
            val wall = if (tier.targets and Targets.STRUCTURE != 0) structureTarget(s, tier) else null
            if (wall != null) {
                hurt(wall, tier.damage)
                shot(s, tier, wall.centerX, wall.centerY)
            }
        }
    }

    private fun shot(
        s: Structure,
        tier: StructureTier,
        x: Int,
        y: Int,
    ) {
        s.cooldown = tier.cooldownTicks
        eventList += ShotFired(s.id, s.type, s.team, s.x, s.y, x, y, tier.splash)
    }

    private fun hittable(
        unit: Int,
        targets: Int,
    ): Boolean {
        val mask = if (catalog.units[units.type[unit]].air) Targets.AIR else Targets.GROUND
        return units.hp[unit] > 0 && targets and mask != 0
    }

    /** The unit in range that is closest to finishing its run, or -1. */
    private fun unitTarget(
        s: Structure,
        tier: StructureTier,
    ): Int {
        val limit = square(tier.range)
        val enemy = 1 - s.team
        val field = nav.distance[enemy]
        var best = -1
        var bestLeft = Int.MAX_VALUE
        val reach = tier.range + Fx.ONE
        for (ty in maxOf(0, Fx.tile(s.centerY - reach))..minOf(map.height - 1, Fx.tile(s.centerY + reach))) {
            for (tx in maxOf(0, Fx.tile(s.centerX - reach))..minOf(map.width - 1, Fx.tile(s.centerX + reach))) {
                val cell = map.cell(tx, ty)
                var i = cellHead[cell]
                while (i >= 0) {
                    if (units.team[i] == enemy && hittable(i, tier.targets) &&
                        Fx.dist2(units.x[i] - s.centerX, units.y[i] - s.centerY) <= limit
                    ) {
                        val left =
                            if (catalog.units[units.type[i]].air) {
                                Fx.dist(units.x[i] - map.coreCenterX(s.team), units.y[i] - map.coreCenterY(s.team)) shr
                                    Fx.SHIFT
                            } else {
                                field[cell]
                            }
                        if (left < bestLeft) {
                            best = i
                            bestLeft = left
                        }
                    }
                    i = cellNext[i]
                }
            }
        }
        return best
    }

    private fun shipTarget(
        s: Structure,
        tier: StructureTier,
    ): Ship? =
        ships.firstOrNull {
            it.team != s.team && it.alive && it.hp > 0 &&
                Fx.dist2(it.x - s.centerX, it.y - s.centerY) <= square(tier.range)
        }

    private fun structureTarget(
        s: Structure,
        tier: StructureTier,
    ): Structure? {
        var best: Structure? = null
        var bestDistance = square(tier.range)
        for (other in structureList) {
            if (other.team == s.team || other.hp <= 0) continue
            val d = Fx.dist2(other.centerX - s.centerX, other.centerY - s.centerY)
            if (d <= bestDistance) {
                best = other
                bestDistance = d
            }
        }
        return best
    }

    private fun blast(
        s: Structure,
        tier: StructureTier,
        x: Int,
        y: Int,
    ) {
        val limit = square(tier.splash)
        val reach = tier.splash + Fx.ONE
        for (ty in maxOf(0, Fx.tile(y - reach))..minOf(map.height - 1, Fx.tile(y + reach))) {
            for (tx in maxOf(0, Fx.tile(x - reach))..minOf(map.width - 1, Fx.tile(x + reach))) {
                var i = cellHead[map.cell(tx, ty)]
                while (i >= 0) {
                    if (units.team[i] != s.team && hittable(i, tier.targets) &&
                        Fx.dist2(units.x[i] - x, units.y[i] - y) <= limit
                    ) {
                        hurtUnit(s, i, tier.damage)
                    }
                    i = cellNext[i]
                }
            }
        }
    }

    private fun hurtUnit(
        by: Structure,
        i: Int,
        damage: Int,
    ) {
        units.hp[i] -= share(damage, shieldMilli(i))
        if (units.hp[i] > 0) return
        by.kills++
        stats[by.team].kills++
    }

    /** Share of damage unit [i] takes: less beside a shield bearer. Bearers do not shield themselves or add up. */
    private fun shieldMilli(i: Int): Int {
        val team = units.team[i]
        for (k in 0 until shielderCount[team]) {
            val bearer = shielders[team][k]
            if (bearer == i || units.hp[bearer] <= 0) continue
            val def = catalog.units[units.type[bearer]]
            val d = Fx.dist2(units.x[i] - units.x[bearer], units.y[i] - units.y[bearer])
            if (d <= square(def.specialRange)) return def.specialPower
        }
        return 1000
    }

    private fun hurt(
        s: Structure,
        damage: Int,
    ) {
        s.hp -= damage
    }

    // ---- Losses and the result ----------------------------------------------------------------------------

    private fun clearLosses() {
        var i = 0
        while (i < units.count) {
            if (units.hp[i] > 0) {
                i++
                continue
            }
            eventList += UnitKilled(units.type[i], units.team[i], units.x[i], units.y[i])
            teamUnits[units.team[i]]--
            units.remove(i)
        }
        var k = 0
        while (k < structureList.size) {
            if (structureList[k].hp <= 0) remove(structureList[k], destroyed = true) else k++
        }
        for (ship in ships) {
            if (!ship.alive || ship.hp > 0) continue
            if (ship.cargo != 0) drop(ship)
            ship.respawnTicks = rules.shipRespawnTicks
            stats[ship.team].shipsLost++
            eventList += ShipLost(ship.seat, ship.x, ship.y)
        }
    }

    private fun decide() {
        val alliesDown = coreHps[SimConfig.ALLIES] == 0
        val rivalsDown = coreHps[SimConfig.RIVALS] == 0
        outcome =
            when {
                alliesDown && rivalsDown -> Outcome.DRAW
                alliesDown -> Outcome.RIVALS_WON
                rivalsDown -> Outcome.ALLIES_WON
                else -> return
            }
        eventList += MatchEnded(outcome)
    }

    // ---- State --------------------------------------------------------------------------------------------

    private fun sync(io: StateIo) {
        tick = io.int(tick)
        outcome = Outcome.entries[io.int(outcome.ordinal)]
        rng.state = io.long(rng.state)
        nextId = io.int(nextId)
        io.ints(fluxes)
        io.ints(incomeAcc)
        io.ints(coreHps)
        io.ints(spawnTimer)
        for (a in reserves) io.ints(a)
        for (a in leaving) io.ints(a)
        oreTimer = io.int(oreTimer)
        oreTurn = io.int(oreTurn)
        surgeMilli = io.int(surgeMilli)
        nav.bridgeUp = io.int(nav.bridgeUp)
        for (ship in ships) ship.sync(io)
        for (s in stats) s.sync(io)

        val ores = io.int(oreList.size)
        if (io.loading) oreList.clear()
        for (i in 0 until ores) {
            val id = io.int(if (io.loading) 0 else oreList[i].id)
            if (io.loading) oreList += Ore(id)
            oreList[i].sync(io)
        }
        val standing = io.int(structureList.size)
        if (io.loading) {
            structureList.clear()
            structureAt.fill(null)
            nav.occupied.fill(0)
        }
        for (i in 0 until standing) {
            val s = if (io.loading) null else structureList[i]
            val id = io.int(s?.id ?: 0)
            val type = io.int(s?.type ?: 0)
            val team = io.int(s?.team ?: 0)
            val x = io.int(s?.x ?: 0)
            val y = io.int(s?.y ?: 0)
            if (s == null) insert(Structure(id, type, team, x, y, catalog.structures[type]))
            structureList[i].sync(io)
        }
        units.sync(io)
    }

    /** The whole state, for a phone that has to catch up. */
    fun save(): IntArray {
        // Routes are not saved, so they must be what a load would work out.
        if (topologyChanged) refreshTopology()
        return StateWriter().also(::sync).result()
    }

    /** Replaces the state with one from [save] of a match with the same setup. */
    fun load(state: IntArray) {
        val reader = StateReader(state)
        sync(reader)
        require(reader.finished) { "saved state is too long" }
        eventList.clear()
        refreshTopology()
        indexUnits()
    }

    /** A number that differs, all but surely, if anything that affects the rest of the match differs. */
    fun stateHash(): Long {
        hasher.reset()
        sync(hasher)
        return hasher.hash
    }

    companion object {
        /** Income accumulates in thousandths of a Flux a second, a tick at a time. */
        private const val FLUX_UNIT = 1000 * SimConfig.TICK_HZ
        private const val ZONES = 3
        private const val NEVER = Int.MAX_VALUE

        private const val HOME_RADIUS = 4 * Fx.ONE

        /** How far from the middle of the road a unit's own line can be. */
        private const val LANE_WIDTH = Fx.ONE * 3 / 10
        private const val LANE_STEPS = 64
        private const val FLIGHT_SPREAD = 3 * Fx.ONE

        private fun square(v: Int): Long = v.toLong() * v

        /** [v] times [milli] thousandths, rounded down. */
        fun share(
            v: Int,
            milli: Int,
        ): Int = (v.toLong() * milli / 1000).toInt()
    }
}
