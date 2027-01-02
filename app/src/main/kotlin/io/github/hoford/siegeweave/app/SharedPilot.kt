package io.github.hoford.siegeweave.app

import io.github.hoford.siegeweave.render.MatchRunner
import io.github.hoford.siegeweave.sim.Build
import io.github.hoford.siegeweave.sim.Fx
import io.github.hoford.siegeweave.sim.Power
import io.github.hoford.siegeweave.sim.SetProduction
import io.github.hoford.siegeweave.sim.SimConfig
import io.github.hoford.siegeweave.sim.SwitchBridges
import io.github.hoford.siegeweave.sim.Upgrade
import io.github.hoford.siegeweave.sim.StructureKind
import io.github.hoford.siegeweave.uirc.MatchAction
import io.github.hoford.siegeweave.uirc.MatchActions
import io.github.hoford.siegeweave.uirc.MatchUiInput

internal data class PilotCard(
    val mode: String,
    val title: String,
    val detail: String,
    val prompt: String,
    val icon: String = "flight",
    val role: String = "",
)

private val roles = mapOf(
    "barrier" to "Blocks paths", "sentinel" to "Ground guard", "scatter" to "Splash damage",
    "lance" to "Long range", "drag_field" to "Slows enemies", "interceptor" to "Anti-air",
    "fabricator" to "Trains troops", "refinery" to "Makes Flux", "skimmer" to "Fast attacker",
    "breaker" to "Wall breaker", "wisp" to "Flying attacker", "disruptor" to "Jams turrets",
    "aegis" to "Shields allies", "dart" to "Fast runner", "bulwark" to "Heavy armor",
    "drone" to "Repairs allies", "ember" to "Bomber",
    "overdrive" to "+30% speed", "shield" to "30% less harm",
    "gravity" to "Slows enemies", "emp" to "Jams turrets",
)

/** One per gamepad. Only commands and the team economy are shared. */
internal class SharedPilot(private val runner: MatchRunner, private val seat: Int) {
    private val sim = runner.sim
    private val ship = sim.ships[seat]
    private val input = MatchUiInput(sim.catalog.units.size)
    private val options = sim.catalog.structures.indices.filter { sim.mission.structures[it] }
    private var slot = 0
    private var power = 0
    private enum class Mode { FLIGHT, BUILD, ARMY, POWERS, FACTORY }
    private var mode = Mode.FLIGHT
    private var note = ""
    private var until = 0

    fun reset() {
        mode = Mode.FLIGHT
        input.armyOpen = false
        input.factory = 0
        until = 0
    }

    private fun explain(message: String) {
        note = message.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
        until = sim.tick + 60
    }

    private fun resolve(name: String, value: String) {
        when (val result = MatchActions.resolve(name, value, sim, seat, input)) {
            is MatchAction.Submit -> {
                runner.submit(result.command)
                reset()
            }
            is MatchAction.Hint -> explain(result.id)
            else -> Unit
        }
    }

    fun card(): PilotCard {
        if (!ship.alive) {
            reset()
            return PilotCard("FLIGHT", "Respawning", "", "")
        }
        if (mode == Mode.FACTORY && sim.structure(input.factory) == null) reset()
        val cooldown = (sim.recharge(seat) + SimConfig.TICK_HZ - 1) / SimConfig.TICK_HZ
        fun panel(title: String, detail: String, prompt: String, icon: String = "flight") =
            PilotCard(mode.name, title, if (sim.tick < until) note else detail, prompt, icon, roles[icon].orEmpty())
        return when (mode) {
            Mode.FLIGHT -> panel("Flying", "L1 / R1   Build", "X   Army\nY   Interact\nL3   Powers\nL2   Upgrade")
            Mode.BUILD -> {
                val def = sim.catalog.structures[options[slot]]
                panel(def.name, "${def.tiers[0].cost} flux", "R2   Build", def.id)
            }
            Mode.ARMY -> panel("${input.share}%", "Of reserve", "X   Deploy", "ic_launch")
            Mode.POWERS -> panel(Power.entries[power].name, if (cooldown > 0) "${cooldown}s" else "Ready", "R3   Activate", Power.entries[power].name.lowercase())
            Mode.FACTORY -> sim.catalog.units[input.draft].let { panel(it.name, "Production", "Y   Confirm", it.id) }
        }
    }

    fun action(action: String) {
        if (sim.finished || !ship.alive) return
        val here = input.underShip(sim, seat)
        val step = if (action == "previous" || action == "flickLeft") -1 else 1
        if (action.startsWith("flick") && mode != Mode.POWERS) return
        until = 0
        when (action) {
            "cancel" -> reset()
            "power" -> {
                reset()
                mode = Mode.POWERS
            }
            "previous", "next", "flickLeft", "flickRight" -> when (mode) {
                Mode.POWERS -> power = (power + step).mod(Power.entries.size)
                Mode.ARMY, Mode.FACTORY -> input.cycle(step, sim)
                Mode.FLIGHT -> if (options.isNotEmpty()) {
                    mode = Mode.BUILD
                    if (step < 0) slot = options.lastIndex
                }
                Mode.BUILD -> slot = (slot + step).mod(options.size)
            }
            "army" -> if (mode == Mode.ARMY) resolve("deploy", input.share.toString()) else {
                reset()
                mode = Mode.ARMY
                input.armyOpen = true
            }
            "activate" -> if (mode == Mode.POWERS) resolve("power", Power.entries[power].name)
            "interact" -> if (mode == Mode.FACTORY) {
                if (sim.structure(input.factory) != null) runner.submit(SetProduction(seat, input.factory, input.draft))
                reset()
            } else {
                reset()
                when {
                    here?.def?.kind == StructureKind.FABRICATOR && here.product >= 0 -> {
                        mode = Mode.FACTORY
                        input.factory = here.id
                        input.draft = here.product
                    }
                    sim.relayInReach(ship) -> runner.submit(SwitchBridges(seat))
                    else -> explain("Use at factory or relay")
                }
            }
            "upgrade" -> if (here != null) runner.submit(Upgrade(seat, here.id)) else explain("Fly over a building")
            "build" -> if (mode == Mode.BUILD) {
                val x = Fx.tile(ship.x)
                val y = Fx.tile(ship.y)
                val type = options[slot]
                val problem = sim.buildProblem(seat, type, x, y)
                if (problem == null) runner.submit(Build(seat, type, x, y)) else explain(problem.name)
            } else if (mode == Mode.FLIGHT) explain("L1 / R1 to choose")
            "select" -> when (mode) {
                Mode.ARMY -> action("army")
                Mode.FACTORY -> action("interact")
                Mode.POWERS -> action("activate")
                else -> Unit
            }
        }
    }
}
