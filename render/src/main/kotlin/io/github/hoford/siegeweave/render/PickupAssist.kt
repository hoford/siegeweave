package io.github.hoford.siegeweave.render

/** A second tether command would undo pickup. Wait until the shared tick has run. */
internal class PickupAssist {
    private var pendingThrough = -1

    fun ready(
        tick: Int,
        alive: Boolean,
        cargo: Int,
    ) = alive && cargo == 0 && tick > pendingThrough

    fun sent(tick: Int) {
        pendingThrough = tick
    }

    fun reset() {
        pendingThrough = -1
    }
}
