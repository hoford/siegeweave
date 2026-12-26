package io.github.hoford.siegeweave.render

import io.github.hoford.siegeweave.content.ContentLoader
import io.github.hoford.siegeweave.sim.Command
import io.github.hoford.siegeweave.sim.MatchSetup
import io.github.hoford.siegeweave.sim.Move
import io.github.hoford.siegeweave.sim.Simulation
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PilotTest {
    private val sent = mutableListOf<Command>()
    private val pilot =
        Pilot(0) {
            sent.add(it)
            0
        }

    @Test
    fun manualFlightStopsAndDoesNotResumeOldOrders() {
        val content = ContentLoader.load()
        val sim = Simulation(MatchSetup(content.catalog, content.mission(7), content.difficulty("normal"), 1, 1))
        pilot.order(0, 0, 0)
        assertFalse(pilot.steer(5f, 2f, 46f, true))
        assertEquals(1, pilot.orders.size)
        assertTrue(pilot.steer(-150f, 0f, 46f, true))
        pilot.update(sim)
        assertEquals(Move(0, -100, 0), sent.last())
        pilot.releaseStick()
        repeat(10) { pilot.update(sim) }
        assertTrue(pilot.orders.isEmpty())
        assertEquals(Move(0, 0, 0), sent.last())
        assertEquals(2, sent.size)
    }

    @Test
    fun returningToCenterPreservesNewSecondFingerOrders() {
        pilot.steer(200f, -100f, 46f, true)
        pilot.order(0, 2, 3)
        pilot.steer(80f, -50f, 46f, false)
        pilot.steer(1f, 1f, 46f, false)
        assertEquals(0f, pilot.stickX)
        assertEquals(0f, pilot.stickY)
        assertEquals(1, pilot.orders.size)
    }

    @Test
    fun plansAreBoundedAndUndoOnlyAffectsOneStroke() {
        val ink = Ink(48, 30)
        assertFalse(ink.add(Int.MAX_VALUE, 1, false))
        ink.add(1, 2, true)
        ink.add(2, 3, true)
        ink.add(3, 4, false)
        ink.add(Ink.UNDO, 0, false)
        assertEquals(1, ink.points.size)
        repeat(1000) { ink.add(it, 1, false) }
        assertEquals(512, ink.points.size)
        ink.add(Ink.CLEAR, 0, false)
        assertTrue(ink.points.isEmpty())
    }

    @Test
    fun autoPickupWaitsForNetworkAndUnload() {
        val pickup = PickupAssist()
        assertTrue(pickup.ready(1, true, 0))
        pickup.sent(5)
        assertFalse(pickup.ready(5, true, 0))
        assertFalse(pickup.ready(6, true, 14))
        assertTrue(pickup.ready(8, true, 0))
        assertFalse(pickup.ready(9, false, 0))
        pickup.reset()
        assertTrue(pickup.ready(1, true, 0))
    }

    @Test
    fun analogRangesAndDeadZone() {
        assertEquals(0f, PadAxes.axis(0.04f, -1f, 1f, 0.05f))
        assertEquals(-1f, PadAxes.axis(0f, 0f, 255f, 1f))
        assertEquals(1f, PadAxes.axis(255f, 0f, 255f, 1f))
        assertEquals(0f, PadAxes.axis(Float.NaN, -1f, 1f, 0f))
        assertFalse(pilot.steer(0.1f, 0f, 1f, true))
        assertTrue(pilot.steer(0.6f, -0.8f, 1f, true))
        assertEquals(0.6f, pilot.stickX)
        assertEquals(-0.8f, pilot.stickY)
        assertFalse(pilot.steer(0f, 0f, 1f, false))
        assertEquals(0f, pilot.stickY)
    }

    @Test
    fun gamepadHatKeysAndDisconnect() {
        val pad = PadAxes()
        pad.motion(0.75f, 0f, 0f, -1f)
        assertEquals(-1f, pad.y)
        assertEquals(0f, pad.x)
        pad.motion(0.75f, 0f, 0f, 0f)
        pad.direction(PadAxes.LEFT, true)
        pad.direction(PadAxes.DOWN, true)
        assertEquals(-1f, pad.x)
        assertEquals(1f, pad.y)
        pad.direction(PadAxes.LEFT, false)
        assertEquals(0f, pad.x)
        pad.direction(PadAxes.DOWN, false)
        assertEquals(0.75f, pad.x)
        pad.clear()
        assertEquals(0f, pad.x)
        assertEquals(0f, pad.y)
    }
}
