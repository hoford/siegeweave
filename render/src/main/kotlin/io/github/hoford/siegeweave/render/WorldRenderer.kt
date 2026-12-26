package io.github.hoford.siegeweave.render

import com.badlogic.gdx.Gdx
import com.badlogic.gdx.graphics.Pixmap
import com.badlogic.gdx.graphics.Texture
import com.badlogic.gdx.graphics.g2d.TextureRegion
import com.badlogic.gdx.graphics.glutils.FrameBuffer
import com.badlogic.gdx.graphics.glutils.ShaderProgram
import com.badlogic.gdx.math.Matrix4
import io.github.hoford.siegeweave.sim.Fx
import io.github.hoford.siegeweave.sim.Move
import io.github.hoford.siegeweave.sim.Navigation
import io.github.hoford.siegeweave.sim.SimConfig
import io.github.hoford.siegeweave.sim.Simulation
import io.github.hoford.siegeweave.sim.Structure
import io.github.hoford.siegeweave.sim.StructureKind
import io.github.hoford.siegeweave.sim.Targets
import io.github.hoford.siegeweave.sim.Tile
import io.github.hoford.siegeweave.sim.UnitSpecial
import kotlin.math.abs
import kotlin.math.atan2

/** What the player is doing, for the renderer to show. */
class Overlay {
    /** Structure type being placed, or -1. */
    var buildType: Int = -1

    /** Tile under the finger or the ship while placing, and what stands in the way there (true if nothing). */
    var ghostX: Int = -1
    var ghostY: Int = -1
    var ghostGood: Boolean = false

    /** Id of the selected structure, or 0. */
    var selected: Int = 0
    var orders: List<Pilot.Order> = emptyList()
}

/**
 * Draws the battlefield, interpolated between ticks: ground, structures, units and effects from the sprite
 * sheet, and the list of live documents (cores, ships, minerals) for the app to show on top. It reads the
 * simulation and never changes it. Everything is in screen pixels (y up) through one batch.
 */
