package io.github.hoford.siegeweave.app

// Default order matches the Android key codes in Gamepad and the controller document.
internal enum class PadAction { SELECT, BACK, PAUSE, ARMY, INTERACT }

internal data class ControllerSettings(
    val actions: List<PadAction> = PadAction.entries,
    val invertFlight: Boolean = false,
    val invertCursor: Boolean = false,
    val reverseXY: Boolean = false,
) {
    fun flightY(y: Float) = if (invertFlight) -y else y

    fun cursorY(y: Float) = if (invertCursor) -y else y

    fun swap(
        first: Int,
        second: Int,
    ): ControllerSettings {
        val next = actions.toMutableList()
        next[first] = actions[second]
        next[second] = actions[first]
        return copy(actions = next)
    }

    fun printedButton(raw: Int): Int = if (reverseXY && raw in 3..4) 7 - raw else raw

    fun encode() = "v5,$reverseXY,$invertFlight,$invertCursor," + actions.joinToString(",") { it.name }

    companion object {
        fun decode(saved: String?): ControllerSettings {
            val fields = saved?.split(",") ?: return ControllerSettings()
            val current = fields.firstOrNull() == "v5"
            val values = if (current) fields.drop(2) else fields
            if (values.size != PadAction.entries.size + 2) return ControllerSettings()
            val names = values.drop(2)
            val actions =
                names.map { name ->
                    when {
                        !current && name == "BUILD" -> PadAction.INTERACT
                        !current && name == "GRAB" -> PadAction.ARMY
                        !current && "GRAB" in names && name == "ARMY" -> PadAction.INTERACT
                        else -> PadAction.entries.find { it.name == name } ?: return ControllerSettings()
                    }
                }
            if (actions.toSet().size != actions.size) return ControllerSettings()
            // Only move the old standard layout. Preserve deliberate custom assignments.
            val oldDefault = listOf("SELECT", "BACK", "PAUSE", "INTERACT", "ARMY")
            val layout = if (!current && names == oldDefault) PadAction.entries else actions
            return ControllerSettings(
                layout,
                values[0].toBoolean(),
                values[1].toBoolean(),
                current && fields[1].toBoolean(),
            )
        }
    }
}
