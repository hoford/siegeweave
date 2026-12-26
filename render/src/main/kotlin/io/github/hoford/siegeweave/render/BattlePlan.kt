package io.github.hoford.siegeweave.render

import com.badlogic.gdx.InputAdapter
import io.github.hoford.siegeweave.sim.Fx

/** A bounded layer per pilot. Coordinates stay in map space on different aspect ratios. */
internal class Ink(
    private val width: Int,
    private val height: Int,
) {
    data class Point(
        val x: Int,
        val y: Int,
        val start: Boolean,
    )

    val points = ArrayDeque<Point>()

    fun add(
        x: Int,
        y: Int,
        start: Boolean,
    ): Boolean {
        when (x) {
            CLEAR -> {
                points.clear()
            }

            UNDO -> {
                while (points.isNotEmpty()) {
                    if (points.removeLast().start) break
                }
            }

            else -> {
                if (x !in 0 until width * Fx.ONE || y !in 0 until height * Fx.ONE) return false
                if (points.size == 512) points.removeFirst()
                points.addLast(Point(x, y, start || points.isEmpty()))
            }
        }
        return true
    }

    companion object {
        const val CLEAR = -2
        const val UNDO = -1
    }
}

internal class BattlePlan(
    private val camera: WorldCamera,
    width: Int,
    height: Int,
    private val send: (Int, Int, Boolean) -> Unit,
) : InputAdapter() {
    private val mine = Ink(width, height)
    val partner = Ink(width, height)
    private var pen = -1
    private var last = 0L
    private var newStroke = true

    fun edit(clear: Boolean) {
        pen = -1
        val code = if (clear) Ink.CLEAR else Ink.UNDO
        mine.add(code, 0, false)
        send(code, 0, false)
    }

    private fun sample(
        px: Int,
        py: Int,
    ) {
        val x = kotlin.math.floor(camera.worldX(px.toFloat()) * Fx.ONE).toInt()
        val y = kotlin.math.floor(camera.worldY(py.toFloat()) * Fx.ONE).toInt()
        val tail = mine.points.lastOrNull()
        if (!newStroke && tail?.x == x && tail.y == y) return
        if (mine.add(x, y, newStroke)) {
            send(x, y, newStroke)
            newStroke = false
        } else {
            newStroke = true
        }
    }

    override fun touchDown(
        screenX: Int,
        screenY: Int,
        pointer: Int,
        button: Int,
    ): Boolean {
        if (pointer != 0) return false
        pen = pointer
        last = System.nanoTime()
        newStroke = true
        sample(screenX, screenY)
        return true
    }

    override fun touchDragged(
        screenX: Int,
        screenY: Int,
        pointer: Int,
    ): Boolean {
        if (pointer != pen) return false
        val now = System.nanoTime()
        if (now - last >= 40_000_000L) {
            sample(screenX, screenY)
            last = now
        }
        return true
    }

    override fun touchUp(
        screenX: Int,
        screenY: Int,
        pointer: Int,
        button: Int,
    ): Boolean {
        if (pointer != pen) return false
        sample(screenX, screenY)
        pen = -1
        return true
    }

    override fun touchCancelled(
        screenX: Int,
        screenY: Int,
        pointer: Int,
        button: Int,
    ): Boolean {
        if (pointer == pen) pen = -1
        return true
    }

    fun draw(a: RenderAssets) {
        fun layer(
            ink: Ink,
            color: Int,
            weight: Float,
        ) {
            var px = 0f
            var py = 0f
            a.tint(color, 1f)
            for ((index, point) in ink.points.withIndex()) {
                val x = camera.screenX(point.x.toFloat() / Fx.ONE)
                val y = camera.screenHeight - camera.screenY(point.y.toFloat() / Fx.ONE)
                if (index > 0 && !point.start) a.line(px, py, x, y, weight * a.dp)
                a.disc(x, y, (if (point.start) weight else weight / 2) * a.dp)
                px = x
                py = y
            }
        }
        layer(partner, 0x071121, 5f)
        layer(partner, 0xFFBE56, 3f)
        layer(mine, 0x071121, 5f)
        layer(mine, 0x55FFDA, 3f)
    }
}
