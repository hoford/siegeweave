package io.github.hoford.siegeweave.app

import org.junit.jupiter.api.Test
import kotlin.math.hypot
import kotlin.test.assertEquals

class GamepadTest {
    @Test
    fun `neutral and drift stop movement`() {
        assertEquals(0f to 0f, stick(0f, 0f))
        assertEquals(0f to 0f, stick(0.12f, -0.12f))
        assertEquals(0f to 0f, stick(0.18f, 0f))
    }

    @Test
    fun `movement ramps smoothly and diagonals stay within full speed`() {
        assertEquals(-0.5f, stick(0f, -0.59f).second, 0.0001f)
        val (x, y) = stick(-1f, 1f)
        assertEquals(-x, y)
        assertEquals(1f, hypot(x, y), 0.0001f)
    }

    @Test
    fun `swaps preserve each action and survive restart`() {
        val changed = ControllerSettings().swap(3, 4).copy(invertFlight = true)
        val loaded = ControllerSettings.decode(changed.encode())
        assertEquals(changed, loaded)
        assertEquals(PadAction.INTERACT, loaded.actions[3])
        assertEquals(PadAction.ARMY, loaded.actions[4])
        assertEquals(PadAction.entries, loaded.swap(3, 4).actions)
        assertEquals(-0.6f, loaded.flightY(0.6f))
        assertEquals(0.6f, loaded.cursorY(0.6f))
        assertEquals(-0.6f, loaded.copy(invertCursor = true).cursorY(0.6f))
    }

    @Test
    fun `missing or duplicate bindings restore defaults`() {
        assertEquals(ControllerSettings(), ControllerSettings.decode(null))
        assertEquals(ControllerSettings(), ControllerSettings.decode("true,true,BACK,BACK,PAUSE,GRAB,ARMY"))
    }

    @Test
    fun oldControllerLayoutMigratesWithAxisSettings() {
        val old = ControllerSettings.decode("true,false,SELECT,BACK,PAUSE,GRAB,ARMY")
        assertEquals(ControllerSettings(invertFlight = true), old)
        assertEquals(PadAction.ARMY, old.actions[3])
    }

    @Test
    fun armyMatchesPrintedXEvenWhenAndroidReportsY() {
        for (reverse in listOf(false, true)) {
            val pad = ControllerSettings.decode(ControllerSettings(reverseXY = reverse).encode())
            assertEquals(PadAction.ARMY, pad.actions[pad.printedButton(if (reverse) 4 else 3)])
            assertEquals(PadAction.INTERACT, pad.actions[pad.printedButton(if (reverse) 3 else 4)])
            assertEquals(0, pad.printedButton(0))
        }
    }

    @Test
    fun upgradePreservesAxesAndCustomLayouts() {
        for (tail in listOf("INTERACT,ARMY", "ARMY,BUILD", "GRAB,ARMY", "ARMY,INTERACT")) {
            assertEquals(
                ControllerSettings(invertCursor = true),
                ControllerSettings.decode("false,true,SELECT,BACK,PAUSE,$tail"),
            )
        }
        val custom = ControllerSettings().swap(0, 1)
        assertEquals(custom, ControllerSettings.decode("false,false,BACK,SELECT,PAUSE,ARMY,INTERACT"))
    }

    @Test
    fun dualTriggerReportsDoNotDoubleBuild() {
        val trigger = BuildTrigger()
        assertEquals(true, trigger.motion(0.8f))
        assertEquals(false, trigger.key(true))
        assertEquals(false, trigger.motion(0.4f))
        assertEquals(false, trigger.motion(0f))
        assertEquals(false, trigger.key(false))
        assertEquals(true, trigger.key(true))
        assertEquals(false, trigger.motion(1f))
        assertEquals(false, trigger.key(false))
        assertEquals(false, trigger.motion(0.9f))
        trigger.reset()
        assertEquals(true, trigger.key(true))
        assertEquals(false, trigger.key(true))
    }
}