class WorldRenderer(
    private val assets: RenderAssets,
    private val sim: Simulation,
    /** The seat on this phone. */
    private val seat: Int,
) {
    private val map = sim.map
    private val layout = assets.layout
    private val team = SimConfig.teamOf(seat)

    /** Where the cores, ships and minerals go; null leaves them out. */
    var stage: CharacterStage? = null

    /** Seconds since the match began, for animation only. */
    private var clock = 0f

    // Which way things face, which the simulation does not keep. Units share slots by id; two in one slot
    // would only swap headings for a moment.
    private val unitHeading = FloatArray(HEADINGS)
    private val aims = HashMap<Int, Float>()
    private val shipHeading = FloatArray(SimConfig.SEATS) { if (SimConfig.teamOf(it) == 0) 90f else 270f }

    private val routes = Array(SimConfig.TEAMS) { IntArray(MAX_ROUTE) }
    private val routeLengths = IntArray(SimConfig.TEAMS)
    private var routeKey = Long.MIN_VALUE

    private var camera = WorldCamera(1, 1)
    private var height = 1f
    private var tile = 1f

    private fun sx(x: Float): Float = camera.screenX(x)

    private fun sy(y: Float): Float = height - camera.screenY(y)

    private fun visible(
        px: Float,
        py: Float,
        margin: Float,
    ): Boolean = px > -margin && py > -margin && px < camera.screenWidth + margin && py < height + margin

    /** Structure [id] fired at the point ([x], [y]) in tiles: its turret turns there. */
    fun aim(
        id: Int,
        fromX: Float,
        fromY: Float,
        x: Float,
        y: Float,
    ) {
        aims[id] = heading(x - fromX, y - fromY)
    }

    /** Degrees clockwise from up the screen for a direction with y down. */
    private fun heading(
        dx: Float,
        dy: Float,
    ): Float = atan2(dx, -dy) * DEGREES

    fun gone(id: Int) {
        aims.remove(id)
    }

    fun draw(
        runner: MatchRunner,
        view: WorldCamera,
        effects: Effects,
        overlay: Overlay,
        delta: Float,
        particles: Boolean,
    ) {
        camera = view
        height = view.screenHeight
        tile = view.pixelsPerTile
        clock += delta
        ground()
        bridges()
        if (particles) atmosphere()
        routes(overlay)
        lighting(runner)
        ore(runner)
        structures(overlay)
        units(runner)
        tethers(runner)
        effects(effects)
        ghosts(overlay)
        stage?.let { live(runner, it) }
        assets.batch.setColor(1f, 1f, 1f, 1f)
    }

    private fun phase(
        perSecond: Float,
        offset: Int = 0,
    ): Int = ((clock * perSecond + offset * 0.37f) * SpriteLayout.PHASES).toInt() and (SpriteLayout.PHASES - 1)

    // ---- Ground -------------------------------------------------------------------------------------------

    private fun ground() {
        val picture = terrain()
        val left = sx(0f)
        val bottom = sy(map.height.toFloat())
        surround(left, bottom)
        if (picture != null) {
            assets.batch.setColor(1f, 1f, 1f, 1f)
            assets.batch.draw(picture, left, bottom, map.width * tile, map.height * tile)
        } else {
            assets.tint(0x19262F)
            assets.rect(left, bottom, map.width * tile, map.height * tile)
            assets.tint(0x3A4B55)
            for (cell in 0 until map.cells) {
                if (map.tile(cell % map.width, cell / map.width) != Tile.ROCK) continue
                assets.rect(sx((cell % map.width).toFloat()), sy(cell / map.width + 1f), tile, tile)
            }
        }
        for (i in map.oreSites.indices) {
            val cell = map.oreSites[i]
            val rich = map.tile(cell % map.width, cell / map.width) == Tile.RICH_ORE
            val x = sx(cell % map.width + 0.5f)
            val y = sy(cell / map.width + 0.5f)
            if (!visible(x, y, tile)) continue
            assets.tint(if (rich) RICH else FLUX, 0.16f)
            assets.disc(x, y, tile * 0.42f)
            assets.tint(if (rich) RICH else FLUX, 0.4f)
            assets.circle(x, y, tile * 0.42f, tile * 0.035f)
        }
        for (cell in map.relays) {
            assets.batch.setColor(1f, 1f, 1f, 1f)
            assets.sprite(
                layout.relay(phase(0.6f)),
                sx(cell % map.width + 0.5f),
                sy(cell / map.width + 0.5f),
                tile * 1.1f,
            )
        }
    }

    /** Recessed, hatched table edge. Draw it underneath the board, leaving touch geometry alone. */
    private fun surround(
        left: Float,
        bottom: Float,
    ) {
        val width = camera.screenWidth
        val w = map.width * tile
        val h = map.height * tile
        if (left <= 0 && bottom <= 0 && left + w >= width && bottom + h >= height) return
        val pitch = maxOf(tile * 0.56f, 12f)
        assets.tint(0x081322)
        assets.rect(0f, 0f, width, height)
        assets.tint(0x162639, 0.68f)
        var start = (left - bottom) % pitch - height - pitch
        while (start < width) {
            assets.line(start, 0f, start + height, height, maxOf(1f, tile * 0.032f))
            start += pitch
        }
        val rim = tile * 0.21f
        assets.tint(0x030C18)
        assets.rect(left - rim, bottom - rim, w + 2 * rim, h + 2 * rim)
        assets.tint(0x32475C)
        assets.rect(left - rim * 0.32f, bottom - rim * 0.32f, w + rim * 0.64f, h + rim * 0.64f)
        assets.tint(0x77B2CF, 0.65f)
        for (i in 0..map.width step 2) {
            val size = if (i % 8 == 0) rim else rim * 0.5f
            assets.rect(left + i * tile, bottom - rim, rim * 0.23f, size)
            assets.rect(left + i * tile, bottom + h + rim - size, rim * 0.23f, size)
        }
        for (i in 0..map.height step 2) {
            val size = if (i % 8 == 0) rim else rim * 0.5f
            assets.rect(left - rim, bottom + i * tile, size, rim * 0.23f)
            assets.rect(left + w + rim - size, bottom + i * tile, size, rim * 0.23f)
        }
    }

    /** Embers, pollen, snow or violet motes. Keep them below the play pieces and away from the map edge. */
    private fun atmosphere() {
        if (map.width < 6 || map.height < 5) return
        val mission = sim.mission.number
        val snow = mission == 3 || mission == 5
        val color =
            when (mission) {
                1 -> 0xFFAC5F
                2, 4 -> 0xF5FFAD
                3, 5 -> 0xCBF3FF
                else -> 0xD59BFF
            }
        val speed = if (snow) 0.24f else 0.13f
        for (i in 0 until if (snow) 154 else 94) {
            val phase = clock * speed * (1f + i % 7 * 0.09f) + i * 0.737f
            val t = phase % 1f
            val wind = if (snow) t * 1.8f else kotlin.math.sin(phase * 5f) * 0.4f
            val x = sx(1.45f + (i * 2.345f + phase.toInt() * 1.35f) % (map.width - 5f) + wind)
            val y =
                sy(1f + (i * 5.711f + phase.toInt() * 2.16f) % (map.height - 4f) + if (snow) t * 2f else 2f - t * 2f)
            if (!visible(x, y, tile)) continue
            val alpha = t * (1f - t)
            assets.tint(color, alpha * 0.96f)
            assets.glow(x, y, tile * 0.19f)
            assets.tint(color, alpha * 2.25f)
            assets.disc(x, y, maxOf(0.85f, tile * 0.029f))
        }
    }

    private fun bridges() {
        if (!map.hasBridges) return
        for (cell in 0 until map.cells) {
            val t = map.tile(cell % map.width, cell / map.width)
            if (!t.bridge) continue
            val up = (if (t == Tile.BRIDGE_1) 0 else 1) == sim.nav.bridgeUp
            val x = sx(cell % map.width + 0.5f)
            val y = sy(cell / map.width + 0.5f)
            // A lowered bridge shows faintly, so the player can see what the relay would bring up.
            assets.batch.setColor(1f, 1f, 1f, if (up) 1f else 0.16f)
            assets.sprite(layout.bridge, x, y, tile + 0.6f)
        }
    }

    /** Where each side's ground units will walk, as dots flowing towards the core they are after. */
    private fun routes(overlay: Overlay) {
        val placing = overlay.buildType >= 0 && overlay.ghostGood
        val extra = if (placing) map.cell(overlay.ghostX, overlay.ghostY) else Navigation.NONE
        val key =
            extra + (sim.nav.bridgeUp + 2L * (sim.structures.size + 1000L * sim.stats.sumOf { it.built })) * 100_000L
        if (key != routeKey) {
            routeKey = key
            for (t in 0 until SimConfig.TEAMS) routeLengths[t] = sim.nav.route(t, extra, routes[t])
        }
        for (t in 0 until SimConfig.TEAMS) {
            // The way in to one's own core is the one being shaped while building.
            val strong = overlay.buildType >= 0 && t != team
            val route = routes[t]
            val flow = clock * 1.5f % 1f
            assets.tint(TEAM[t], if (strong) 0.95f else 0.38f)
            val side = if (t == 0) -0.1f else 0.1f
            for (i in 0 until routeLengths[t] - 1) {
                val x = route[i] % map.width + 0.5f
                val y = route[i] / map.width + 0.5f
                val nx = route[i + 1] % map.width + 0.5f
                val ny = route[i + 1] / map.width + 0.5f
                val px = sx(x + (nx - x) * flow + side)
                val py = sy(y + (ny - y) * flow + side)
                if (visible(px, py, tile)) assets.disc(px, py, tile * (if (strong) 0.1f else 0.065f))
            }
        }
    }

    /** Light the floor beneath the original animated documents. Everything uses the visual clock. */
    private fun lighting(runner: MatchRunner) {
        val pulse = abs(clock * 1.3f % 2f - 1f)
        for (team in 0 until SimConfig.TEAMS) {
            val x = sx(map.coreCenterX(team) * T)
            val y = sy(map.coreCenterY(team) * T)
            if (!visible(x, y, tile * 3f)) continue
            assets.tint(TEAM[team], 0.31f + pulse * 0.12f)
            assets.glow(x, y, tile * 3.2f)
            assets.tint(0x020712, 0.83f)
            assets.glow(x + tile * 0.14f, y - tile * 0.26f, tile * 1.95f)
            assets.tint(TEAM[team], 0.65f)
            assets.circle(x, y, tile * 1.16f, tile * 0.044f)
            for (i in 0..3) {
                val angle = clock * 0.52f + i * 1.5707964f
                val px = x + kotlin.math.cos(angle) * tile * 1.16f
                val py = y + kotlin.math.sin(angle) * tile * 1.16f
                assets.tint(TEAM[team], 0.8f)
                assets.glow(px, py, tile * 0.34f)
                assets.tint(0xE8FCFF)
                assets.disc(px, py, tile * 0.056f)
            }
        }
        for (o in sim.ores) {
            if (o.fallTicks > 0 || o.carrier >= 0) continue
            val x = sx(runner.oreX(o))
            val y = sy(runner.oreY(o))
            if (!visible(x, y, tile * 1.3f)) continue
            assets.tint(if (o.rich) RICH else FLUX, 0.32f + 0.18f * pulse)
            assets.glow(x, y, tile * 1.28f)
        }
    }

    private fun ore(runner: MatchRunner) {
        for (o in sim.ores) {
            if (o.fallTicks <= 0) continue
            // A closing ring where a mineral is about to land.
            val left = (o.fallTicks - runner.alpha) / sim.rules.oreFallTicks
            assets.tint(if (o.rich) RICH else FLUX, 0.85f)
            assets.circle(sx(o.x * T), sy(o.y * T), tile * (0.35f + left * 1.3f), tile * 0.05f)
        }
    }

    // ---- Structures ---------------------------------------------------------------------------------------

    private fun structures(overlay: Overlay) {
        val list = sim.structures
        assets.tint(0x020817, 0.62f)
        for (i in list.indices) {
            val s = list[i]
            val x = sx(s.x + 0.5f)
            val y = sy(s.y + 0.5f)
            if (visible(x, y, tile)) assets.glow(x + tile * 0.08f, y - tile * 0.16f, tile * 0.95f)
        }
        for (i in list.indices) {
            val s = list[i]
            val x = sx(s.x + 0.5f)
            val y = sy(s.y + 0.5f)
            if (!visible(x, y, tile)) continue
            val pilot = sim.ships[seat]
            if (pilot.alive && s.team == team && s.tier + 1 < s.def.tiers.size &&
                Fx.tile(pilot.x) == s.x && Fx.tile(pilot.y) == s.y
            ) {
                assets.tint(if (sim.flux(team) >= s.def.tiers[s.tier + 1].cost) 0x62F6D4 else 0xFFC060)
                val edge = tile * 0.58f
                for (side in -1..1 step 2) {
                    assets.line(x - edge, y + side * edge, x + edge, y + side * edge, tile * 0.065f)
                    assets.line(x + side * edge, y - edge, x + side * edge, y + edge, tile * 0.065f)
                }
            }
            if (s.id == overlay.selected) range(s.x + 0.5f, s.y + 0.5f, s.stats.range, TEAM[s.team])
            val working = s.jamTicks == 0 && (s.def.kind != StructureKind.REFINERY || s.queued > 0)
            assets.batch.setColor(1f, 1f, 1f, 1f)
            assets.sprite(layout.structure(s.type, s.team, if (working) phase(0.5f, s.id) else 0), x, y, tile)
        }
        for (i in list.indices) {
            val s = list[i]
            val x = sx(s.x + 0.5f)
            val y = sy(s.y + 0.5f)
            if (!visible(x, y, tile)) continue
            if (s.def.kind == StructureKind.TURRET) {
                assets.batch.setColor(1f, 1f, 1f, 1f)
                val idle = if (s.team == 0) 90f else 270f
                assets.sprite(layout.turret(s.type, s.team), x, y, tile, -(aims[s.id] ?: idle))
            }
            if (s.jamTicks > 0) {
                assets.tint(0x10151C, 0.5f)
                assets.disc(x, y, tile * 0.42f)
                assets.tint(0xF2C230, 0.5f + 0.5f * abs(clock * 4f % 2f - 1f))
                assets.circle(x, y, tile * 0.42f, tile * 0.06f)
            }
            pips(s, x, y)
            if (s.hp < s.stats.hp) bar(x, y - tile * 0.46f, tile * 0.8f, s.hp.toFloat() / s.stats.hp, s.team)
        }
    }

    private fun pips(
        s: Structure,
        x: Float,
        y: Float,
    ) {
        if (s.tier == 0) return
        val side = tile * 0.13f
        val step = tile * 0.19f
        for (k in 0 until s.tier) {
            val px = x - step * (s.tier - 1) / 2f + step * k - side / 2f
            assets.tint(0x10151C)
            assets.rect(px - side * 0.25f, y - tile * 0.38f - side * 0.25f, side * 1.5f, side * 1.5f)
            assets.tint(0xF2C230)
            assets.rect(px, y - tile * 0.38f, side, side)
        }
    }

    private fun bar(
        cx: Float,
        y: Float,
        width: Float,
        share: Float,
        team: Int,
    ) {
        val h = maxOf(3f, tile * 0.07f)
        assets.tint(0x10151C, 0.85f)
        assets.rect(cx - width / 2f - 1f, y - 1f, width + 2f, h + 2f)
        assets.tint(TEAM[team])
        assets.rect(cx - width / 2f, y, width * share.coerceIn(0f, 1f), h)
    }

    private fun range(
        x: Float,
        y: Float,
        radius: Int,
        rgb: Int,
    ) {
        if (radius <= 0) return
        val r = radius * T * tile
        assets.tint(rgb, 0.12f)
        assets.disc(sx(x), sy(y), r)
        assets.tint(rgb, 0.7f)
        assets.circle(sx(x), sy(y), r, maxOf(2f, tile * 0.03f))
    }

    // ---- Units --------------------------------------------------------------------------------------------

    private fun units(runner: MatchRunner) {
        val u = sim.units
        val defs = sim.catalog.units
        // Ground first, then the air above it.
        for (pass in 0..1) {
            for (i in 0 until u.count) {
                val def = defs[u.type[i]]
                if (def.air != (pass == 1)) continue
                val slot = u.id[i] and (HEADINGS - 1)
                val dx = (u.x[i] - u.lastX[i]).toFloat()
                val dy = (u.y[i] - u.lastY[i]).toFloat()
                if (dx != 0f || dy != 0f) unitHeading[slot] = turn(unitHeading[slot], heading(dx, dy), 0.25f)
                val x = sx(runner.unitX(i))
                val y = sy(runner.unitY(i))
                if (!visible(x, y, tile)) continue
                val cell = layout.unit(u.type[i], u.team[i], phase(if (def.air) 4f else 2f, u.id[i]))
                val turned = -unitHeading[slot]
                if (def.air) {
                    assets.batch.setColor(0f, 0f, 0f, 0.35f)
                    assets.sprite(cell, x + tile * 0.14f, y - tile * 0.24f, tile * UNIT_SIZE, turned)
                }
                assets.batch.setColor(1f, 1f, 1f, 1f)
                assets.sprite(cell, x, y, tile * UNIT_SIZE, turned)
                if (def.special == UnitSpecial.SHIELD) {
                    assets.tint(FLUX, 0.22f + 0.08f * abs(clock * 1.5f % 2f - 1f))
                    assets.circle(x, y, def.specialRange * T * tile, tile * 0.04f)
                }
                if (u.hp[i] < def.hp &&
                    def.hp >= BAR_HP
                ) {
                    bar(x, y + tile * 0.4f, tile * 0.6f, u.hp[i].toFloat() / def.hp, u.team[i])
                }
            }
        }
    }

    /** [from] moved a [share] of the short way round to [to], in degrees. */
    private fun turn(
        from: Float,
        to: Float,
        share: Float,
    ): Float {
        var d = (to - from) % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return from + d * share
    }

    // ---- Ships, minerals and cores ------------------------------------------------------------------------

    private fun tethers(runner: MatchRunner) {
        for (o in sim.ores) {
            if (o.carrier < 0) continue
            val x1 = sx(runner.shipX(o.carrier))
            val y1 = sy(runner.shipY(o.carrier))
            val x2 = sx(runner.oreX(o))
            val y2 = sy(runner.oreY(o))
            assets.tint(0x10151C, 0.8f)
            assets.line(x1, y1, x2, y2, tile * 0.11f)
            assets.tint(0xF2C230)
            assets.line(x1, y1, x2, y2, tile * 0.05f)
            val t = clock * 1.7f % 1f
            val px = x2 + t * (x1 - x2)
            val py = y2 + t * (y1 - y2)
            assets.glow(px, py, tile * 0.26f)
            assets.tint(0xFFFCEA)
            assets.disc(px, py, tile * 0.055f)
        }
    }

    private fun live(
        runner: MatchRunner,
        stage: CharacterStage,
    ) {
        stage.begin()

        fun add(
            id: Int,
            doc: Int,
            x: Float,
            y: Float,
            size: Float,
            team: Int = 0,
            secondPilot: Boolean = false,
            heading: Float = 0f,
            thrust: Float = 0f,
            health: Float = 1f,
            alpha: Float = 1f,
        ) {
            val px = camera.screenX(x)
            val py = camera.screenY(y)
            if (!visible(px, py, size * tile)) return
            stage.add(id, doc, px, py, size * tile, team, secondPilot, heading, thrust, health, alpha)
        }
        for (t in 0 until SimConfig.TEAMS) {
            val health = sim.coreHp(t).toFloat() / sim.rules.coreHp
            add(
                CharacterStage.coreId(t),
                CharacterStage.CORE,
                map.coreCenterX(t) * T,
                map.coreCenterY(t) * T,
                2f,
                t,
                health = health,
            )
        }
        for (o in sim.ores) {
            val fall = if (o.fallTicks > 0) (o.fallTicks - runner.alpha) / sim.rules.oreFallTicks else 0f
            add(
                o.id,
                if (o.rich) CharacterStage.ORE_RICH else CharacterStage.ORE,
                runner.oreX(o),
                runner.oreY(o) - fall * FALL_TILES,
                (if (o.rich) 1f else 0.9f) * (1f + fall * 0.5f),
                alpha = 1f - fall * 0.5f,
            )
        }
        for (s in sim.ships) {
            if (!sim.seated(s.seat) || !s.alive) continue
            val thrust = Fx.dist(s.dx, s.dy).toFloat() / Move.MAX
            if (thrust >
                0f
            ) {
                shipHeading[s.seat] = turn(shipHeading[s.seat], heading(s.dx.toFloat(), s.dy.toFloat()), 0.2f)
            }
            add(
                CharacterStage.shipId(s.seat),
                CharacterStage.SHIP,
                runner.shipX(s.seat),
                runner.shipY(s.seat),
                SHIP_SIZE,
                s.team,
                s.seat == SimConfig.JOINER_SEAT,
                shipHeading[s.seat],
                thrust,
                s.hp.toFloat() / sim.rules.shipHp,
            )
        }
        stage.publish()
    }

    // ---- Effects ------------------------------------------------------------------------------------------

    private fun effects(fx: Effects) {
        for (i in 0 until fx.beamCount) {
            val left = fx.beamLife[i] / Effects.BEAM_SECONDS
            val x = sx(fx.beamX1[i])
            val y = sy(fx.beamY1[i])
            val tx = sx(fx.beamX2[i])
            val ty = sy(fx.beamY2[i])
            assets.tint(fx.beamColor[i], left * 0.3f)
            assets.line(x, y, tx, ty, tile * 0.17f)
            assets.tint(fx.beamColor[i], left)
            assets.line(x, y, tx, ty, tile * 0.085f)
            assets.glow(tx, ty, tile * 0.67f)
            assets.glow(x, y, tile * 0.48f)
            assets.tint(0xFFFCE5, left)
            assets.line(x, y, tx, ty, maxOf(1f, tile * 0.032f))
            assets.disc(tx, ty, tile * 0.125f * left)
        }
        for (i in 0 until fx.ringCount) {
            val left = fx.ringLife[i] / Effects.RING_SECONDS
            assets.tint(fx.ringColor[i], left * 0.9f)
            assets.circle(
                sx(fx.ringX[i]),
                sy(fx.ringY[i]),
                fx.ringRadius[i] * tile * (1.1f - left * 0.8f),
                tile * 0.08f * left + 1f,
            )
        }
        for (i in 0 until fx.count) {
            val left = fx.life[i] / fx.span[i]
            assets.tint(fx.color[i], left)
            assets.disc(sx(fx.x[i]), sy(fx.y[i]), fx.size[i] * tile * (0.4f + 0.6f * left))
        }
    }

    // ---- Building -----------------------------------------------------------------------------------------

    private fun ghosts(overlay: Overlay) {
        for (o in overlay.orders) {
            assets.batch.setColor(1f, 1f, 1f, 0.45f)
            ghost(o.type, o.x, o.y)
        }
        if (overlay.buildType < 0) return
        val ship = sim.ships[seat]
        if (ship.alive) {
            assets.tint(0xD9DDE0, 0.35f)
            assets.circle(sx(ship.x * T), sy(ship.y * T), sim.rules.buildRadius * T * tile, maxOf(2f, tile * 0.03f))
        }
        if (overlay.ghostX < 0) return
        val good = overlay.ghostGood
        assets.tint(if (good) FLUX else BAD, 0.4f)
        assets.rect(sx(overlay.ghostX.toFloat()), sy(overlay.ghostY + 1f), tile, tile)
        assets.batch.setColor(1f, 1f, 1f, 0.75f)
        ghost(overlay.buildType, overlay.ghostX, overlay.ghostY)
        range(
            overlay.ghostX + 0.5f,
            overlay.ghostY + 0.5f,
            sim.catalog.structures[overlay.buildType]
                .tiers[0]
                .range,
            if (good) FLUX else BAD,
        )
    }

    private fun ghost(
        type: Int,
        x: Int,
        y: Int,
    ) {
        assets.sprite(layout.structure(type, team, 0), sx(x + 0.5f), sy(y + 0.5f), tile)
        if (sim.catalog.structures[type].kind == StructureKind.TURRET) {
            assets.sprite(layout.turret(type, team), sx(x + 0.5f), sy(y + 0.5f), tile, if (team == 0) -90f else 90f)
        }
    }

    /** The whole map in small, with its top right corner at ([right], [top]) in y-up pixels. */
    fun miniMap(
        right: Float,
        top: Float,
        scale: Float,
        view: WorldCamera,
    ) {
        val w = map.width * scale
        val h = map.height * scale
        val left = right - w
        val bottom = top - h

        fun x(v: Float) = left + v * scale

        fun y(v: Float) = top - v * scale
        val frame = 2f * assets.dp
        assets.tint(0x06101D, 0.95f)
        assets.rect(left - frame, bottom - frame, w + frame * 2f, h + frame * 2f)
        assets.tint(0x688CAC, 0.85f)
        assets.rect(left - frame, top, w + frame * 2f, frame * 0.6f)
        terrain()?.let {
            assets.batch.setColor(0.72f, 0.78f, 0.88f, 0.95f)
            assets.batch.draw(it, left, bottom, w, h)
        }
        for (s in sim.structures) {
            assets.tint(TEAM[s.team], if (s.stats.targets and Targets.GROUND != 0) 1f else 0.7f)
            assets.rect(x(s.x.toFloat()), y(s.y + 1f), scale, scale)
        }
        for (t in 0 until SimConfig.TEAMS) {
            assets.tint(TEAM[t])
            assets.rect(x(map.coreX[t] - 0.5f), y(map.coreY[t] + 2.5f), 3f * scale, 3f * scale)
        }
        // Every third unit is plenty at this size.
        for (i in 0 until sim.units.count step 3) {
            assets.tint(TEAM[sim.units.team[i]], 0.9f)
            assets.rect(
                x(sim.units.x[i] * T) - scale * 0.35f,
                y(sim.units.y[i] * T) - scale * 0.35f,
                scale * 0.7f,
                scale * 0.7f,
            )
        }
        for (o in sim.ores) {
            assets.tint(if (o.rich) RICH else FLUX)
            assets.disc(x(o.x * T), y(o.y * T), scale * 0.8f)
        }
        for (s in sim.ships) {
            if (!sim.seated(s.seat) || !s.alive) continue
            assets.tint(if (s.seat == SimConfig.RIVAL_SEAT) TEAM[1] else 0xFFFFFF)
            assets.disc(x(s.x * T), y(s.y * T), scale * 1.1f)
        }
        val l = x(view.worldX(0f).coerceIn(0f, map.width.toFloat()))
        val r = x(view.worldX(view.screenWidth).coerceIn(0f, map.width.toFloat()))
        val t = y(view.worldY(0f).coerceIn(0f, map.height.toFloat()))
        val b = y(view.worldY(view.screenHeight).coerceIn(0f, map.height.toFloat()))
        assets.tint(0xFFFFFF, 0.6f)
        assets.line(l, t, r, t, 1.5f)
        assets.line(l, b, r, b, 1.5f)
        assets.rect(l, b, 1.5f, t - b)
        assets.rect(r, b, 1.5f, t - b)
    }

    // ---- The ground picture -------------------------------------------------------------------------------

    // Painted once for this map by a shader (see Terrain) into a texture, on the first frame. Null with
    // [terrainFailed] set if this phone will not compile the shader: the ground is then flat.
    private var terrain: FrameBuffer? = null
    private var terrainRegion: TextureRegion? = null
    private var terrainFailed = false
    private val saved = Matrix4()

    /** The ground picture, made now if need be. Call between the batch's begin and end. */
    private fun terrain(): TextureRegion? {
        terrainRegion?.let { return it }
        if (terrainFailed) return null
        val before = System.nanoTime()
        val shader = ShaderProgram(Terrain.VERTEX, Terrain.FRAGMENT)
        if (!shader.isCompiled) {
            Gdx.app.error(TAG, "terrain shader: ${shader.log}")
            shader.dispose()
            terrainFailed = true
            return null
        }
        val samples = Terrain.SAMPLES_PER_TILE
        val pixmap = Pixmap(map.width * samples, map.height * samples, Pixmap.Format.RGBA8888)
        val bytes = pixmap.pixels
        for (d in Terrain.distances(map)) bytes.putInt(d)
        bytes.flip()
        val distances = Texture(pixmap)
        distances.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear)
        pixmap.dispose()

        val width = map.width * Terrain.PIXELS_PER_TILE
        val height = map.height * Terrain.PIXELS_PER_TILE
        val target = FrameBuffer(Pixmap.Format.RGB888, width, height, false)
        val batch = assets.batch
        saved.set(batch.projectionMatrix)
        batch.end()
        target.begin()
        batch.projectionMatrix = Matrix4().setToOrtho2D(0f, 0f, width.toFloat(), height.toFloat())
        batch.shader = shader
        batch.begin()
        batch.setColor(1f, 1f, 1f, 1f)
        shader.setUniformf("u_tiles", map.width.toFloat(), map.height.toFloat())
        shader.setUniformf("u_seed", sim.mission.number.toFloat())
        batch.draw(distances, 0f, 0f, width.toFloat(), height.toFloat())
        batch.end()
        batch.shader = null
        target.end()
        batch.projectionMatrix = saved
        batch.begin()
        distances.dispose()
        shader.dispose()

        target.colorBufferTexture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear)
        // A picture drawn into a frame buffer comes out upside down.
        val region = TextureRegion(target.colorBufferTexture).also { it.flip(false, true) }
        terrain = target
        terrainRegion = region
        Gdx.app.log(TAG, "terrain: ground painted in ${(System.nanoTime() - before) / 1_000_000} ms")
        return region
    }

    /** Move the existing GPU image from the outgoing screen. Never share disposal responsibility. */
    internal fun reuseTerrain(previous: WorldRenderer) {
        if (previous.map !== map || previous.sim.mission.number != sim.mission.number || terrain != null) return
        val image = previous.terrain ?: return
        val region = previous.terrainRegion ?: return
        previous.terrain = null
        previous.terrainRegion = null
        terrain = image
        terrainRegion = region
        Gdx.app.log("Siegeweave", "Reused terrain for map ${sim.mission.number}")
    }

    /** Frees the ground picture; it is made again when next needed. */
    fun dispose() {
        terrain?.dispose()
        terrain = null
        terrainRegion = null
    }

    companion object {
        const val TAG = "Siegeweave"
        val TEAM: IntArray = intArrayOf(0x2F9BFF, 0xFF8A1F)
        const val FLUX = 0x5CF2C2
        const val RICH = 0xC58BFF
        const val BAD = 0xFF4A4A
        private const val T = MatchRunner.TILE
        private const val DEGREES = 57.29578f
        private const val HEADINGS = 4096
        private const val MAX_ROUTE = 512
        private const val UNIT_SIZE = 0.86f
        private const val SHIP_SIZE = 1.5f
        private const val FALL_TILES = 5f
        private const val BAR_HP = 60_000
    }
}
