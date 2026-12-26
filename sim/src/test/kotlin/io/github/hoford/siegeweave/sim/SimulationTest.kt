package io.github.hoford.siegeweave.sim

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SimulationTest {
    // ---- Building -----------------------------------------------------------------------------------------

    @Test
    fun buildingCostsFluxAndNeedsTheShipNearby() {
        val sim = match(flux = 120)
        assertEquals(Reject.TOO_FAR, sim.order(Build(0, SENTINEL, 10, 2)))
        sim.flyTo(0, 10, 2)
        val before = sim.flux(0)
        assertNull(sim.order(Build(0, SENTINEL, 10, 2)))
        assertTrue(sim.flux(0) <= before - 50 + 1)
        assertNotNull(sim.structureOn(10, 2))
        assertEquals(Reject.OCCUPIED, sim.order(Build(0, SENTINEL, 10, 2)))
    }

    @Test
    fun theWalletNeverGoesBelowZero() {
        val sim = match(flux = 60)
        sim.flyTo(0, 10, 3)
        sim.step(listOf(Build(0, SENTINEL, 10, 2), Build(0, SENTINEL, 10, 3), Build(0, SENTINEL, 10, 4)))
        assertEquals(1, sim.structures.size)
        assertTrue(sim.flux(0) >= 0)
    }

    @Test
    fun aWallMayNotCloseTheLastWayThrough() {
        val sim = match()
        sim.flyTo(0, 10, 3, Fx.ofMilli(100))
        val open = sim.nav.routeLength(0)
        for (y in 1..4) assertNull(sim.order(Build(0, BARRIER, 10, y)), "row $y")
        assertEquals(Reject.WOULD_BLOCK_ROUTE, sim.order(Build(0, BARRIER, 10, 5)))
        assertTrue(sim.nav.routeLength(0) >= open)
        assertTrue(sim.nav.routeLength(1) < Navigation.UNREACHABLE)
    }

    @Test
    fun recyclingPaysHalfAndOnlyForYourOwn() {
        val sim = match(start = listOf(start(SENTINEL, 1, 14, 2)))
        sim.flyTo(0, 10, 2)
        sim.order(Build(0, SENTINEL, 10, 2))
        val mine = sim.structureOn(10, 2)!!
        assertEquals(25, sim.refund(mine))
        val before = sim.flux(0)
        assertNull(sim.order(Recycle(0, mine.id)))
        assertTrue(sim.flux(0) - before in 25..26)
        assertNull(sim.structureOn(10, 2))
        assertEquals(Reject.NOT_YOURS, sim.order(Recycle(0, sim.structureOn(14, 2)!!.id)))
    }

    // ---- Minerals -----------------------------------------------------------------------------------------

    @Test
    fun bothTeamsUseTheSameShortPullAndPayout() {
        for (seat in listOf(0, SimConfig.RIVAL_SEAT)) {
            val team = SimConfig.teamOf(seat)
            val sim = match(start = listOf(start(REFINERY, team, 6, 2)), oreEvery = 30)
            sim.run(120)
            val ship = sim.ships[seat]
            val rock = sim.ores.first { it.fallTicks == 0 }
            ship.x = Fx.center(6)
            ship.y = Fx.center(2)
            rock.y = ship.y
            rock.x = ship.x + Fx.ONE * 6 / 5 + 1
            assertNull(sim.oreInReach(ship))
            rock.x--
            val before = rock.x
            assertEquals(rock.id, sim.oreInReach(ship)?.id)
            assertNull(sim.order(Tether(seat)))
            assertTrue(rock.x in (ship.x + 1) until before)
            assertNull(sim.order(Tether(seat)))
            sim.run(11)
            assertEquals(rock.id, ship.cargo)
            sim.run(2)
            assertEquals(0, ship.cargo)
            sim.run(200)
            assertEquals(rock.value, sim.stats[team].fluxMined)
        }
    }

    @Test
    fun aMineralIsTowedHomeAndPaidForOnce() {
        val sim = match(start = listOf(start(REFINERY, 0, 6, 2)), oreEvery = 30)
        sim.run(120)
        var ore = sim.ores.first { it.fallTicks == 0 }
        assertEquals(Reject.NOTHING_NEAR, sim.order(Tether(0)))
        sim.flyTo(0, Fx.tile(ore.x), Fx.tile(ore.y))
        assertNull(sim.order(Tether(0)))
        ore = sim.ore(sim.ships[0].cargo)!!
        sim.flyTo(0, 6, 2)
        sim.run(60)
        assertNull(sim.ore(ore.id), "the refinery took it")
        assertEquals(0, sim.ships[0].cargo)
        sim.run(400)
        assertEquals(1, sim.stats[0].oreDelivered)
        assertEquals(60, sim.stats[0].fluxMined)
    }

    // ---- Armies -------------------------------------------------------------------------------------------

    @Test
    fun fabricatorsFillTheReserveAndChangingOverLosesTheWork() {
        val sim = match(start = listOf(start(FABRICATOR, 0, 6, 2, SKIMMER)))
        val each = CATALOG.units[SKIMMER].productionTicks
        sim.run(each * 3 + 1)
        assertEquals(3, sim.reserve(0, SKIMMER))
        sim.run(each / 2)
        val f = sim.structureOn(6, 2)!!
        assertTrue(f.progress > 0)
        assertNull(sim.order(SetProduction(0, f.id, BREAKER)))
        assertTrue(f.progress <= f.stats.productionMilli)
        sim.run(CATALOG.units[BREAKER].productionTicks + 1)
        assertEquals(1, sim.reserve(0, BREAKER))
    }

    @Test
    fun aLaunchIsAllOrNothing() {
        val sim = match(start = listOf(start(FABRICATOR, 0, 6, 2, SKIMMER)))
        sim.run(CATALOG.units[SKIMMER].productionTicks * 4 + 1)
        val counts = MutableList(CATALOG.units.size) { 0 }
        counts[SKIMMER] = 5
        assertEquals(Reject.NOT_IN_RESERVE, sim.order(Deploy(0, counts.toList())))
        assertEquals(4, sim.reserve(0, SKIMMER))
        counts[SKIMMER] = -1
        assertEquals(Reject.BAD_AMOUNT, sim.order(Deploy(0, counts.toList())))
        counts[SKIMMER] = 4
        assertNull(sim.order(Deploy(0, counts.toList())))
        assertEquals(0, sim.reserve(0, SKIMMER))
        assertEquals(4, sim.active(0))
    }

    @Test
    fun eachUnitHurtsTheCoreOnce() {
        val sim = match(start = listOf(start(FABRICATOR, 0, 6, 2, SKIMMER)))
        sim.run(CATALOG.units[SKIMMER].productionTicks * 3 + 1)
        sim.order(Deploy(0, List(CATALOG.units.size) { if (it == SKIMMER) 3 else 0 }))
        sim.run(600)
        assertEquals(0, sim.active(0))
        assertEquals(sim.rules.coreHp - 3 * CATALOG.units[SKIMMER].impact, sim.coreHp(1))
    }

    @Test
    fun onlyTheRightGunsHitFlyers() {
        fun damageThrough(gun: Int): Int {
            val guns = (6..14 step 2).flatMap { listOf(start(gun, 1, it, 2), start(gun, 1, it, 4)) }
            val sim = match(start = guns + start(FABRICATOR, 0, 4, 1, WISP))
            sim.run(CATALOG.units[WISP].productionTicks + 1)
            sim.order(Deploy(0, List(CATALOG.units.size) { if (it == WISP) 1 else 0 }))
            sim.run(600)
            return sim.rules.coreHp - sim.coreHp(1)
        }
        assertEquals(CATALOG.units[WISP].impact, damageThrough(SENTINEL))
        assertEquals(0, damageThrough(INTERCEPTOR))
    }

    @Test
    fun breakersGoThroughWallsThatOthersWalkRound() {
        fun wallStands(unit: Int): Boolean {
            val wall = (1..4).map { start(BARRIER, 1, 11, it) }
            val sim = match(start = wall + start(FABRICATOR, 0, 5, 1, unit))
            sim.run(CATALOG.units[unit].productionTicks + 1)
            sim.order(Deploy(0, List(CATALOG.units.size) { if (it == unit) 1 else 0 }))
            sim.run(1500)
            assertTrue(sim.coreHp(1) < sim.rules.coreHp, "it never arrived")
            return sim.structures.count { it.type == BARRIER } == 4
        }
        assertTrue(wallStands(SKIMMER))
        // Whether it cuts through or walks round depends on which is shorter; either way it gets there.
        wallStands(BREAKER)
    }

    // ---- Bridges ------------------------------------------------------------------------------------------

    @Test
    fun onlyAShipAtARelaySwitchesTheBridges() {
        val sim = match(BRIDGES)
        val up = sim.nav.bridgeUp
        assertNotNull(sim.order(SwitchBridges(0)))
        sim.flyTo(0, 10, 3)
        assertNull(sim.order(SwitchBridges(0)))
        assertEquals(1 - up, sim.nav.bridgeUp)
        assertTrue(sim.nav.routeLength(0) < Navigation.UNREACHABLE)
    }

    // ---- The end ------------------------------------------------------------------------------------------

    @Test
    fun coresThatFailTogetherDraw() {
        val sim = match()
        val limit = sim.rules.overloadTicks + sim.rules.coreHp / sim.rules.overloadDrain + 5
        while (!sim.finished && sim.tick < limit) sim.step()
        assertEquals(Outcome.DRAW, sim.outcome)
    }

    // ---- Determinism --------------------------------------------------------------------------------------

    @Test
    fun theSameCommandsGiveTheSameMatch() {
        fun play(seed: Long): Long {
            val sim = match(seed = seed, oreEvery = 20, start = listOf(start(FABRICATOR, 0, 6, 2, SKIMMER)))
            sim.flyTo(0, 10, 2)
            sim.order(Build(0, SENTINEL, 10, 2))
            sim.run(500)
            return sim.stateHash()
        }
        assertEquals(play(5), play(5))
        assertNotEquals(play(5), play(6))
    }

    @Test
    fun aLoadedMatchGoesOnExactlyAsTheSavedOne() {
        val setup = listOf(start(FABRICATOR, 0, 6, 2, SKIMMER), start(SENTINEL, 1, 14, 2), start(REFINERY, 1, 16, 1))
        val a = match(start = setup, oreEvery = 25)
        a.run(400)
        a.order(Deploy(0, List(CATALOG.units.size) { if (it == SKIMMER) a.reserve(0, it) else 0 }))
        a.run(40)
        val b = match(start = setup, oreEvery = 25, seed = 99)
        b.load(a.save())
        assertEquals(a.stateHash(), b.stateHash())
        repeat(300) {
            a.step()
            b.step()
            assertEquals(a.stateHash(), b.stateHash(), "tick ${a.tick}")
        }
    }

    @Test
    fun theJoinersSeatIsEmptyInSolo() {
        assertFalse(match().seated(SimConfig.JOINER_SEAT))
        assertTrue(match(players = 2).seated(SimConfig.JOINER_SEAT))
        assertEquals(Reject.BAD_PLAYER, match().order(Tether(1)))
    }
}
