package io.github.hoford.siegeweave.content

import io.github.hoford.siegeweave.sim.BattleMap
import io.github.hoford.siegeweave.sim.Catalog
import io.github.hoford.siegeweave.sim.DifficultyDef
import io.github.hoford.siegeweave.sim.Fx
import io.github.hoford.siegeweave.sim.MissionDef
import io.github.hoford.siegeweave.sim.Navigation
import io.github.hoford.siegeweave.sim.RivalProfile
import io.github.hoford.siegeweave.sim.RulesDef
import io.github.hoford.siegeweave.sim.SimConfig
import io.github.hoford.siegeweave.sim.StartStructure
import io.github.hoford.siegeweave.sim.Structure
import io.github.hoford.siegeweave.sim.StructureDef
import io.github.hoford.siegeweave.sim.StructureKind
import io.github.hoford.siegeweave.sim.StructureTier
import io.github.hoford.siegeweave.sim.Targets
import io.github.hoford.siegeweave.sim.Tile
import io.github.hoford.siegeweave.sim.UnitDef
import io.github.hoford.siegeweave.sim.UnitSpecial
import java.security.MessageDigest

/** Where content files come from. Paths are relative, such as `units.json` or `missions/mission_01.json`. */
fun interface ContentSource {
    /** The file's text, or null if there is no such file. */
    fun read(path: String): String?
}

/** The content packaged with the build (the `content/` folder of the classpath). */
object PackagedContent : ContentSource {
    override fun read(path: String): String? =
        PackagedContent::class.java.classLoader
            .getResourceAsStream("content/$path")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
}

/** All validated game data, in simulation units. */
class GameContent(
    val catalog: Catalog,
    /** In campaign order; `missions[0]` is mission 1. */
    val missions: List<MissionDef>,
    val difficulties: List<DifficultyDef>,
    /** SHA-256 of all content. Two phones must match on it before a co-op game starts. */
    val hash: String,
) {
    fun mission(number: Int): MissionDef =
        missions.getOrNull(number - 1) ?: throw IllegalArgumentException("there is no mission $number")

    fun difficulty(id: String): DifficultyDef =
        difficulties.firstOrNull { it.id == id } ?: throw IllegalArgumentException("there is no difficulty \"$id\"")
}

/**
 * Loads and validates every content file. Throws [ContentException] listing all problems, so a bad edit is
 * caught by the tests and never reaches a match.
 */
object ContentLoader {
    private const val MAX_MISSIONS = 32

    fun load(source: ContentSource = PackagedContent): GameContent = Loading(source).run()

    fun missionPath(number: Int): String = "missions/mission_%02d.json".format(number)

