package io.github.hoford.siegeweave.render

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WorldCameraTest {
    @Test
    fun `screen and world positions convert both ways`() {
        val camera = WorldCamera(36, 22, 11f, 4f)
        camera.resize(2400f, 1080f, 100f, 180f)
        camera.follow(12f, 9f, 1f)
        assertEquals(7.25f, camera.worldX(camera.screenX(7.25f)), 0.001f)
        assertEquals(3.5f, camera.worldY(camera.screenY(3.5f)), 0.001f)
    }

    @Test
    fun `the view goes past the edge by the margin and no further`() {
        val camera = WorldCamera(36, 22, 11f, 4f)
        camera.resize(2400f, 1080f, 0f, 0f)
        camera.follow(-50f, -50f, 1f)
        assertEquals(-4f, camera.worldX(0f), 0.001f)
        assertEquals(-4f, camera.worldY(0f), 0.001f)
    }

    @Test
    fun `a squarer screen starts zoomed out to show enough of the map across`() {
        val phone = WorldCamera(36, 22, 11f, 4f, 28f)
        phone.resize(2400f, 1080f, 100f, 180f)
        assertEquals(800f / 11f, phone.pixelsPerTile, 0.001f)
        val unfolded = WorldCamera(36, 22, 11f, 4f, 28f)
        unfolded.resize(2208f, 1840f, 100f, 180f)
        assertEquals(2208f / 28f, unfolded.pixelsPerTile, 0.001f)
    }

    @Test
    fun `a preview shows the whole map beside the card`() {
        val camera = WorldCamera(36, 22)
        camera.resize(2400f, 1080f, 0f, 0f, 900f)
        assertTrue(camera.screenX(0f) >= 899.9f)
        assertTrue(camera.screenX(36f) <= 2400.1f)
        assertTrue(camera.screenY(0f) >= -0.1f && camera.screenY(22f) <= 1080.1f)
    }

    @Test
    fun fullBleedOnPhonesAndTablets() {
        for ((width, height) in listOf(1200f to 540f, 1920f to 1080f, 2208f to 1840f)) {
            val camera = WorldCamera(36, 22)
            camera.resize(width, height, 0f, 0f)
            camera.fill()
            for (edge in listOf(-10000f, 10000f)) {
                camera.pan(edge, edge)
                assertTrue(camera.worldX(0f) >= -.001f && camera.worldX(width) <= 36.001f)
                assertTrue(camera.worldY(0f) >= -.001f && camera.worldY(height) <= 22.001f)
            }
            camera.framePair(5f, 11f, 8f, 12f, .016f)
            assertEquals(camera.fillPixelsPerTile, camera.pixelsPerTile, .001f)
            camera.framePair(1f, 1f, 35f, 21f, .016f)
            assertTrue(camera.screenX(1f) >= 0 && camera.screenX(35f) <= width)
            assertTrue(camera.screenY(1f) >= 0 && camera.screenY(21f) <= height)
            repeat(180) { camera.framePair(8f, 11f, 9f, 12f, .016f) }
            assertEquals(camera.fillPixelsPerTile, camera.pixelsPerTile, .001f)
        }
    }
}
