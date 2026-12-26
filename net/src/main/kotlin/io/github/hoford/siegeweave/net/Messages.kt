package io.github.hoford.siegeweave.net

import io.github.hoford.siegeweave.sim.Build
import io.github.hoford.siegeweave.sim.Command
import io.github.hoford.siegeweave.sim.Deploy
import io.github.hoford.siegeweave.sim.Move
import io.github.hoford.siegeweave.sim.Recycle
import io.github.hoford.siegeweave.sim.SetProduction
import io.github.hoford.siegeweave.sim.SwitchBridges
import io.github.hoford.siegeweave.sim.Tether
import io.github.hoford.siegeweave.sim.Upgrade
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/** A command with the tick it applies on. */
data class TimedCommand(
    val applyTick: Int,
    val command: Command,
)

/**
 * Everything the two phones say to each other. One message is one frame: a type byte, then the fields.
 * Change [Protocol.VERSION] whenever an encoding here changes.
 */
sealed interface Message {
    /** First message each way. The versions and the content hash must match or the phones refuse to play. */
    data class Hello(
        val protocol: Int,
        val appVersion: String,
        val contentHash: String,
        val playerName: String,
    ) : Message

    /**
     * The sender's lobby choices. The host's [mission] and [difficulty] are the ones that count; each side owns
     * its [ready].
     */
    data class Lobby(
        val mission: Int,
        val difficulty: String,
        val ready: Boolean,
    ) : Message

    /** Host to joiner: start (or, with [resume], rejoin) a match. A [Snapshot] follows a resume. */
    data class Start(
        val seed: Long,
        val mission: Int,
        val difficulty: String,
        val resume: Boolean,
    ) : Message

    /** The sender's commands for [applyTick]; it has nothing more to say about that tick or any before it. */
    data class Cmd(
        val applyTick: Int,
        val commands: List<Command>,
    ) : Message

    /** The sender has no commands for [applyTick]. */
    data class TickDone(
        val applyTick: Int,
    ) : Message

    /** The sender's state hash on reaching [tick]. [epoch] counts resyncs, so stale hashes can be ignored. */
    data class Hash(
        val epoch: Int,
        val tick: Int,
        val hash: Long,
    ) : Message

    /**
     * Host to joiner: the whole simulation state before [tick], and every command the host holds for that tick
     * or later. [joinerThrough] and [hostThrough] are the last apply ticks each side's input is complete for.
     */
    class Snapshot(
        val epoch: Int,
        val tick: Int,
        val joinerThrough: Int,
        val hostThrough: Int,
        val state: IntArray,
        val schedule: List<TimedCommand>,
    ) : Message

    data class Ping(
        val id: Int,
    ) : Message

    data class Pong(
        val id: Int,
    ) : Message

    /** A lobby drawing sample in map coordinates, or a negative edit code. */
    data class Sketch(
        val mission: Int,
        val x: Int,
        val y: Int,
        val start: Boolean,
    ) : Message

    data class Mark(
        val x: Int,
        val y: Int,
    ) : Message

    data class Emote(
        val id: Int,
    ) : Message

    data class Pause(
        val paused: Boolean,
    ) : Message

    /** Leaving. [reason] is one of the [Protocol] `BYE_` codes. */
    data class Bye(
        val reason: Int,
    ) : Message
}

object Protocol {
    const val VERSION: Int = 2

    const val BYE_LEFT: Int = 0
    const val BYE_PROTOCOL_MISMATCH: Int = 1
    const val BYE_APP_MISMATCH: Int = 2
    const val BYE_CONTENT_MISMATCH: Int = 3
    const val BYE_ERROR: Int = 4

    private const val HELLO = 1
    private const val LOBBY = 2
    private const val START = 3
    private const val CMD = 4
    private const val TICK_DONE = 5
    private const val HASH = 6
    private const val SNAPSHOT = 7
    private const val PING = 8
    private const val PONG = 9
    private const val SKETCH = 14
    private const val MARK = 10
    private const val EMOTE = 11
    private const val PAUSE = 12
    private const val BYE = 13

