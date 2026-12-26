package io.github.hoford.siegeweave.render

/** Android sends stick/hat samples and D-pad keys independently. Keep the most recent of each. */
class PadAxes {
    private var analogX = 0f
    private var analogY = 0f
    private var keys = 0

    val x: Float get() = if (keys != 0) bit(RIGHT) - bit(LEFT) else analogX
    val y: Float get() = if (keys != 0) bit(DOWN) - bit(UP) else analogY

    private fun bit(mask: Int) = if (keys and mask != 0) 1f else 0f

    fun direction(
        mask: Int,
        down: Boolean,
    ) {
        keys = if (down) keys or mask else keys and mask.inv()
    }

    fun motion(
        x: Float,
        y: Float,
        hatX: Float,
        hatY: Float,
    ) {
        val hat = kotlin.math.abs(hatX) > 0.5f || kotlin.math.abs(hatY) > 0.5f
        analogX = if (hat) hatX else x
        analogY = if (hat) hatY else y
    }

    fun clear() {
        keys = 0
        analogX = 0f
        analogY = 0f
    }

    companion object {
        const val LEFT = 1
        const val RIGHT = 2
        const val UP = 4
        const val DOWN = 8

        fun axis(
            value: Float,
            min: Float,
            max: Float,
            flat: Float,
        ): Float {
            if (max <= min || !value.isFinite()) return 0f
            val center = (max + min) * 0.5f
            val delta = value - center
            return if (kotlin.math.abs(delta) <= flat) 0f else (delta / (max - center)).coerceIn(-1f, 1f)
        }
    }
}
