package io.github.hoford.siegeweave.sim

/** One pilot's engineering craft. */
class Ship(
    val seat: Int,
) {
    val team: Int = SimConfig.teamOf(seat)
    var x: Int = 0
        internal set
    var y: Int = 0
        internal set

    /** Throttle, each way, up to [Move.MAX]. */
    var dx: Int = 0
        internal set
    var dy: Int = 0
        internal set
    var hp: Int = 0
        internal set

    /** Ticks until the ship is back, or 0 while it flies. */
    var respawnTicks: Int = 0
        internal set

    /** Id of the mineral in tow, or 0. */
    var cargo: Int = 0
        internal set
    val alive: Boolean get() = respawnTicks == 0

    internal fun sync(io: StateIo) {
        x = io.int(x)
        y = io.int(y)
        dx = io.int(dx)
        dy = io.int(dy)
        hp = io.int(hp)
        respawnTicks = io.int(respawnTicks)
        cargo = io.int(cargo)
    }
}

/** A mineral: falling, lying on the ground or in tow. */
class Ore(
    val id: Int,
) {
    var x: Int = 0
        internal set
    var y: Int = 0
        internal set

    /** Flux it is worth at a level 1 refinery. */
    var value: Int = 0
        internal set
    var rich: Boolean = false
        internal set

    /** Ticks until it lands. */
    var fallTicks: Int = 0
        internal set

    /** Seat of the ship towing it, or -1. */
    internal var pullTicks = 0

    var carrier: Int = -1
        internal set

    internal fun sync(io: StateIo) {
        x = io.int(x)
        y = io.int(y)
        value = io.int(value)
        rich = io.bool(rich)
        fallTicks = io.int(fallTicks)
        carrier = io.int(carrier)
        pullTicks = io.int(pullTicks)
    }
}

class Structure(
    val id: Int,
    val type: Int,
    val team: Int,
    val x: Int,
    val y: Int,
    val def: StructureDef,
) {
    /** 0 to 2. */
    var tier: Int = 0
        internal set
    var hp: Int = 0
        internal set
    var cooldown: Int = 0
        internal set

    /** Ticks left of being jammed. */
    var jamTicks: Int = 0
        internal set

    /** Flux paid for it so far, which sets the refund. */
    var invested: Int = 0
        internal set
    var kills: Int = 0
        internal set

    /** Fabricator: the unit type being made, or -1; and the work done on it, in thousandths of a tick. */
    var product: Int = -1
        internal set
    var progress: Int = 0
        internal set

    /** Refinery: minerals waiting, what each pays, and ticks until the first pays out. */
    var queued: Int = 0
        internal set
    internal val queue = IntArray(MAX_QUEUE)
    var refineTicks: Int = 0
        internal set
    val stats: StructureTier get() = def.tiers[tier]
    val centerX: Int get() = Fx.center(x)
    val centerY: Int get() = Fx.center(y)

    internal fun sync(io: StateIo) {
        tier = io.int(tier)
        hp = io.int(hp)
        cooldown = io.int(cooldown)
        jamTicks = io.int(jamTicks)
        invested = io.int(invested)
        kills = io.int(kills)
        product = io.int(product)
        progress = io.int(progress)
        queued = io.int(queued)
        io.ints(queue)
        refineTicks = io.int(refineTicks)
    }

    companion object {
        const val MAX_QUEUE: Int = 4
    }
}

/**
 * Every unit on the field, as parallel arrays: a thousand of them move each tick, so there are no objects and
 * nothing is allocated. Index order is stable except that a removed unit's slot goes to the last one.
 */
class UnitPool(
    val capacity: Int,
) {
    var count: Int = 0
        internal set
    val id = IntArray(capacity)
    val type = IntArray(capacity)
    val team = IntArray(capacity)
    val x = IntArray(capacity)
    val y = IntArray(capacity)
    val hp = IntArray(capacity)

    /** Ticks until a special is ready again. */
    val cooldown = IntArray(capacity)

    /** Position one tick ago, for drawing. Not part of the state. */
    val lastX = IntArray(capacity)
    val lastY = IntArray(capacity)

    internal fun add(
        id: Int,
        type: Int,
        team: Int,
        x: Int,
        y: Int,
        hp: Int,
    ) {
        val i = count++
        this.id[i] = id
        this.type[i] = type
        this.team[i] = team
        this.x[i] = x
        this.y[i] = y
        this.hp[i] = hp
        cooldown[i] = 0
        lastX[i] = x
        lastY[i] = y
    }

    internal fun remove(i: Int) {
        val last = --count
        id[i] = id[last]
        type[i] = type[last]
        team[i] = team[last]
        x[i] = x[last]
        y[i] = y[last]
        hp[i] = hp[last]
        cooldown[i] = cooldown[last]
        lastX[i] = lastX[last]
        lastY[i] = lastY[last]
    }

    internal fun sync(io: StateIo) {
        count = io.int(count)
        io.ints(id, count)
        io.ints(type, count)
        io.ints(team, count)
        io.ints(x, count)
        io.ints(y, count)
        io.ints(hp, count)
        io.ints(cooldown, count)
        if (io.loading) {
            x.copyInto(lastX)
            y.copyInto(lastY)
        }
    }
}

/** A team's running totals, for the results screen and for tuning. */
class TeamStats {
    var built: Int = 0
        internal set
    var structuresLost: Int = 0
        internal set
    var launched: Int = 0
        internal set
    var kills: Int = 0
        internal set
    var oreDelivered: Int = 0
        internal set
    var fluxMined: Int = 0
        internal set
    var shipsLost: Int = 0
        internal set

    internal fun sync(io: StateIo) {
        built = io.int(built)
        structuresLost = io.int(structuresLost)
        launched = io.int(launched)
        kills = io.int(kills)
        oreDelivered = io.int(oreDelivered)
        fluxMined = io.int(fluxMined)
        shipsLost = io.int(shipsLost)
    }
}