    private const val C_MOVE = 1
    private const val C_BUILD = 2
    private const val C_UPGRADE = 3
    private const val C_RECYCLE = 4
    private const val C_TETHER = 5
    private const val C_PRODUCTION = 6
    private const val C_DEPLOY = 7
    private const val C_BRIDGES = 8

    private const val MAX_LIST = 4096
    private const val MAX_STATE = 1 shl 20

    fun encode(message: Message): ByteArray {
        val bytes = ByteArrayOutputStream(32)
        val out = DataOutputStream(bytes)
        when (message) {
            is Message.Hello -> {
                out.writeByte(HELLO)
                out.writeInt(message.protocol)
                out.writeUTF(message.appVersion)
                out.writeUTF(message.contentHash)
                out.writeUTF(message.playerName)
            }

            is Message.Lobby -> {
                out.writeByte(LOBBY)
                out.writeInt(message.mission)
                out.writeUTF(message.difficulty)
                out.writeBoolean(message.ready)
            }

            is Message.Start -> {
                out.writeByte(START)
                out.writeLong(message.seed)
                out.writeInt(message.mission)
                out.writeUTF(message.difficulty)
                out.writeBoolean(message.resume)
            }

            is Message.Cmd -> {
                out.writeByte(CMD)
                out.writeInt(message.applyTick)
                out.writeShort(message.commands.size)
                message.commands.forEach { writeCommand(out, it) }
            }

            is Message.TickDone -> {
                out.writeByte(TICK_DONE)
                out.writeInt(message.applyTick)
            }

            is Message.Hash -> {
                out.writeByte(HASH)
                out.writeInt(message.epoch)
                out.writeInt(message.tick)
                out.writeLong(message.hash)
            }

            is Message.Snapshot -> {
                out.writeByte(SNAPSHOT)
                out.writeInt(message.epoch)
                out.writeInt(message.tick)
                out.writeInt(message.joinerThrough)
                out.writeInt(message.hostThrough)
                // The state is mostly small numbers, so it deflates to a fraction of its size.
                val packed = DataOutputStream(DeflaterOutputStream(out))
                packed.writeInt(message.state.size)
                message.state.forEach(packed::writeInt)
                packed.writeInt(message.schedule.size)
                for (entry in message.schedule) {
                    packed.writeInt(entry.applyTick)
                    writeCommand(packed, entry.command)
                }
                packed.close()
            }

            is Message.Ping -> {
                out.writeByte(PING)
                out.writeInt(message.id)
            }

            is Message.Pong -> {
                out.writeByte(PONG)
                out.writeInt(message.id)
            }

            is Message.Sketch -> {
                out.writeByte(SKETCH)
                out.writeInt(message.mission)
                out.writeInt(message.x)
                out.writeInt(message.y)
                out.writeBoolean(message.start)
            }

            is Message.Mark -> {
                out.writeByte(MARK)
                out.writeInt(message.x)
                out.writeInt(message.y)
            }

            is Message.Emote -> {
                out.writeByte(EMOTE)
                out.writeInt(message.id)
            }

            is Message.Pause -> {
                out.writeByte(PAUSE)
                out.writeBoolean(message.paused)
            }

            is Message.Bye -> {
                out.writeByte(BYE)
                out.writeInt(message.reason)
            }
        }
        out.flush()
        return bytes.toByteArray()
    }

