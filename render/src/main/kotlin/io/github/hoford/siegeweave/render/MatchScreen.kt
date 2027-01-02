package io.github.hoford.siegeweave.render

import com.badlogic.gdx.Gdx
import com.badlogic.gdx.InputAdapter
import com.badlogic.gdx.ScreenAdapter
import com.badlogic.gdx.math.Matrix4
import com.badlogic.gdx.utils.ScreenUtils
import io.github.hoford.siegeweave.sim.ArmyLaunched
import io.github.hoford.siegeweave.sim.BreachBlow
import io.github.hoford.siegeweave.sim.Command
import io.github.hoford.siegeweave.sim.CommandRejected
import io.github.hoford.siegeweave.sim.CoreHit
import io.github.hoford.siegeweave.sim.FluxPaid
import io.github.hoford.siegeweave.sim.Fx
import io.github.hoford.siegeweave.sim.JamPulse
import io.github.hoford.siegeweave.sim.OreLanded
import io.github.hoford.siegeweave.sim.Reject
import io.github.hoford.siegeweave.sim.ShipLost
import io.github.hoford.siegeweave.sim.ShotFired
import io.github.hoford.siegeweave.sim.SimConfig
import io.github.hoford.siegeweave.sim.Simulation
import io.github.hoford.siegeweave.sim.StructureBuilt
import io.github.hoford.siegeweave.sim.StructureGone
import io.github.hoford.siegeweave.sim.UnitKilled
import kotlin.math.floor
import kotlin.math.sqrt

/** Screen edges covered by panels, in pixels. */
class Insets(
    val top: Float = 0f,
    val bottom: Float = 0f,
    val left: Float = 0f,
)

/**
 * One match on screen: the world and the touch controls on it for the player in [seat]. The HUD, the build
 * palette and every other panel are RemoteCompose documents laid over this view by the app; touches on them
 * never arrive here.
 *
 * Controls: a thumb put down on the left of the screen becomes the stick. Elsewhere a tap selects a structure,
 * or places one while building; a drag looks round the map, or draws a line of structures while building; two
 * fingers zoom; a long press pings the map for the partner. All of it reaches the simulation as commands
 * through the [runner].
 *
 * With [preview] set nothing runs and nothing can be touched: it is the map behind the briefing.
 */
