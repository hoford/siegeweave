package io.github.hoford.siegeweave.render

import io.github.hoford.siegeweave.sim.Build
import io.github.hoford.siegeweave.sim.Command
import io.github.hoford.siegeweave.sim.CommandRejected
import io.github.hoford.siegeweave.sim.Fx
import io.github.hoford.siegeweave.sim.Move
import io.github.hoford.siegeweave.sim.Reject
import io.github.hoford.siegeweave.sim.Simulation
import kotlin.math.abs

/**
 * Turns what the player's thumbs say into ship commands.
 *
 * The stick flies the ship. Tiles tapped in build mode go on a short list: the ship builds whatever on it is in
 * reach, and while the stick is at rest flies itself to the rest. So a wall can be drawn with one finger.
 */
class Pilot(
    private val seat: Int,
    private val submit: (Command) -> Int,
) {
    /** A structure ordered but not standing yet; drawn as a ghost. */
    class Order(
        val type: Int,
        val x: Int,
        val y: Int,
    ) {
        /** The last tick on which the order could still be on its way, once sent. */
        internal var sentUntil = -1
    }

    private val list = ArrayList<Order>()
    val orders: List<Order> get() = list

    /** False while a bot flies this seat. */
    var enabled: Boolean = true

    /** The stick, each way -1 to 1. */
    var stickX: Float = 0f
        private set
    var stickY: Float = 0f
        private set

    fun releaseStick() {
        stickX = 0f
        stickY = 0f
    }

    internal fun steer(
        dx: Float,
        dy: Float,
        reach: Float,
        first: Boolean,
        deadZone: Float = 0.22f,
    ): Boolean {
        val distance = kotlin.math.sqrt(dx * dx + dy * dy)
        if (distance <= reach * deadZone) {
            releaseStick()
            return false
        }
        // Manual flight supersedes old destinations, but keep orders painted with a second finger.
        if (first) list.removeAll { it.sentUntil < 0 }
        val extent = maxOf(distance, reach)
        stickX = dx / extent
        stickY = dy / extent
        return true
    }

    private var lastDx = 0
    private var lastDy = 0
    private var sentOn = -1

    /** Puts a structure on the list. False if that tile is on it already or the list is full. */
    fun order(
        type: Int,
        x: Int,
        y: Int,
    ): Boolean {
        if (list.size >= MAX_ORDERS || list.any { it.x == x && it.y == y }) return false
        list += Order(type, x, y)
        return true
    }

    fun clearOrders() = list.clear()

    /** Call before every tick. */
    fun update(sim: Simulation) {
        if (!enabled) return
        val ship = sim.ships[seat]
        if (!ship.alive) {
            list.clear()
            releaseStick()
            // The simulation stops a lost ship; the stick must be sent again when it is back.
            lastDx = 0
            lastDy = 0
            return
        }
        list.removeAll { o ->
            sim.structureOn(o.x, o.y) != null || (o.sentUntil in 0 until sim.tick)
        }
        var dx = (stickX * Move.MAX).toInt()
        var dy = (stickY * Move.MAX).toInt()
        if (dx == 0 && dy == 0) {
            val next = list.firstOrNull { it.sentUntil < 0 }
            if (next != null) {
                val wx = Fx.center(next.x) - ship.x
                val wy = Fx.center(next.y) - ship.y
                val d = Fx.dist(wx, wy)
                if (d > sim.rules.buildRadius * 4 / 5) {
                    dx = (wx.toLong() * Move.MAX / d).toInt()
                    dy = (wy.toLong() * Move.MAX / d).toInt()
                }
            }
        }
        val stopped = dx == 0 && dy == 0
        val changed = dx != lastDx || dy != lastDy
        val turned = abs(dx - lastDx) + abs(dy - lastDy) >= SMALL_TURN
        if (changed && (stopped || turned || sim.tick - sentOn >= SEND_TICKS)) {
            val _ = submit(Move(seat, dx, dy))
            lastDx = dx
            lastDy = dy
            sentOn = sim.tick
        }
        for (o in list) {
            if (o.sentUntil >= 0) continue
            // Too far is the only thing worth waiting out; the rest is for the simulation to refuse and explain.
            val problem = sim.buildProblem(seat, o.type, o.x, o.y)
            if (problem == Reject.TOO_FAR) continue
            o.sentUntil = submit(Build(seat, o.type, o.x, o.y)) + 1
            break
        }
    }

    /** Call with every refusal of this seat's commands. */
    fun rejected(e: CommandRejected) {
        val c = e.command as? Build ?: return
        list.removeAll { it.x == c.x && it.y == c.y }
        // With no Flux left the rest of the list would only fail one by one.
        if (e.reason == Reject.NOT_ENOUGH_FLUX) list.clear()
    }

    /** The state was replaced by a snapshot, so what the ship was last told is unknown. */
    fun stateReplaced() {
        lastDx = Int.MIN_VALUE / 4
        lastDy = 0
    }

    companion object {
        const val MAX_ORDERS: Int = 16
        private const val SMALL_TURN = 12
        private const val SEND_TICKS = 4
    }
}
