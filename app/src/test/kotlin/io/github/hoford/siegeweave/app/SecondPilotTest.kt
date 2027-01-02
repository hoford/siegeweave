package io.github.hoford.siegeweave.app

import io.github.hoford.siegeweave.content.ContentLoader
import io.github.hoford.siegeweave.net.LocalSession
import io.github.hoford.siegeweave.render.MatchRunner
import io.github.hoford.siegeweave.sim.MatchSetup
import io.github.hoford.siegeweave.sim.Simulation
import io.github.hoford.siegeweave.sim.Deploy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SecondPilotTest {
    @Test
    fun separateSelectionsAndConfirmation() {
        val data = ContentLoader.load()
        val sim = Simulation(MatchSetup(data.catalog, data.mission(16), data.difficulty("normal"), 42L, 2))
        repeat(900) { sim.step() }
        val feed = LocalSession()
        val runner = MatchRunner(sim, emptyList(), feed)
        val left = SharedPilot(runner, 0)
        val right = SharedPilot(runner, 1)
        assertEquals("FLIGHT", left.card().mode)
        assertEquals("FLIGHT", right.card().mode)
        left.action("next")
        val original = left.card()
        right.action("army")
        right.action("previous")
        assertEquals("25%", right.card().title)
        assertEquals("BUILD", original.mode)
        assertTrue(original.icon in sim.catalog.structures.map { it.id })
        assertTrue(original.role.isNotEmpty())
        assertEquals("ic_launch", right.card().icon)
        assertEquals(original, left.card())
        right.action("army")
        assertEquals(1, feed.take(sim.tick).single().player)
        assertEquals("FLIGHT", right.card().mode)
        left.action("power")
        assertEquals("overdrive", left.card().icon)
        left.action("next")
        assertEquals("shield", left.card().icon)
        assertEquals("flight", right.card().icon)
        left.action("army")
        left.action("army")
        assertEquals(0, feed.take(sim.tick).single().player)
        assertEquals("FLIGHT", left.card().mode)
        right.action("next")
        right.action("build")
        assertEquals("BUILD", right.card().mode)
        right.action("cancel")
        assertEquals("FLIGHT", right.card().mode)
    }

    @Test
    fun partnerHasIndependentMenusAndSeat() {
        val data = ContentLoader.load()
        val sim = Simulation(MatchSetup(data.catalog, data.mission(16), data.difficulty("normal"), 42L, 2))
        val feed = LocalSession()
        val partner = SharedPilot(MatchRunner(sim, emptyList(), feed), 1)
        partner.action("army")
        partner.action("next")
        assertTrue("100%" in partner.card().title)
        partner.action("cancel")
        partner.action("power")
        partner.action("previous")
        assertTrue("EMP" in partner.card().title)
        partner.action("flickRight")
        assertTrue("OVERDRIVE" in partner.card().title)
        partner.action("cancel")
        partner.action("next")
        val original = partner.card().title
        partner.action("next")
        assertTrue(partner.card().title != original)
        partner.action("previous")
        assertEquals(original, partner.card().title)
        assertTrue(feed.take(0).isEmpty())
        repeat(900) { sim.step() }
        partner.action("army")
        partner.action("army")
        val order = feed.take(sim.tick).single()
        assertTrue(order is Deploy)
        assertEquals(1, order.player)
    }
}