class MatchScreen(
    private val assets: RenderAssets,
    private val runner: MatchRunner,
    private val seat: Int,
    private val insets: Insets,
    private val preview: Boolean = false,
    private val shared: Boolean = false,
    private val watching: Boolean = false,
) : ScreenAdapter() {
    private val sim: Simulation = runner.sim
    private val world = WorldRenderer(assets, sim, seat)
    private val fixed = shared || watching
    private val camera =
        if (preview || fixed) {
            WorldCamera(sim.map.width, sim.map.height)
        } else {
            WorldCamera(sim.map.width, sim.map.height, TILES_HIGH, 0f, TILES_WIDE)
        }
    var onSketch: ((Int, Int, Boolean) -> Unit)? = null
    private val plan =
        if (preview) {
            BattlePlan(
                camera,
                sim.map.width,
                sim.map.height,
            ) { x, y, start -> onSketch?.invoke(x, y, start) }
        } else {
            null
        }

    fun editPlan(clear: Boolean) {
        plan?.edit(clear)
    }

    fun receivePlan(
        x: Int,
        y: Int,
        start: Boolean,
        alternate: Boolean = false,
    ) {
        (if (alternate) plan?.third else plan?.partner)?.add(x, y, start)
    }

    private val effects = Effects()
    private val overlay = Overlay()
    private val projection = Matrix4()
    var largeStick = false
    var hideStick = false
    var sensitive = false
    private var padMoving = false

    fun padZoom(factor: Float) {
        if (!fixed && !preview && !paused && !sim.finished) camera.zoomBy(factor)
    }


    fun padMove(
        x: Float,
        y: Float,
    ) {
        if (preview || !pilot.enabled || paused || sim.finished || touch.steering()) return
        // The physical stick already has the upstream radial dead zone applied.
        if (!padMoving && x == 0f && y == 0f) return
        padMoving = pilot.steer(x, y, if (sensitive) 0.72f else 1f, !padMoving, deadZone = 0f)
    }

    private val stickSize get() = if (largeStick) 58f else STICK_DP
    private val dp = assets.dp

    val pilot = Pilot(seat, runner::submit)
    private val partner = if (shared) Pilot(SimConfig.JOINER_SEAT, runner::submit) else null
    private val partnerPickup = PickupAssist()

    fun partnerMove(x: Float, y: Float) {
        if (paused || sim.finished) return
        partner?.steer(x, y, if (sensitive) .72f else 1f, false, deadZone = 0f)
    }

    private var width = 1f
    private var height = 1f

    /** Structure type being placed, or -1. */
    var buildType: Int
        get() = overlay.buildType
        set(value) {
            if (value != overlay.buildType) touch.cancelPlacement()
            overlay.buildType = value
            overlay.ghostX = -1
            if (value >= 0) overlay.selected = 0 else pilot.clearOrders()
        }

    /** Id of the selected structure, or 0. */
    val selected: Int get() = overlay.selected

    /** Id of the hint to show, "" for none. Set here and by the app. */
    var hint: String = ""

    /** Stops the simulation clock; the world stays drawn. */
    var paused: Boolean = false
        set(value) {
            if (value && !field) {
                touch.reset()
                partner?.releaseStick()
            }
            field = value
        }

    /** False to skip particle bursts (a setting). Beams stay. */
    var particles: Boolean = true

    /** Called after every simulation tick, while [Simulation.events] holds that tick's events. */
    var onTick: ((Simulation) -> Unit)? = null

    /** Called when the player long-presses the map to ping it, with the fixed-point position. */
    var onMark: ((x: Int, y: Int) -> Unit)? = null

    var characters: CharacterStage?
        get() = world.stage
        set(value) {
            world.stage = value
        }

    // Map pings on show: position in tiles, seconds left, and whose it is.
    private val markX = FloatArray(MAX_MARKS)
    private val markY = FloatArray(MAX_MARKS)
    private val markLife = FloatArray(MAX_MARKS)
    private val markSeat = IntArray(MAX_MARKS)
    private var nextMark = 0

    // Frame-rate log, so performance can be read from logcat.
    private var logSeconds = 0f
    private var logFrames = 0
    private var logWorst = 0f
    private val pacing = FrameWindow()

    init {
        runner.beforeTick = {
            if (!preview && pilot.enabled) collect(it)
            pilot.update(it)
            partner?.let { second ->
                collect(it, SimConfig.JOINER_SEAT, partnerPickup)
                second.update(it)
            }
        }
        runner.onTick = ::tick
    }

    override fun show() {
        Gdx.input.inputProcessor = if (watching || twinPanels) null else plan ?: touch
        resize(Gdx.graphics.width, Gdx.graphics.height)
        if (!fixed) camera.follow(runner.shipX(seat), runner.shipY(seat), 1f)
    }

    override fun pause() {
        touch.reset()
    }

    override fun hide() {
        touch.reset()
        world.stage?.clear()
        Gdx.input.inputProcessor = null
    }

    /** The preview and live board may use the exact same immutable map. */
    fun reuseTerrain(previous: MatchScreen) = world.reuseTerrain(previous.world)

    override fun dispose() = world.dispose()

    // The ground picture lives on the graphics chip, which may have dropped it while the app was away.
    override fun resume() = world.dispose()

    private var twinPanels = false
    private var followSeat = -1
    private val mapHeld = BooleanArray(2)

    fun holdOverview(player: Int, held: Boolean) {
        if (shared && player in mapHeld.indices) mapHeld[player] = held
    }

    fun panels(enabled: Boolean) {
        if (!shared || enabled == twinPanels) return
        twinPanels = enabled
        Gdx.input.inputProcessor = if (enabled) null else touch
        resize(Gdx.graphics.width, Gdx.graphics.height)
    }

    /** -1 fills the display, -2 fits the entire map, nonnegative indices follow a ship. */
    fun viewPilot(index: Int) {
        if (!watching) return
        followSeat = if (index in -2 until sim.setup.players) index else -1
        when (followSeat) {
            -2 -> camera.zoomBy(0f)
            -1 -> camera.fill()
            else -> camera.fill(1.55f)
        }
        if (followSeat < 0) camera.follow(sim.map.width * .5f, sim.map.height * .5f, 1f)
    }

    fun panViewer(dx: Float, dy: Float) {
        if (!watching) return
        if (followSeat != -1) {
            followSeat = -1
            camera.fill()
        }
        camera.pan(dx, dy)
    }

    override fun resize(
        width: Int,
        height: Int,
    ) {
        touch.reset()
        this.width = width.toFloat()
        this.height = height.toFloat()
        if (preview) {
            camera.resize(this.width, this.height, insets.top, insets.bottom, insets.left)
        } else {
            camera.resize(this.width, this.height, 0f, 0f)
            if (watching) viewPilot(followSeat)
            else if (shared || camera.pixelsPerTile < camera.fillPixelsPerTile) camera.fill()
        }
        projection.setToOrtho2D(0f, 0f, this.width, this.height)
    }

    override fun render(delta: Float) {
        if (!twinPanels) touch.update(delta)
        if (!paused && !preview) {
            runner.update(delta)
            effects.update(delta * runner.speed)
        }
        if (overlay.selected != 0 && (sim.finished || sim.structure(overlay.selected) == null)) overlay.selected = 0
        if (sim.finished) overlay.buildType = -1
        if (followSeat >= 0) camera.follow(runner.shipX(followSeat), runner.shipY(followSeat), 1f)
        if (shared && (mapHeld[0] || mapHeld[1] || touch.overview())) {
            camera.zoomBy(0f)
        } else if (shared) {
            val a = if (sim.ships[0].alive) 0 else 1
            val b = if (sim.ships[1].alive) 1 else a
            camera.framePair(runner.shipX(a), runner.shipY(a), runner.shipX(b), runner.shipY(b), delta)
        }
        if (!preview && !fixed) followShip(delta)
        overlay.orders = pilot.orders
        aimGhost()

        ScreenUtils.clear(0.06f, 0.08f, 0.11f, 1f)
        val batch = assets.batch
        batch.projectionMatrix = projection
        batch.begin()
        val scale = minOf(MINI_DP * dp / sim.map.width, MINI_DP * dp * 0.62f / sim.map.height)
        if ((!preview && !fixed) || followSeat >= 0) {
            // The documents are views above this one, so any under the small map have to be left out.
            world.stage?.keepClear(
                width - 14f * dp - sim.map.width * scale,
                insets.top + 12f * dp + sim.map.height * scale,
            )
        } else world.stage?.keepClear(Float.MAX_VALUE, 0f)
        world.draw(runner, camera, effects, overlay, delta, particles)
        plan?.draw(assets)
        drawMarks(delta)
        if ((!preview && !fixed) || followSeat >= 0) {
            world.miniMap(width - 8f * dp, height - insets.top - 6f * dp, scale, camera)
        }
        if (shared) {
            for (index in 0..1) {
                if (!sim.ships[index].alive) continue
                val x = camera.screenX(runner.shipX(index))
                val y = height - camera.screenY(runner.shipY(index))
                assets.tint(if (index == 0) 0x56E9FF else 0xFFC35D, .9f)
                val ring = camera.pixelsPerTile * .82f
                assets.circle(x, y, ring, 1.3f * dp)
                for (bar in 0..index) {
                    assets.rect(x + (bar - index * .5f) * 4 * dp - dp, y + ring + dp, 2 * dp, 4 * dp)
                }
            }
        }
        if (!preview && !watching && !twinPanels && !hideStick) touch.draw()
        batch.setColor(1f, 1f, 1f, 1f)
        batch.end()
        if (!preview && !paused && !sim.finished) logFrameRate(delta)
    }

    // ---- Camera -------------------------------------------------------------------------------------------

    /** Seconds since the player last dragged the map; the camera goes back to the ship when it moves again. */
    private var looking = false

    private fun followShip(delta: Float) {
        if (pilot.stickX != 0f || pilot.stickY != 0f) looking = false
        if (!looking) {
            val ahead = LOOK_AHEAD
            camera.follow(
                runner.shipX(seat) + pilot.stickX * ahead,
                runner.shipY(seat) + pilot.stickY * ahead,
                minOf(1f, delta * 5f),
            )
        }
    }

    // ---- Simulation events to effects ---------------------------------------------------------------------

    private fun tick(sim: Simulation) {
        onTick?.invoke(sim)
        for (e in sim.events) {
            when (e) {
                is ShotFired -> {
                    val x = e.x * T
                    val y = e.y * T
                    world.aim(e.id, e.fromX + 0.5f, e.fromY + 0.5f, x, y)
                    if (e.splash > 0) {
                        effects.ring(x, y, e.splash * T, 0xFFC27A)
                        if (particles) effects.burst(x, y, 0xFF9A3C, 6, 2f, 0.3f, 0.1f)
                    }
                    effects.beam(e.fromX + 0.5f, e.fromY + 0.5f, x, y, WorldRenderer.TEAM[e.team])
                }

                is UnitKilled -> {
                    if (particles) {
                        effects.burst(e.x * T, e.y * T, WorldRenderer.TEAM[e.team], 5, 1.8f, 0.35f, 0.08f)
                    }
                }

                is CoreHit -> {
                    effects.ring(e.x * T, e.y * T, 0.7f, WorldRenderer.TEAM[1 - e.core])
                    if (particles) effects.burst(e.x * T, e.y * T, 0xFFC27A, 6, 2.2f, 0.4f, 0.1f)
                }

                is BreachBlow -> {
                    if (particles) effects.burst(e.x + 0.5f, e.y + 0.5f, 0xF2C230, 6, 2f, 0.3f, 0.08f)
                }

                is JamPulse -> {
                    effects.ring(e.x * T, e.y * T, e.radius * T, 0xF2C230)
                }

                is OreLanded -> {
                    effects.ring(e.x + 0.5f, e.y + 0.5f, 1.1f, WorldRenderer.FLUX)
                }

                is FluxPaid -> {
                    effects.ring(e.x + 0.5f, e.y + 0.5f, 0.9f, WorldRenderer.FLUX)
                    if (particles) effects.burst(e.x + 0.5f, e.y + 0.5f, WorldRenderer.FLUX, 8, 1.6f, 0.5f, 0.08f)
                }

                is StructureBuilt -> {
                    effects.ring(e.x + 0.5f, e.y + 0.5f, 0.9f, WorldRenderer.TEAM[e.team])
                }

                is StructureGone -> {
                    world.gone(e.id)
                    if (e.destroyed) {
                        effects.ring(e.x + 0.5f, e.y + 0.5f, 1.2f, 0xFF9A3C)
                        effects.burst(e.x + 0.5f, e.y + 0.5f, 0x9AA5AE, 14, 2.6f, 0.6f, 0.13f)
                    }
                }

                is ShipLost -> {
                    val team = SimConfig.teamOf(e.seat)
                    effects.ring(e.x * T, e.y * T, 1.6f, WorldRenderer.TEAM[team])
                    effects.burst(e.x * T, e.y * T, 0xD9DDE0, 18, 3f, 0.7f, 0.14f)
                }

                is ArmyLaunched -> {
                    effects.ring(
                        sim.map.coreCenterX(e.team) * T,
                        sim.map.coreCenterY(e.team) * T,
                        2.2f,
                        WorldRenderer.TEAM[e.team],
                    )
                }

                is CommandRejected -> {
                    if (e.command.player == seat) pilot.rejected(e)
                }

                else -> {}
            }
        }
    }

    // ---- Controls -----------------------------------------------------------------------------------------

    private val touch = Touch()

    private inner class Touch : InputAdapter() {
        private val downX = FloatArray(POINTERS)
        private val downY = FloatArray(POINTERS)
        private val x = FloatArray(POINTERS)
        private val y = FloatArray(POINTERS)
        private val role = IntArray(POINTERS)
        private val held = FloatArray(POINTERS)
        private var pinch = 0f
        private val steered = BooleanArray(POINTERS)

        fun cancelPlacement() {
            for (i in role.indices) if (role[i] == PAINT || role[i] == PRESS) role[i] = DONE
            placing = -1
        }

        fun steering() = role.contains(STICK)

        fun overview() = role.count { it == PINCH } >= 2

        fun reset() {
            padMoving = false
            role.fill(FREE)
            placing = -1
            pinch = 0f
            pilot.releaseStick()
        }

        /** Where a finger is placing something, in screen pixels, or -1. */
        var placing = -1

        fun fingerX(): Float = x[placing]

        fun fingerY(): Float = y[placing]

        override fun touchDown(
            screenX: Int,
            screenY: Int,
            pointer: Int,
            button: Int,
        ): Boolean {
            if (pointer >= POINTERS || paused || sim.finished || preview) return false
            if (role[pointer] != FREE) lift(pointer, false)
            steered[pointer] = false
            x[pointer] = screenX.toFloat()
            y[pointer] = screenY.toFloat()
            downX[pointer] = x[pointer]
            downY[pointer] = y[pointer]
            held[pointer] = 0f
            val others = (0 until POINTERS).filter {
                it != pointer && role[it] != FREE && (role[it] != STICK || (shared && !steered[it]))
            }
            role[pointer] =
                when {
                    role.none { it == STICK } && others.isEmpty() && x[pointer] < width * STICK_SHARE -> STICK
                    others.isNotEmpty() -> PINCH
                    else -> PRESS
                }
            if (role[pointer] == STICK && padMoving) {
                padMoving = false
                pilot.releaseStick()
            }
            if (role[pointer] == PINCH) {
                for (o in others) role[o] = PINCH
                placing = -1
                pinch = spread()
            }
            return true
        }

        override fun touchDragged(
            screenX: Int,
            screenY: Int,
            pointer: Int,
        ): Boolean {
            if (pointer >= POINTERS || role[pointer] == FREE) return false
            val dx = screenX - x[pointer]
            val dy = screenY - y[pointer]
            x[pointer] = screenX.toFloat()
            y[pointer] = screenY.toFloat()
            val far = distance(x[pointer] - downX[pointer], y[pointer] - downY[pointer]) > SLOP_DP * dp
            when (role[pointer]) {
                STICK -> {
                    steer(pointer)
                }

                PRESS -> {
                    if (far) {
                        role[pointer] = if (buildType >= 0) PAINT else LOOK
                        if (role[pointer] == PAINT) placing = pointer
                    }
                }

                LOOK -> {
                    looking = true
                    if (!fixed) camera.pan(dx, dy)
                }

                PAINT -> {
                    if (buildType < 0) return false
                    place(x[pointer], y[pointer], quiet = true)
                }

                PINCH -> {
                    val now = spread()
                    if (pinch > 0f && now > 0f) padZoom(now / pinch)
                    pinch = now
                }
            }
            return true
        }

        override fun touchUp(
            screenX: Int,
            screenY: Int,
            pointer: Int,
            button: Int,
        ): Boolean = lift(pointer, tapped = true)

        override fun touchCancelled(
            screenX: Int,
            screenY: Int,
            pointer: Int,
            button: Int,
        ): Boolean = lift(pointer, tapped = false)

        private fun lift(
            pointer: Int,
            tapped: Boolean,
        ): Boolean {
            if (pointer >= POINTERS) return false
            val was = role[pointer]
            role[pointer] = FREE
            if (placing == pointer) placing = -1
            if (was == STICK) pilot.releaseStick()
            // An untouched map tile on the left is still tappable outside the stick.
            val onStick = distance(downX[pointer] - width * 0.13f, downY[pointer] - height * 0.74f) <= stickSize * dp
            val mapTap = was == PRESS || (was == STICK && !onStick && !steered[pointer])
            val still = distance(x[pointer] - downX[pointer], y[pointer] - downY[pointer]) <= SLOP_DP * dp
            if (tapped && still && held[pointer] < TAP_SECONDS && mapTap) {
                tap(x[pointer], y[pointer])
            }
            if (was == PINCH) for (i in 0 until POINTERS) if (role[i] == PINCH) role[i] = LOOK
            return true
        }

        fun update(delta: Float) {
            for (i in 0 until POINTERS) {
                if (role[i] == FREE) continue
                if (!Gdx.input.isTouched(i)) {
                    lift(i, false)
                    continue
                }
                val before = held[i]
                held[i] += delta
                if (role[i] == PRESS && before < HOLD_SECONDS && held[i] >= HOLD_SECONDS && buildType < 0) {
                    role[i] = DONE
                    val wx = (camera.worldX(x[i]) * Fx.ONE).toInt()
                    val wy = (camera.worldY(y[i]) * Fx.ONE).toInt()
                    mark(wx, wy, seat)
                    onMark?.invoke(wx, wy)
                }
            }
        }

        private fun steer(pointer: Int) {
            val dx = x[pointer] - downX[pointer]
            val dy = y[pointer] - downY[pointer]
            // Anchor the origin even on long swipes. Coming back to center always stops.
            if (pilot.steer(dx, dy, stickSize * dp * (if (sensitive) 0.72f else 1f), !steered[pointer])) {
                steered[pointer] =
                    true
            }
        }

        private fun spread(): Float {
            val two = (0 until POINTERS).filter { role[it] == PINCH }
            if (two.size < 2) return 0f
            return distance(x[two[0]] - x[two[1]], y[two[0]] - y[two[1]])
        }

        fun draw() {
            val i = role.indexOf(STICK)
            val bx = if (i >= 0) downX[i] else width * 0.13f
            val by = height - if (i >= 0) downY[i] else height * 0.74f
            val r = stickSize * dp
            val held = i >= 0
            assets.tint(0x04132A, if (held) 0.52f else 0.3f)
            assets.disc(bx, by, r)
            assets.tint(0x7ADFFF, if (held) 0.76f else 0.36f)
            assets.circle(bx, by, r, 1.5f * dp)
            for (sign in -1..1 step 2) {
                assets.rect(bx + sign * r * 0.88f - 3 * dp, by - dp, 6 * dp, 2 * dp)
                assets.rect(bx - dp, by + sign * r * 0.88f - 3 * dp, 2 * dp, 6 * dp)
            }
            val knobX = bx + pilot.stickX * r
            val knobY = by - pilot.stickY * r
            assets.tint(0x449BEE, if (held) 0.67f else 0.32f)
            assets.disc(knobX, knobY, r * 0.41f)
            assets.tint(0xDAF6FF, if (held) 0.87f else 0.53f)
            assets.circle(knobX, knobY, r * 0.41f, 1.5f * dp)
            assets.disc(knobX, knobY, r * 0.075f)
        }
    }

    private fun distance(
        dx: Float,
        dy: Float,
    ): Float = sqrt(dx * dx + dy * dy)

    private fun tap(
        px: Float,
        py: Float,
    ) {
        if (sim.finished || paused) return
        hint = ""
        if (buildType >= 0) {
            place(px, py, quiet = false)
            return
        }
        val s = sim.structureOn(floor(camera.worldX(px)).toInt(), floor(camera.worldY(py)).toInt())
        overlay.selected = if (s == null || s.id == overlay.selected) 0 else s.id
    }

    /** Puts the tile at a screen point on the pilot's list. With [quiet] a bad tile is passed over in silence. */
    private fun place(
        px: Float,
        py: Float,
        quiet: Boolean,
    ) {
        if (sim.finished || paused) return
        val x = floor(camera.worldX(px)).toInt()
        val y = floor(camera.worldY(py)).toInt()
        val problem = if (sim.ships[seat].alive) problemAt(x, y) else Reject.SHIP_DOWN
        if (problem == null) {
            pilot.order(buildType, x, y)
        } else if (!quiet) {
            hint = problem.name.lowercase()
        }
    }

    /** Why the structure being placed cannot stand on ([x], [y]), leaving out reach, which flying there mends. */
    private fun problemAt(
        x: Int,
        y: Int,
    ): Reject? {
        val problem = sim.buildProblem(seat, buildType, x, y)
        if (problem != Reject.TOO_FAR) return problem
        sim.siteProblem(SimConfig.teamOf(seat), x, y)?.let { return it }
        return if (sim.catalog.structures[buildType]
                .tiers[0]
                .cost > sim.flux(SimConfig.teamOf(seat))
        ) {
            Reject.NOT_ENOUGH_FLUX
        } else {
            null
        }
    }

    /** While building, shows the structure under the finger, or else under the ship. */
    private fun aimGhost() {
        if (buildType < 0) return
        val ship = sim.ships[seat]
        val fingers = touch.placing >= 0
        val x = if (fingers) floor(camera.worldX(touch.fingerX())).toInt() else Fx.tile(ship.x)
        val y = if (fingers) floor(camera.worldY(touch.fingerY())).toInt() else Fx.tile(ship.y)
        overlay.ghostX = x
        overlay.ghostY = y
        overlay.ghostGood = ship.alive && sim.map.inside(x, y) && problemAt(x, y) == null
    }

    /** Orders the structure being placed on the tile under the ship. */
    fun buildHere() {
        if (buildType < 0) return
        val ship = sim.ships[seat]
        val x = Fx.tile(ship.x)
        val y = Fx.tile(ship.y)
        val problem = problemAt(x, y)
        if (problem == null) pilot.order(buildType, x, y) else hint = problem.name.lowercase()
    }

    fun inspect(id: Int) {
        buildType = -1
        overlay.selected = id
    }

    fun deselect() {
        overlay.selected = 0
    }

    private val pickup = PickupAssist()

    private fun collect(state: Simulation, seat: Int = this.seat, pickup: PickupAssist = this.pickup) {
        val ship = state.ships[seat]
        if (!pickup.ready(state.tick, ship.alive, ship.cargo) || state.oreInReach(ship) == null) return
        pickup.sent(
            runner.submit(
                io.github.hoford.siegeweave.sim
                    .Tether(seat),
            ),
        )
    }

    fun submit(command: Command) {
        runner.submit(command)
    }

    /** Forgets what is drawn from the previous state, after the simulation was replaced by a snapshot. */
    fun stateReplaced() {
        touch.reset()
        pilot.clearOrders()
        pickup.reset()
        runner.stateReplaced()
        pilot.stateReplaced()
    }

    // ---- Map pings ----------------------------------------------------------------------------------------

    /** Shows a map ping from the player in [bySeat] at a fixed-point position for a few seconds. */
    fun mark(
        x: Int,
        y: Int,
        bySeat: Int,
    ) {
        markX[nextMark] = x * T
        markY[nextMark] = y * T
        markLife[nextMark] = MARK_SECONDS
        markSeat[nextMark] = bySeat
        nextMark = (nextMark + 1) % MAX_MARKS
    }

    private fun drawMarks(delta: Float) {
        for (i in 0 until MAX_MARKS) {
            if (markLife[i] <= 0f) continue
            markLife[i] -= delta
            // Two rings that pulse outwards once a second.
            val pulse = (MARK_SECONDS - markLife[i]) % 1f
            val cx = camera.screenX(markX[i])
            val cy = height - camera.screenY(markY[i])
            assets.tint(if (markSeat[i] == 0) 0xF4F7F9 else 0xFFE14D, 1f - pulse * 0.7f)
            assets.circle(cx, cy, (0.3f + pulse * 0.9f) * camera.pixelsPerTile, 3f * dp)
            assets.circle(cx, cy, 0.15f * camera.pixelsPerTile, 3f * dp)
        }
    }

    private fun logFrameRate(delta: Float) {
        pacing.add(delta)
        logSeconds += delta
        logFrames++
        logWorst = maxOf(logWorst, delta)
        if (logSeconds < LOG_EVERY_SECONDS) return
        Gdx.app.log(
            WorldRenderer.TAG,
            "fps=%.1f worstFrameMs=%.1f tick=%d units=%d structures=%d cores=%d/%d flux=%d speed=%d".format(
                logFrames / logSeconds,
                logWorst * 1000f,
                sim.tick,
                sim.units.count,
                sim.structures.size,
                sim.coreHp(0) / 1000,
                sim.coreHp(1) / 1000,
                sim.flux(SimConfig.teamOf(seat)),
                runner.speed,
            ),
        )
        logSeconds = 0f
        logFrames = 0
        logWorst = 0f
        Gdx.app.log("Pacing", pacing.report())
    }

    companion object {
        private const val T = MatchRunner.TILE

        /** Tiles from top to bottom at the starting zoom. */
        const val TILES_HIGH: Float = 11f

        /** Least tiles from side to side at the starting zoom, for an unfolded phone or a tablet. */
        const val TILES_WIDE: Float = 28f

        private const val MAX_MARKS = 8
        private const val MARK_SECONDS = 4f
        private const val LOG_EVERY_SECONDS = 5f
        private const val MINI_DP = 120f
        private const val LOOK_AHEAD = 1.2f

        private const val POINTERS = 5
        private const val FREE = 0
        private const val STICK = 1
        private const val PRESS = 2
        private const val LOOK = 3
        private const val PAINT = 4
        private const val PINCH = 5
        private const val DONE = 6
        private const val STICK_SHARE = 0.38f
        private const val STICK_DP = 46f
        private const val SLOP_DP = 10f
        private const val TAP_SECONDS = 0.3f
        private const val HOLD_SECONDS = 0.6f
    }
}