    private class Loading(
        val source: ContentSource,
    ) {
        val problems = ArrayList<String>()
        val digest: MessageDigest = MessageDigest.getInstance("SHA-256")

        fun run(): GameContent {
            val rules = open("rules.json")?.let(::rules)
            val structures =
                open("structures.json")
                    ?.let { f -> f.objects("structures").map(::structure).also { f.done() } }
                    .orEmpty()
            val units = open("units.json")?.let { f -> f.objects("units").map(::unit).also { f.done() } }.orEmpty()
            val difficulties =
                open("difficulty.json")
                    ?.let { f -> f.objects("difficulties").map(::difficulty).also { f.done() } }
                    .orEmpty()
            unique("structures.json", structures.map { it.id })
            unique("units.json", units.map { it.id })
            unique("difficulty.json", difficulties.map { it.id })
            fail()
            val catalog = Catalog(structures, units, rules!!)
            val missions = ArrayList<MissionDef>()
            for (n in 1..MAX_MISSIONS) {
                val file = open(missionPath(n), required = n == 1) ?: break
                mission(file, n, catalog)?.let { missions += it }
            }
            fail()
            return GameContent(catalog, missions, difficulties, digest.digest().joinToString("") { "%02x".format(it) })
        }

        fun fail() {
            if (problems.isNotEmpty()) throw ContentException(problems)
        }

        /** Parses [path], feeding its canonical form to the content hash. */
        fun open(
            path: String,
            required: Boolean = true,
        ): ObjReader? {
            val text = source.read(path)
            if (text == null) {
                if (required) problems += "$path: file is missing"
                return null
            }
            val json =
                try {
                    Json.parse(text)
                } catch (e: JsonParseException) {
                    problems += "$path: ${e.message}"
                    return null
                }
            if (json !is JsonObject) {
                problems += "$path: must hold a JSON object"
                return null
            }
            digest.update("$path\n${Json.canonical(json)}\n".toByteArray())
            return ObjReader(json, path, problems)
        }

        fun unique(
            path: String,
            ids: List<String>,
        ) {
            ids
                .groupBy { it }
                .filter { it.value.size > 1 }
                .keys
                .forEach { problems += "$path: \"$it\" is there twice" }
        }

        fun ObjReader.tiles(
            key: String,
            max: Int = 30,
            default: Int? = null,
        ): Int = Fx.ofMilli(milli(key, 0, max, default))

        fun ObjReader.ticks(
            key: String,
            default: Int? = null,
        ): Int = Fx.ticksOfMilli(milli(key, 0, 3600, default))

        fun rules(f: ObjReader): RulesDef {
            val ship = f.obj("ship") ?: ObjReader(JsonObject(emptyMap()), "rules.json.ship", problems)
            val ore = f.obj("ore") ?: ObjReader(JsonObject(emptyMap()), "rules.json.ore", problems)
            val surge = f.obj("surge") ?: ObjReader(JsonObject(emptyMap()), "rules.json.surge", problems)
            val overload = f.obj("overload") ?: ObjReader(JsonObject(emptyMap()), "rules.json.overload", problems)
            return RulesDef(
                coreHp = f.milli("coreHp", 1, 100_000),
                startingFlux = f.int("startingFlux", 0, 100_000),
                incomeMilli = f.milli("income", 0, 1000),
                refundMilli = f.milli("refund", 0, 1),
                shipHp = ship.milli("hp", 1, 10_000),
                shipSpeed = Fx.perTick(ship.milli("speed", 0, 30)),
                shipLoadedSpeed = Fx.perTick(ship.milli("loadedSpeed", 0, 30)),
                shipRespawnTicks = maxOf(1, ship.ticks("respawn")),
                shipRegen = ship.milli("regen", 0, 1000),
                shipCoreRegen = ship.milli("coreRegen", 0, 1000),
                buildRadius = ship.tiles("buildRadius"),
                tetherRadius = ship.tiles("tetherRadius"),
                coreKeepOut = f.tiles("coreKeepOut"),
                oreValue = ore.int("value", 1, 10_000),
                richMilli = ore.milli("rich", 1, 100),
                oreFallTicks = maxOf(1, ore.ticks("fall")),
                refineTicks = maxOf(1, ore.ticks("refine")),
                refineryQueue = ore.int("queue", 1, Structure.MAX_QUEUE),
                reserveCap = f.int("reserveCap", 1, 1000),
                activeCap = f.int("activeCap", 1, 1000),
                spawnTicks = f.ticks("spawnEvery"),
                surgeTicks = maxOf(1, surge.ticks("every")),
                surgeMilli = surge.milli("gain", 0, 10),
                overloadTicks = maxOf(1, overload.ticks("after")),
                overloadDrain = overload.milli("drain", 0, 1000) / SimConfig.TICK_HZ,
                breachCost = f.int("breachCost", 0, 50),
            ).also {
                ship.done()
                ore.done()
                surge.done()
                overload.done()
                f.done()
            }
        }

        fun structure(f: ObjReader): StructureDef {
            val kind = f.enum<StructureKind>("kind")
            val def =
                StructureDef(
                    f.string("id"),
                    f.string("name"),
                    kind,
                    f.objects("tiers").mapIndexed { i, t -> tier(t, kind, i) },
                )
            if (def.tiers.size != TIERS) f.problem("needs $TIERS tiers, not ${def.tiers.size}")
            f.done()
            return def
        }

        fun tier(
            f: ObjReader,
            kind: StructureKind,
            level: Int,
        ): StructureTier {
            val turret = kind == StructureKind.TURRET
            val reaches = turret || kind == StructureKind.SLOW || kind == StructureKind.REFINERY
            return StructureTier(
                name = if (level == 0) f.string("name", "") else f.string("name"),
                cost = f.int("cost", 0, 100_000),
                hp = f.milli("hp", 1, 100_000),
                regen = f.milli("regen", 0, 1000, 0),
                range = if (reaches) f.tiles("range") else 0,
                damage = if (turret) f.milli("damage", 0, 10_000) else 0,
                cooldownTicks = if (turret) maxOf(1, f.ticks("cooldown")) else 0,
                splash = if (turret) f.tiles("splash", default = 0) else 0,
                targets = if (turret) targets(f) else 0,
                slowMilli = if (kind == StructureKind.SLOW) f.milli("slow", 0, 1) else 1000,
                productionMilli = if (kind == StructureKind.FABRICATOR) f.milli("production", 0, 100) else 0,
                yieldMilli = if (kind == StructureKind.REFINERY) f.milli("yield", 0, 100) else 0,
            ).also { f.done() }
        }

        fun targets(f: ObjReader): Int {
            var mask = 0
            for (name in f.strings("targets")) {
                when (name) {
                    "ground" -> mask = mask or Targets.GROUND
                    "air" -> mask = mask or Targets.AIR
                    "ship" -> mask = mask or Targets.SHIP
                    "structure" -> mask = mask or Targets.STRUCTURE
                    else -> f.problem("unknown target \"$name\"")
                }
            }
            return mask
        }

        fun unit(f: ObjReader): UnitDef {
            val s = f.obj("special")
            val special = s?.enum<UnitSpecial>("type") ?: UnitSpecial.NONE
            return UnitDef(
                id = f.string("id"),
                name = f.string("name"),
                hp = f.milli("hp", 1, 100_000),
                speed = Fx.perTick(f.milli("speed", 0, 14)),
                air = f.bool("air", false),
                productionTicks = maxOf(1, f.ticks("production")),
                impact = f.milli("impact", 0, 100_000),
                special = special,
                specialRange = s?.tiles("range", default = 0) ?: 0,
                specialPower =
                    when (special) {
                        UnitSpecial.BREACH -> s!!.milli("damage", 0, 10_000)
                        UnitSpecial.SHIELD -> s!!.milli("through", 0, 1)
                        else -> 0
                    },
                specialCooldownTicks = s?.ticks("cooldown", 0) ?: 0,
                specialTicks = s?.ticks("duration", 0) ?: 0,
            ).also {
                s?.done()
                f.done()
            }
        }

        fun difficulty(f: ObjReader): DifficultyDef =
            DifficultyDef(
                id = f.string("id"),
                name = f.string("name"),
                decisionTicks = maxOf(1, f.ticks("decision")),
                incomeMilli = f.milli("income", 0, 10),
                coopIncomeMilli = f.milli("coopIncome", 0, 10),
                attackStrength = f.int("attackStrength", 1, 10_000),
                maxStructures = f.int("maxStructures", 1, 500),
                plansMazes = f.bool("plansMazes", true),
                steerTicks = f.int("steerTicks", 1, 30, 4),
                startTicks = f.ticks("startDelay", 0),
            ).also { f.done() }

        fun flags(
            f: ObjReader,
            key: String,
            ids: List<String>,
        ): BooleanArray {
            val out = BooleanArray(ids.size)
            for (id in f.strings(key)) {
                val i = ids.indexOf(id)
                if (i < 0) f.problem("\"$key\" names \"$id\", which does not exist") else out[i] = true
            }
            if (out.none { it }) f.problem("\"$key\" is empty")
            return out
        }

        fun mission(
            f: ObjReader,
            number: Int,
            catalog: Catalog,
        ): MissionDef? {
            if (f.int("number", 1, MAX_MISSIONS) != number) f.problem("\"number\" must be $number")
            val name = f.string("name")
            val briefing = f.strings("briefing")
            val structures = flags(f, "structures", catalog.structures.map { it.id })
            val units = flags(f, "units", catalog.units.map { it.id })
            val flux = f.int("startingFlux", 0, 100_000, catalog.rules.startingFlux)
            val ore = f.obj("ore")
            val every = ore?.ticks("every") ?: 0.also { f.problem("missing \"ore\"") }
            val cap = ore?.int("cap", 1, 50) ?: 0
            ore?.done()
            val r = f.obj("rival")
            val income = r?.milli("income", 0, 10, 1000) ?: 1000
            val rival =
                RivalProfile(
                    r?.string("name").orEmpty(),
                    r?.milli("economy", 0, 10) ?: 1000,
                    r?.milli("defense", 0, 10) ?: 1000,
                    r?.milli("attack", 0, 10) ?: 1000,
                    income,
                    r?.milli("coopIncome", 0, 10, income) ?: income,
                )
            if (r == null) f.problem("missing \"rival\"") else r.done()
            val start =
                f.objects("start", required = false).map { s ->
                    val type = catalog.structure(s.string("type"))
                    if (type < 0) s.problem("no such structure")
                    val side = s.string("team")
                    if (side != "ally" && side != "rival") s.problem("\"team\" must be ally or rival")
                    StartStructure(
                        maxOf(0, type),
                        if (side == "rival") SimConfig.RIVALS else SimConfig.ALLIES,
                        s.int("x", 0, 200),
                        s.int("y", 0, 200),
                        s.int("level", 1, TIERS, 1) - 1,
                        if (s.has("product")) catalog.unit(s.string("product")) else -1,
                    ).also { s.done() }
                }
            val grid = f.strings("grid")
            f.done()
            val map =
                try {
                    BattleMap.parse(grid)
                } catch (e: IllegalArgumentException) {
                    f.problem("\"grid\": ${e.message}")
                    return null
                }
            check(f, map, start, catalog)
            return MissionDef(
                number,
                name,
                briefing,
                map,
                structures,
                units,
                flux,
                maxOf(1, every),
                cap,
                start,
                rival,
            )
        }

        /** The map must be playable: ground routes, minerals in every third, and legal starting structures. */
        fun check(
            f: ObjReader,
            map: BattleMap,
            start: List<StartStructure>,
            catalog: Catalog,
        ) {
            for (zone in 0..2) if (map.oreZone.none { it == zone }) f.problem("no mineral site in zone $zone")
            for (team in 0 until SimConfig.TEAMS) if (map.ingress[team].size < 4) f.problem("core $team is hemmed in")
            val nav = Navigation(map, catalog.rules.breachCost)
            for (s in start) {
                if (!map.inside(s.x, s.y) || map.tile(s.x, s.y) != Tile.OPEN) {
                    f.problem("a starting structure at ${s.x},${s.y} is not on open ground")
                } else if (nav.occupied[map.cell(s.x, s.y)] != 0) {
                    f.problem("two starting structures at ${s.x},${s.y}")
                } else {
                    nav.occupied[map.cell(s.x, s.y)] = s.team + 1
                }
            }
            for (up in 0..if (map.hasBridges) 1 else 0) {
                nav.bridgeUp = up
                if (nav.routeLength(SimConfig.ALLIES) >= Navigation.UNREACHABLE) {
                    f.problem("no ground route between the cores with bridge group ${up + 1} up")
                }
            }
        }
    }

    private const val TIERS = 3
}
