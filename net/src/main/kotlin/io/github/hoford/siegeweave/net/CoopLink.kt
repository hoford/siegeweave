package io.github.hoford.siegeweave.net

import io.github.hoford.siegeweave.sim.Simulation
import java.io.IOException

/** What this build is, for the handshake. */
data class LocalIdentity(
    val appVersion: String,
    val contentHash: String,
    val playerName: String,
)

/**
 * The conversation between the two phones around the lockstep session: handshake, lobby, start, pause, map
 * pings, latency, and coming back after a dropped link.
 *
 * The app finds the other phone (Bluetooth or TCP) and hands the [Transport] to [attach]; from then on it
 * calls [service] every frame and reads the state here. Not thread safe: use from one thread.
 */
class CoopLink(
    val host: Boolean,
    private val identity: LocalIdentity,
    private val nanoTime: () -> Long = System::nanoTime,
    private val log: (String) -> Unit = {},
) {
    enum class Stage {
        /** No link yet, or the link dropped before the lobby. */
        WAITING,

        /** Linked; checking that both phones run the same build and content. */
        HANDSHAKE,
        LOBBY,
        MATCH,

        /** Over: [closeReason] says why. */
        CLOSED,
    }

    val seat: Int = if (host) LockstepSession.HOST_SEAT else LockstepSession.JOINER_SEAT

    var stage: Stage = Stage.WAITING
        private set

    /** One of the [Protocol] `BYE_` codes once [stage] is [Stage.CLOSED]. */
    var closeReason: Int = Protocol.BYE_LEFT
        private set

    private var transport: Transport? = null

    /** True while there is a working link. During a match, false means "reconnecting". */
    val linked: Boolean get() = helloDone && transport?.open == true

    var remoteName: String = ""
        private set

    /** This phone's lobby choices and the other's (null until it has sent them). */
    var localLobby: Message.Lobby = Message.Lobby(1, "normal", false)
        private set
    var remoteLobby: Message.Lobby? = null
        private set

    /** The match being played, from [Stage.MATCH] on. */
    var session: LockstepSession? = null
        private set
    var match: Message.Start? = null
        private set

    /** Joiner: a match the app has not started yet. Take it with [takeStart]. */
    private var newStart: Message.Start? = null

    /** Host: the joiner is back and needs the match and a snapshot. Answer with [resumeJoiner]. */
    var resumeWanted: Boolean = false
        private set

    /** The match's shared pause: either player can set or clear it. */
    var paused: Boolean = false
        private set
    private val sketches = ArrayDeque<Message.Sketch>()

    fun sketch(point: Message.Sketch) {
        if (stage == Stage.LOBBY && point.mission == localLobby.mission) send(point)
    }

    fun takeSketch(): Message.Sketch? = sketches.removeFirstOrNull()

    private val marks = ArrayList<Message.Mark>()

    /** Round trip of the last ping in milliseconds, or -1 before the first answer. */
    var rttMillis: Int = -1
        private set
    private var rttSumMillis = 0L

    /** How many pings have been answered, and their mean round trip. */
    var rttSamples: Int = 0
        private set
    val rttMeanMillis: Int get() = if (rttSamples == 0) -1 else (rttSumMillis / rttSamples).toInt()
    var rttWorstMillis: Int = -1
        private set

    private var pingId = 0
    private var pingSentAt = 0L
    private var pingOpen = false
    private var lastPingAt = 0L
    private var lastHeardAt = 0L
    private var attachedAt = 0L
    private var lastReport = nanoTime()
    private var sent = 0
    private var received = 0
    private var sentBytes = 0L
    private var receivedBytes = 0L
    private var peakQueue = 0
    private var lastReportedSamples = 0

    /** Last full sampling window. Byte counts include the four-byte application frame prefix. */
    var txRate = 0
        private set
    var rxRate = 0
        private set
    var txBytesPerSecond = 0
        private set
    var rxBytesPerSecond = 0
        private set
    var queuePeak = 0
        private set

    // ---- Link ---------------------------------------------------------------------------------------------

    /** Starts (or, mid-match, restarts) the conversation over a fresh [link]. */
    fun attach(link: Transport) {
        if (stage == Stage.CLOSED || transport?.open == true) {
            link.close()
            return
        }
        session?.linkUp = false
        if (!host) session?.freshSnapshot = true
        transport = link
        attachedAt = nanoTime()
        // Ignore time spent in Android permission prompts and the room chooser.
        if (stage == Stage.WAITING) lastReport = attachedAt
        pingOpen = false
        lastHeardAt = nanoTime()
        lastPingAt = lastHeardAt
        helloDone = false
        if (stage == Stage.WAITING) stage = Stage.HANDSHAKE
        send(Message.Hello(Protocol.VERSION, identity.appVersion, identity.contentHash, identity.playerName))
    }

    private var helloDone = false

    private fun send(message: Message) {
        if (!helloDone && message !is Message.Hello && message !is Message.Bye) return
        val wire = transport?.takeIf { it.open } ?: return
        val frame = Protocol.encode(message)
        wire.send(frame)
        sent++
        sentBytes += frame.size + 4
        peakQueue = maxOf(peakQueue, wire.pending)
    }

    /** Leaves for good, telling the other phone why. */
    fun close(reason: Int = Protocol.BYE_LEFT) {
        if (stage == Stage.CLOSED) return
        send(Message.Bye(reason))
        finish(reason)
    }

    private fun finish(reason: Int) {
        stage = Stage.CLOSED
        closeReason = reason
        session?.linkUp = false
        // Leave the transport to drain the BYE; the app closes sockets when it drops the link.
    }

    /** Drops the transport without ending the conversation, as when the other phone goes out of range. */
    fun dropTransport() {
        transport?.close()
    }

    // ---- Every frame --------------------------------------------------------------------------------------

    /** Reads what has arrived, keeps the ping going and notices a dead link. */
    fun service() {
        val link = transport ?: return
        val now = nanoTime()
        var remaining = 128
        while (stage != Stage.CLOSED && remaining-- > 0) {
            val frame = link.poll() ?: break
            lastHeardAt = now
            received++
            receivedBytes += frame.size + 4
            val message =
                try {
                    Protocol.decode(frame)
                } catch (e: IOException) {
                    log("bad frame: ${e.message}")
                    close(Protocol.BYE_ERROR)
                    return
                }
            handle(message, now)
        }
        if (stage == Stage.CLOSED) return
        if (session?.broken == true) {
            close(Protocol.BYE_ERROR)
            return
        }
        if (link.open && !helloDone && now - attachedAt >= SILENCE_NANOS) {
            log("co-op handshake timed out")
            link.close()
        }
        if (link.open && helloDone) {
            if (now - lastPingAt >= PING_EVERY_NANOS) {
                lastPingAt = now
                if (!pingOpen) {
                    pingOpen = true
                    pingSentAt = now
                    send(Message.Ping(++pingId))
                }
            }
            if (now - lastHeardAt > SILENCE_NANOS) {
                log("nothing heard for ${SILENCE_NANOS / 1_000_000_000} s; dropping the link")
                link.close()
            }
        }
        session?.linkUp = linked && !resumeWanted
        if (now - lastReport >= PING_EVERY_NANOS) {
            val elapsed = (now - lastReport) / 1_000_000
            val sample = if (rttSamples > lastReportedSamples) rttMillis else -1
            log(
                "LinkStats ms=$elapsed tx=$sent rx=$received txBytes=$sentBytes rxBytes=$receivedBytes rtt=$sample queue=$peakQueue",
            )
            txRate = ((sent * 1000L + elapsed / 2) / elapsed).toInt()
            rxRate = ((received * 1000L + elapsed / 2) / elapsed).toInt()
            txBytesPerSecond = (sentBytes * 1000L / elapsed).toInt()
            rxBytesPerSecond = (receivedBytes * 1000L / elapsed).toInt()
            queuePeak = peakQueue
            lastReportedSamples = rttSamples
            lastReport = now
            sent = 0
            received = 0
            sentBytes = 0
            receivedBytes = 0
            peakQueue = 0
        }
        if (!link.open && stage != Stage.MATCH) {
            // Before a match there is nothing to come back to.
            if (stage == Stage.HANDSHAKE || stage == Stage.LOBBY) finish(Protocol.BYE_LEFT)
        }
    }

    private fun handle(
        message: Message,
        now: Long,
    ) {
        if (!helloDone) {
            if (message is Message.Hello) hello(message) else close(Protocol.BYE_ERROR)
            return
        }
        when (message) {
            is Message.Hello -> {
                close(Protocol.BYE_ERROR)
            }

            is Message.Lobby -> {
                remoteLobby = message
                if (!host) {
                    // The host's mission and difficulty are the ones that count.
                    localLobby = localLobby.copy(mission = message.mission, difficulty = message.difficulty)
                    if (stage == Stage.MATCH) leaveMatch()
                }
            }

            is Message.Start -> {
                if (host) close(Protocol.BYE_ERROR) else started(message)
            }

            is Message.Ping -> {
                send(Message.Pong(message.id))
            }

            is Message.Pong -> {
                if (pingOpen && message.id == pingId) {
                    pingOpen = false
                    rttMillis = ((now - pingSentAt) / 1_000_000).toInt()
                    rttSumMillis += rttMillis
                    rttSamples++
                    session?.observeRoundTrip(rttMillis)
                    if (rttMillis > rttWorstMillis) rttWorstMillis = rttMillis
                }
            }

            is Message.Sketch -> {
                if (stage == Stage.LOBBY && message.mission == localLobby.mission &&
                    sketches.size < 512
                ) {
                    sketches.addLast(message)
                }
            }

            is Message.Mark -> {
                marks += message
            }

            is Message.Emote -> {}

            is Message.Pause -> {
                paused = message.paused
            }

            is Message.Bye -> {
                finish(message.reason)
            }

            else -> {
                if (session?.receive(message) != true) log("unexpected ${message::class.simpleName} dropped")
            }
        }
    }

    private fun hello(other: Message.Hello) {
        val mismatch =
            when {
                other.protocol != Protocol.VERSION -> Protocol.BYE_PROTOCOL_MISMATCH
                other.appVersion != identity.appVersion -> Protocol.BYE_APP_MISMATCH
                other.contentHash != identity.contentHash -> Protocol.BYE_CONTENT_MISMATCH
                else -> -1
            }
        if (mismatch >= 0) {
            log("refusing peer: mismatch code $mismatch")
            close(mismatch)
            return
        }
        log("co-op handshake ms=${(lastHeardAt - attachedAt) / 1_000_000}")
        helloDone = true
        remoteName = other.playerName
        when (stage) {
            Stage.HANDSHAKE, Stage.LOBBY -> {
                stage = Stage.LOBBY
                send(localLobby)
            }

            Stage.MATCH -> {
                // Back after a dropped link. The host answers with the match and a snapshot.
                if (host) resumeWanted = true
            }

            else -> {}
        }
    }

    // ---- Lobby and match ----------------------------------------------------------------------------------

    /** Sets this phone's lobby choices and tells the other phone if they changed. */
    fun setLobby(choice: Message.Lobby) {
        if (choice == localLobby) return
        localLobby = choice
        if (stage == Stage.LOBBY) send(choice)
    }

    val bothReady: Boolean get() = stage == Stage.LOBBY && localLobby.ready && remoteLobby?.ready == true

    /** Host: starts the match both players are ready for. */
    fun start(seed: Long): Message.Start {
        check(host && bothReady) { "start needs the host and two ready players" }
        val start =
            Message.Start(seed, localLobby.mission, localLobby.difficulty, resume = false)
        send(start)
        begin(start)
        return start
    }

    private fun begin(start: Message.Start) {
        match = start
        session = LockstepSession(seat, ::send, log)
        paused = false
        sketches.clear()
        marks.clear()
        stage = Stage.MATCH
    }

    private fun started(start: Message.Start) {
        val current = match
        if (start.resume && stage == Stage.MATCH && current != null && current.seed == start.seed) {
            // Same match, still running here: the snapshot that follows refreshes it in place.
            session?.freshSnapshot = true
            return
        }
        begin(start)
        session?.freshSnapshot = start.resume
        newStart = start
    }

    /** Joiner: the match to set up, once. The app builds the simulation and plays it through [session]. */
    fun takeStart(): Message.Start? = newStart.also { newStart = null }

    /** Host: sends the returning joiner the match and its state. */
    fun resumeJoiner(sim: Simulation) {
        val current = match ?: return
        val running = session ?: return
        resumeWanted = false
        send(current.copy(resume = true))
        send(running.snapshot(sim))
        send(Message.Pause(paused))
        running.linkUp = linked
    }

    /** Back to the lobby after a match, with nobody ready. The host's call brings the joiner along. */
    fun leaveMatch() {
        if (stage != Stage.MATCH) return
        session = null
        match = null
        newStart = null
        resumeWanted = false
        paused = false
        localLobby = localLobby.copy(ready = false)
        remoteLobby = remoteLobby?.copy(ready = false)
        stage = Stage.LOBBY
        if (host) send(localLobby)
    }

    fun setPaused(value: Boolean) {
        if (value == paused) return
        paused = value
        send(Message.Pause(value))
    }

    /** Pings the map at a fixed-point position on the other phone. */
    fun mark(
        x: Int,
        y: Int,
    ) = send(Message.Mark(x, y))

    /** The other player's next map ping, or null. */
    fun takeMark(): Message.Mark? = if (marks.isEmpty()) null else marks.removeAt(0)

    private companion object {
        const val PING_EVERY_NANOS = 1_000_000_000L

        /** A link that says nothing for this long is treated as dead. Pings keep a live one talking. */
        const val SILENCE_NANOS = 6_000_000_000L
    }
}
