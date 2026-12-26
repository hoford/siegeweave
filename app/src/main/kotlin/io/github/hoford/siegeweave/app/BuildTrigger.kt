package io.github.hoford.siegeweave.app

/** Android may report one pull as both a button and a range. Use their combined rising edge. */
internal class BuildTrigger {
    private var analog = false
    private var digital = false

    fun motion(value: Float): Boolean {
        val wasDown = analog || digital
        analog = if (analog) value > 0.25f else value >= 0.55f
        return !wasDown && analog
    }

    fun key(pressed: Boolean): Boolean {
        val wasDown = analog || digital
        digital = pressed
        return !wasDown && digital
    }

    fun reset() {
        analog = false
        digital = false
    }
}