    /** Decodes one frame. Throws [IOException] if it is not a well-formed message. */
    fun decode(frame: ByteArray): Message {
        val source = ByteArrayInputStream(frame)
        val input = DataInputStream(source)
        val message =
            when (val type = input.readUnsignedByte()) {
                HELLO -> {
                    Message.Hello(input.readInt(), input.readUTF(), input.readUTF(), input.readUTF())
                }

                LOBBY -> {
                    Message.Lobby(input.readInt(), input.readUTF(), input.readBoolean())
                }

                START -> {
                    Message.Start(input.readLong(), input.readInt(), input.readUTF(), input.readBoolean())
                }

                CMD -> {
                    val tick = input.readInt()
                    Message.Cmd(tick, List(input.readUnsignedShort()) { readCommand(input) })
                }

                TICK_DONE -> {
                    Message.TickDone(input.readInt())
                }

                HASH -> {
                    Message.Hash(input.readInt(), input.readInt(), input.readLong())
                }

                SNAPSHOT -> {
                    val epoch = input.readInt()
                    val tick = input.readInt()
                    val joinerThrough = input.readInt()
                    val hostThrough = input.readInt()
                    val packed = DataInputStream(InflaterInputStream(input))
                    val state = IntArray(count(packed.readInt(), MAX_STATE)) { packed.readInt() }
                    val schedule =
                        List(count(packed.readInt(), MAX_LIST)) { TimedCommand(packed.readInt(), readCommand(packed)) }
                    return Message.Snapshot(epoch, tick, joinerThrough, hostThrough, state, schedule)
                }

                PING -> {
                    Message.Ping(input.readInt())
                }

                PONG -> {
                    Message.Pong(input.readInt())
                }

                SKETCH -> {
                    Message.Sketch(input.readInt(), input.readInt(), input.readInt(), input.readBoolean())
                }

                MARK -> {
                    Message.Mark(input.readInt(), input.readInt())
                }

                EMOTE -> {
                    Message.Emote(input.readInt())
                }

                PAUSE -> {
                    Message.Pause(input.readBoolean())
                }

                BYE -> {
                    Message.Bye(input.readInt())
                }

                else -> {
                    throw IOException("unknown message type $type")
                }
            }
        if (source.available() != 0) throw IOException("${source.available()} bytes left over in message")
        return message
    }

    private fun count(
        value: Int,
        max: Int,
    ): Int {
        if (value < 0 || value > max) throw IOException("bad count $value")
        return value
    }

    private fun writeCommand(
        out: DataOutputStream,
        command: Command,
    ) {
        out.writeByte(
            when (command) {
                is Move -> C_MOVE
                is Build -> C_BUILD
                is Upgrade -> C_UPGRADE
                is Recycle -> C_RECYCLE
                is Tether -> C_TETHER
                is SetProduction -> C_PRODUCTION
                is Deploy -> C_DEPLOY
                is SwitchBridges -> C_BRIDGES
            },
        )
        out.writeByte(command.player)
        when (command) {
            is Move -> {
                out.writeByte(command.dx)
                out.writeByte(command.dy)
            }

            is Build -> {
                out.writeByte(command.type)
                out.writeShort(command.x)
                out.writeShort(command.y)
            }

            is Upgrade -> {
                out.writeInt(command.id)
            }

            is Recycle -> {
                out.writeInt(command.id)
            }

            is SetProduction -> {
                out.writeInt(command.id)
                out.writeByte(command.unit)
            }

            is Deploy -> {
                out.writeByte(command.counts.size)
                command.counts.forEach(out::writeShort)
            }

            is Tether, is SwitchBridges -> {}
        }
    }

    private fun readCommand(input: DataInputStream): Command {
        val type = input.readUnsignedByte()
        val player = input.readUnsignedByte()
        return when (type) {
            C_MOVE -> Move(player, input.readByte().toInt(), input.readByte().toInt())
            C_BUILD -> Build(player, input.readUnsignedByte(), input.readShort().toInt(), input.readShort().toInt())
            C_UPGRADE -> Upgrade(player, input.readInt())
            C_RECYCLE -> Recycle(player, input.readInt())
            C_TETHER -> Tether(player)
            C_PRODUCTION -> SetProduction(player, input.readInt(), input.readUnsignedByte())
            C_DEPLOY -> Deploy(player, List(input.readUnsignedByte()) { input.readShort().toInt() })
            C_BRIDGES -> SwitchBridges(player)
            else -> throw IOException("unknown command type $type")
        }
    }
}
