package io.github.hoford.siegeweave.uirc

import io.github.hoford.siegeweave.content.ContentLoader
import io.github.hoford.siegeweave.sim.Deploy
import io.github.hoford.siegeweave.sim.MatchSetup
import io.github.hoford.siegeweave.sim.Move
import io.github.hoford.siegeweave.sim.Simulation
import io.github.hoford.siegeweave.sim.Tether
import io.github.hoford.siegeweave.sim.Upgrade
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MatchActionsTest {
    private val content = ContentLoader.load()
    private val sim =
        Simulation(MatchSetup(content.catalog, content.mission(7), content.difficulty("normal"), 1, 1))
    private val input = MatchUiInput(content.catalog.units.size)

    private fun tap(
        name: String,
        value: String? = null,
    ) = MatchActions.resolve(name, value, sim, 0, input)

    @Test
    fun `picking a structure starts placing it`() {
        assertEquals(MatchAction.Place(content.catalog.structure("lance")), tap("pick", "lance"))
        assertEquals(MatchAction.None, tap("pick", "castle"))
    }

    @Test
    fun `retired cargo controls cannot send commands`() {
        assertEquals(MatchAction.None, tap("grab"))
        assertEquals(MatchAction.None, tap("drop"))
    }

    @Test
    fun `an upgrade needs a structure of one's own`() {
        assertEquals(MatchAction.None, tap("upgrade"))
        val rivals = sim.structures.first { it.team == 1 }
        input.selected = rivals.id
        assertEquals(MatchAction.None, tap("upgrade"))
        assertEquals(MatchAction.None, tap("recycle"))
        val mine = sim.structures.first { it.team == 0 }
        input.selected = mine.id
        val expected = if (mine.def.tiers[1].cost > sim.flux(0)) null else Upgrade(0, mine.id)
        val action = tap("upgrade")
        if (expected == null) assertIs<MatchAction.Hint>(action) else assertEquals(MatchAction.Submit(expected), action)
    }

    @Test
    fun `launching with an empty reserve explains itself`() {
        assertEquals(MatchAction.Hint("not_in_reserve"), tap("deploy", "100"))
    }

    @Test
    fun `a launch takes a share of the units left in`() {
        val fabricator = sim.catalog.structure("fabricator")
        while (sim.reserveTotal(0) < 3) {
            if (sim.structures.none { it.team == 0 && it.type == fabricator }) {
                error("mission 7 starts without a fabricator")
            }
            sim.step()
            check(sim.tick < 10_000)
        }
        val half = assertIs<MatchAction.Submit>(tap("deploy", "50"))
        val counts = assertIs<Deploy>(half.command).counts
        for (i in counts.indices) assertEquals((sim.reserve(0, i) + 1) / 2, counts[i])
        assertTrue(half.deselect)
        input.armyOpen = true
        val vars = MatchVariables(sim, 0)
        vars.read(input)
        assertEquals(counts.sum().toFloat(), vars.value("sending"))
        input.cycle(1, sim)
        assertEquals(100, input.share)
        input.cycle(1, sim)
        assertEquals(25, input.share)
        input.cycle(-1, sim)
        assertEquals(100, input.share)
        input.takes.fill(false)
        assertEquals(MatchAction.Hint("not_in_reserve"), tap("deploy", "100"))
    }

    @Test
    fun `the variables name the documents that exist for the state`() {
        val v = MatchVariables(sim, 0)
        v.read(input)
        assertEquals("palette_07", v.bottomDocument)
        assertEquals(v.names.size, v.names.toSet().size)
        input.armyOpen = true
        v.read(input)
        assertEquals("army_07", v.bottomDocument)
        input.selected = sim.structures.first { it.team == 0 }.id
        v.read(input)
        assertTrue(v.bottomDocument.startsWith("card_"))
        assertEquals(null, v.resultDocument)
    }

    @Test
    fun productionDraftDoesNotChangeAnActiveFactory() {
        val factory = sim.structures.first { it.team == 0 && it.type == sim.catalog.structure("fabricator") }
        input.factory = factory.id
        input.selected = factory.id
        input.draft = factory.product
        val original = factory.product
        input.cycle(1, sim)
        assertTrue(input.draft != original && sim.mission.units[input.draft])
        val vars = MatchVariables(sim, 0)
        vars.read(input)
        assertTrue(vars.value("seconds") > 0)
        assertEquals(vars.value("seconds"), vars.value("duration_${sim.catalog.units[input.draft].id}"))
        assertEquals(original, factory.product)
        val order = assertIs<MatchAction.Submit>(tap("produce", sim.catalog.units[input.draft].id))
        sim.step(listOf(order.command))
        assertEquals(input.draft, factory.product)
    }

    @Test
    fun automaticOreDoesNotHideBuild() {
        val vars = MatchVariables(sim, 0)
        input.buildType = content.catalog.structure("barrier")
        val ship = sim.ships[0]
        while (sim.tick < 2400 && sim.oreInReach(ship) == null) {
            val ore = sim.ores.firstOrNull { it.fallTicks == 0 }
            if (ore == null) {
                sim.step()
            } else {
                val dx = ore.x - ship.x
                val dy = ore.y - ship.y
                val extent = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy), 1)
                sim.step(listOf(Move(0, dx * Move.MAX / extent, dy * Move.MAX / extent)))
            }
        }
        vars.read(input)
        val rock = requireNotNull(sim.oreInReach(ship))
        val distance =
            io.github.hoford.siegeweave.sim.Fx
                .dist(rock.x - ship.x, rock.y - ship.y)
        assertTrue(distance <= io.github.hoford.siegeweave.sim.Fx.ONE * 6 / 5)
        assertEquals(ContextAction.BUILD, vars.context)
        assertEquals(MatchAction.None, tap("drop"))
        sim.step(listOf(Tether(0), Move(0, 0, 0)))
        vars.read(input)
        assertEquals(ContextAction.BUILD, vars.context)
        assertEquals(MatchAction.None, tap("grab"))
        assertEquals(MatchAction.None, tap("drop"))
        assertEquals(1f, vars.values[vars.names.indexOf("towing")])
        assertEquals(MatchAction.BuildHere, tap("build"))
        assertTrue(input.buildType >= 0)
    }
}
