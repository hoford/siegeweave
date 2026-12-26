package io.github.hoford.siegeweave.sim

/** What a structure does. */
enum class StructureKind { BARRIER, TURRET, SLOW, FABRICATOR, REFINERY }

/** What a weapon can hit, as bits of [StructureTier.targets]. */
object Targets {
    const val GROUND: Int = 1
    const val AIR: Int = 2
    const val SHIP: Int = 4
    const val STRUCTURE: Int = 8
}

/**
 * One level of a structure. Distances are fixed point ([Fx]), hit points and damage are thousandths, times are
 * ticks, and "milli" values are thousandths of one.
 */
class StructureTier(
    /** Name of the level's speciality, shown on its upgrade button. */
    val name: String,
    /** Flux to build it (level 1) or to upgrade to it. */
    val cost: Int,
    val hp: Int,
    /** Hit points regained a second. */
    val regen: Int,
    /** Weapon range, slow field radius or refinery intake radius. */
    val range: Int,
    val damage: Int,
    val cooldownTicks: Int,
    /** Radius of area damage round the target, or 0 for a single target. */
    val splash: Int,
    val targets: Int,
    /** Speed left to enemies in a slow field. */
    val slowMilli: Int,
    /** How fast a fabricator works. */
    val productionMilli: Int,
    /** What a refinery pays out on a deposit. */
    val yieldMilli: Int,
)

class StructureDef(
    val id: String,
    val name: String,
    val kind: StructureKind,
    /** Levels 1 to 3. */
    val tiers: List<StructureTier>,
)

/** What sets a unit apart besides its numbers. */
enum class UnitSpecial {
    NONE,

    /** Takes the shortest way and smashes the structures in it. */
    BREACH,

    /** Every so often jams the enemy structures near it. */
    JAM,

    /** Cuts the damage taken by allies near it. */
    SHIELD,
}

class UnitDef(
    val id: String,
    val name: String,
    val hp: Int,
    /** Fixed-point distance a tick. */
    val speed: Int,
    val air: Boolean,
    val productionTicks: Int,
    /** Damage to the core it reaches. */
    val impact: Int,
    val special: UnitSpecial,
    val specialRange: Int,
    /** Breach: damage a blow. Shield: share of damage let through, in thousandths. */
    val specialPower: Int,
    val specialCooldownTicks: Int,
    /** Jam: how long a structure stays out. */
    val specialTicks: Int,
)

/** Numbers that belong to no single structure or unit. */
class RulesDef(
    val coreHp: Int,
    val startingFlux: Int,
    /** Passive income, in thousandths of a Flux a second. */
    val incomeMilli: Int,
    val refundMilli: Int,
    val shipHp: Int,
    val shipSpeed: Int,
    val shipLoadedSpeed: Int,
    val shipRespawnTicks: Int,
    /** Hit points a second, anywhere and near the ship's own core. */
    val shipRegen: Int,
    val shipCoreRegen: Int,
    val buildRadius: Int,
    val tetherRadius: Int,
    /** No building this close to a rival core's centre. */
    val coreKeepOut: Int,
    val oreValue: Int,
    val richMilli: Int,
    val oreFallTicks: Int,
    val refineTicks: Int,
    val refineryQueue: Int,
    val reserveCap: Int,
    /** Units a team may have on the field, deployed or still leaving the core. */
    val activeCap: Int,
    /** Ticks between units at each of the core's exits. */
    val spawnTicks: Int,
    /** Every this many ticks minerals pay and fabricators work [surgeMilli] more, so no defence holds for ever. */
    val surgeTicks: Int,
    val surgeMilli: Int,
    /** From this tick on both cores lose [overloadDrain] thousandths of HP a tick, so every match ends. */
    val overloadTicks: Int,
    val overloadDrain: Int,
    /** Extra cost of a step through an enemy structure, to a unit that can smash it. */
    val breachCost: Int,
)

class Catalog(
    val structures: List<StructureDef>,
    val units: List<UnitDef>,
    val rules: RulesDef,
) {
    fun structure(id: String): Int = structures.indexOfFirst { it.id == id }

    fun unit(id: String): Int = units.indexOfFirst { it.id == id }
}

/** Rival economy, pilot timing and tactical limits. Combat rules are shared by both teams. */
class DifficultyDef(
    val id: String,
    val name: String,
    /** Ticks between the rival's decisions. */
    val decisionTicks: Int,
    /** The rival's passive income and starting Flux, as a share of the players'. */
    val incomeMilli: Int,
    /** The same against two players. */
    val coopIncomeMilli: Int,
    /** Reserve strength (seconds of production) the rival wants before its first attack. */
    val attackStrength: Int,
    /** How many structures it will keep. */
    val maxStructures: Int,
    /** Whether it weighs how far a tower would lengthen the players' route. */
    val plansMazes: Boolean,
    /** How often the rival corrects course and checks build range. */
    val steerTicks: Int = 4,
    /** Opening delay before the rival pilot begins issuing orders. */
    val startTicks: Int = 0,
)

/** A structure that stands when the match starts. */
class StartStructure(
    val type: Int,
    val team: Int,
    val x: Int,
    val y: Int,
    /** 0 to 2. */
    val tier: Int,
    /** What a fabricator starts on, or -1. */
    val product: Int,
)

/** How the AI plays a mission, as weights in thousandths. */
class RivalProfile(
    val name: String,
    val economy: Int,
    val defense: Int,
    val attack: Int,
    /** Scales what the difficulty gives the rival, so early missions can be gentler. Thousandths. */
    val income: Int = 1000,
    /** Two ships can exploit some ore layouts more than others. */
    val coopIncome: Int = income,
)

class MissionDef(
    val number: Int,
    val name: String,
    /** What the mission teaches, in a line or two. */
    val briefing: List<String>,
    val map: BattleMap,
    /** By catalog index: what may be built and made here. */
    val structures: BooleanArray,
    val units: BooleanArray,
    val startingFlux: Int,
    val oreEveryTicks: Int,
    /** Minerals lying unclaimed at once. */
    val oreCap: Int,
    val start: List<StartStructure>,
    val rival: RivalProfile,
)

/** Everything needed to start a match. The same setup and commands always give the same match. */
class MatchSetup(
    val catalog: Catalog,
    val mission: MissionDef,
    val difficulty: DifficultyDef,
    val seed: Long,
    /** 1 for solo, 2 for co-op. */
    val players: Int,
)
