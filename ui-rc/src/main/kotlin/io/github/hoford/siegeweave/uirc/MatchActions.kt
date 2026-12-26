package io.github.hoford.siegeweave.uirc

import io.github.hoford.siegeweave.sim.Command
import io.github.hoford.siegeweave.sim.Deploy
import io.github.hoford.siegeweave.sim.Recycle
import io.github.hoford.siegeweave.sim.SetProduction
import io.github.hoford.siegeweave.sim.SimConfig
import io.github.hoford.siegeweave.sim.Simulation
import io.github.hoford.siegeweave.sim.SwitchBridges
import io.github.hoford.siegeweave.sim.Upgrade

/** What a tap on an in-match document turns into. */
sealed interface MatchAction {
    /** Send [command] to the simulation. [deselect] clears the selection and closes the army panel afterwards. */
    data class Submit(
        val command: Command,
        val deselect: Boolean = false,
    ) : MatchAction

    /** Show hint document `hint_<id>`. */
    data class Hint(
        val id: String,
    ) : MatchAction

    /** Start placing structure [type], or stop if it is the one being placed. */
    data class Place(
        val type: Int,
    ) : MatchAction

    /** Build on the tile under the ship. */
    data object BuildHere : MatchAction

    /** Open or close the army panel. */
    data object ToggleArmy : MatchAction

    /** Leave unit type [unit] out of the next launch, or put it back in. */
    data class ToggleUnit(
        val unit: Int,
    ) : MatchAction

    data object Deselect : MatchAction

    /** Not a match action, or nothing to do. */
    data object None : MatchAction
}

/**
 * The action half of the bridge: turns the named host actions of the in-match documents into simulation
 * commands for [seat], or into changes of what this phone shows.
 *
 * It only reads the simulation. Checks here exist to explain a refusal at once; the simulation checks everything
 * again when the command lands.
 */
object MatchActions {
    fun resolve(
        name: String,
        value: String?,
        sim: Simulation,
        seat: Int,
        input: MatchUiInput,
    ): MatchAction {
        if (sim.finished) return MatchAction.None
        val team = SimConfig.teamOf(seat)
        val selected = sim.structure(input.selected)?.takeIf { it.team == team }
        return when (name) {
            "pick" -> {
                val type = sim.catalog.structure(value.orEmpty())
                if (type < 0 || !sim.mission.structures[type]) MatchAction.None else MatchAction.Place(type)
            }

            "build" -> {
                MatchAction.BuildHere
            }

            "switch" -> {
                MatchAction.Submit(SwitchBridges(seat))
            }

            "upgrade" -> {
                val next = selected?.def?.tiers?.getOrNull(selected.tier + 1)
                when {
                    selected == null || next == null -> MatchAction.None
                    next.cost > sim.flux(team) -> MatchAction.Hint("not_enough_flux")
                    else -> MatchAction.Submit(Upgrade(seat, selected.id))
                }
            }

            "recycle" -> {
                if (selected ==
                    null
                ) {
                    MatchAction.None
                } else {
                    MatchAction.Submit(Recycle(seat, selected.id), deselect = true)
                }
            }

            "produce" -> {
                val unit = sim.catalog.unit(value.orEmpty())
                when {
                    selected == null || unit < 0 || !sim.mission.units[unit] -> MatchAction.None
                    selected.product == unit -> MatchAction.None
                    else -> MatchAction.Submit(SetProduction(seat, selected.id, unit))
                }
            }

            "army" -> {
                MatchAction.ToggleArmy
            }

            "include" -> {
                val unit = sim.catalog.unit(value.orEmpty())
                if (unit < 0) MatchAction.None else MatchAction.ToggleUnit(unit)
            }

            "deploy" -> {
                val share = value?.toIntOrNull()?.takeIf { it in 1..100 }
                if (share == null) MatchAction.None else deploy(sim, seat, share, input)
            }

            "deselect" -> {
                MatchAction.Deselect
            }

            else -> {
                MatchAction.None
            }
        }
    }

    /** [share] percent of each unit type left in, rounded up, cut to what the field has room for. */
    private fun deploy(
        sim: Simulation,
        seat: Int,
        share: Int,
        input: MatchUiInput,
    ): MatchAction {
        val team = SimConfig.teamOf(seat)
        var room = sim.rules.activeCap - sim.active(team)
        if (room <= 0) return MatchAction.Hint("field_full")
        val counts =
            List(sim.catalog.units.size) { i ->
                val wanted = if (input.takes[i]) (sim.reserve(team, i) * share + 99) / 100 else 0
                minOf(wanted, room).also { room -= it }
            }
        if (counts.sum() == 0) return MatchAction.Hint("not_in_reserve")
        return MatchAction.Submit(Deploy(seat, counts), deselect = true)
    }
}
