package io.github.hoford.siegeweave.net

import io.github.hoford.siegeweave.ai.Commander
import io.github.hoford.siegeweave.content.ContentLoader
import io.github.hoford.siegeweave.sim.MatchSetup
import io.github.hoford.siegeweave.sim.Move
import io.github.hoford.siegeweave.sim.RivalProfile
import io.github.hoford.siegeweave.sim.SimConfig
import io.github.hoford.siegeweave.sim.Simulation
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoopTest {
    private val content = ContentLoader.load()
    private val logs = ArrayList<String>()

    /** One phone: its link, and once a match starts its simulation and a bot playing its seat. */
    private inner class Phone(
        host: Boolean,
        hash: String = content.hash,
        version: String = "1.0",
    ) {
        val name = if (host) "host" else "joiner"
        val link =
            CoopLink(host, LocalIdentity(version, hash, name), log = { synchronized(logs) { logs += "$name: $it" } })
        var sim: Simulation? = null
        val bot = Commander(link.seat, content.difficulty("normal"), RivalProfile("Stand-in", 1000, 1000, 1000))
        var playing = true

        /** The rival; only the host has one. */
        var rival: Commander? = null

        fun begin(start: Message.Start) {
            val mission = content.mission(start.mission)
            val difficulty = content.difficulty(start.difficulty)
            sim = Simulation(MatchSetup(content.catalog, mission, difficulty, start.seed, 2))
            if (link.host) rival = Commander(SimConfig.RIVAL_SEAT, difficulty, mission.rival)
        }

        /** One frame: read the link, start a match that arrived, and step at most [maxTicks] ticks. */
        fun frame(maxTicks: Int = 1): Int {
            link.service()
            link.takeStart()?.let(::begin)
            val s = sim ?: return 0
            val session = link.session ?: return 0
            if (link.resumeWanted) link.resumeJoiner(s)
            session.service(s)
            var stepped = 0
            while (stepped < maxTicks && !s.finished && session.ready(s.tick)) {
                rival?.decide(s)?.forEach { session.submit(s.tick, it) }
                if (playing) bot.decide(s).forEach { session.submit(s.tick, it) }
                s.step(session.take(s.tick))
                session.stepped(s)
                stepped++
            }
            return stepped
        }
    }

    private fun lobbyTogether(
        host: Phone,
        joiner: Phone,
        mission: Int = 1,
        difficulty: String = "normal",
    ) {
        repeat(4) {
            host.frame()
            joiner.frame()
        }
        assertEquals(CoopLink.Stage.LOBBY, host.link.stage)
        assertEquals(CoopLink.Stage.LOBBY, joiner.link.stage)
        host.link.setLobby(Message.Lobby(mission, difficulty, true))
        joiner.link.setLobby(joiner.link.localLobby.copy(ready = true))
        repeat(2) {
            host.frame()
            joiner.frame()
        }
        assertTrue(host.link.bothReady)
        host.begin(host.link.start(seed = 11))
        joiner.frame()
        assertNotNull(joiner.sim)
    }

    private fun linked(): Pair<Phone, Phone> {
        val (a, b) = PipeTransport.pair()
        val host = Phone(true)
        val joiner = Phone(false)
        host.link.attach(a)
        joiner.link.attach(b)
        return Pair(host, joiner)
    }

    // ---- Handshake and lobby ------------------------------------------------------------------------------

    @Test
    fun matchingBuildsReachTheLobbyAndShareTheHostsChoices() {
        val (host, joiner) = linked()
        repeat(3) {
            host.frame()
            joiner.frame()
        }
        assertEquals("joiner", host.link.remoteName)
        assertEquals("host", joiner.link.remoteName)
        host.link.setLobby(Message.Lobby(3, "hard", false))
        repeat(2) {
            host.frame()
            joiner.frame()
        }
        assertEquals(3, joiner.link.localLobby.mission)
        assertEquals("hard", joiner.link.localLobby.difficulty)
        assertFalse(host.link.bothReady)
    }

    @Test
    fun readyRoomSharesSketchesOnlyForThisMission() {
        val (host, guest) = linked()
        repeat(3) {
            host.frame()
            guest.frame()
        }
        val dot = Message.Sketch(1, 123, 400, true)
        host.link.sketch(dot)
        host.link.sketch(dot.copy(mission = 2))
        guest.link.sketch(dot.copy(x = -1))
        repeat(2) {
            host.frame()
            guest.frame()
        }
        assertEquals(dot, guest.link.takeSketch())
        assertEquals(null, guest.link.takeSketch())
        assertEquals(dot.copy(x = -1), host.link.takeSketch())
        assertFalse(host.link.bothReady)
    }

    @Test
    fun differentContentRefusesToStart() {
        val (a, b) = PipeTransport.pair()
        val host = Phone(true)
        val joiner = Phone(false, hash = "something else")
        host.link.attach(a)
        joiner.link.attach(b)
        repeat(3) {
            host.frame()
            joiner.frame()
        }
        assertEquals(CoopLink.Stage.CLOSED, host.link.stage)
        assertEquals(CoopLink.Stage.CLOSED, joiner.link.stage)
        assertEquals(Protocol.BYE_CONTENT_MISMATCH, host.link.closeReason)
        assertEquals(Protocol.BYE_CONTENT_MISMATCH, joiner.link.closeReason)
    }

    @Test
    fun differentAppVersionRefusesToStart() {
        val (a, b) = PipeTransport.pair()
        val host = Phone(true, version = "1.0")
        val joiner = Phone(false, version = "1.1")
        host.link.attach(a)
        joiner.link.attach(b)
        repeat(3) {
            host.frame()
            joiner.frame()
        }
        assertEquals(Protocol.BYE_APP_MISMATCH, joiner.link.closeReason)
    }

    // ---- Lockstep -----------------------------------------------------------------------------------------

    @Test
    fun twoPhonesPlayAFullMatchInStep() {
        val (host, joiner) = linked()
        lobbyTogether(host, joiner, mission = 2)
        var frames = 0
        while (!(host.sim!!.finished && joiner.sim!!.finished)) {
            // Uneven frame pacing, as on two real phones.
            host.frame(if (frames % 7 == 0) 3 else 1)
            joiner.frame(if (frames % 5 == 0) 0 else 2)
            check(++frames < 200_000) { "the match never ended" }
        }
        val a = host.sim!!
        val b = joiner.sim!!
        assertEquals(a.tick, b.tick)
        assertEquals(a.stateHash(), b.stateHash())
        assertEquals(0, host.link.session!!.desyncs)
        assertEquals(0, joiner.link.session!!.desyncs)
        // Both sides built, and the joiner, which runs no AI, saw the rival do it.
        assertTrue(b.stats[SimConfig.ALLIES].built > 3 && b.stats[SimConfig.RIVALS].built > 3)
        assertNull(joiner.rival)
    }

    @Test
    fun aPhoneWaitsWhenTheOthersInputHasNotArrived() {
        val (host, joiner) = linked()
        lobbyTogether(host, joiner)
        // Only the host runs: it can use the command delay as slack, then must wait.
        repeat(50) { host.frame() }
        assertEquals(joiner.sim!!.tick + 3, host.sim!!.tick)
        assertFalse(host.link.session!!.ready(host.sim!!.tick))
        assertTrue(host.link.session!!.lead(host.sim!!.tick) < 0)
        repeat(20) {
            joiner.frame()
            host.frame()
        }
        assertTrue(host.sim!!.tick > 10)
    }

    @Test
    fun aCommandAppliesOnTheSameTickOnBothPhones() {
        val (host, joiner) = linked()
        host.playing = false
        joiner.playing = false
        lobbyTogether(host, joiner)
        repeat(10) {
            host.frame()
            joiner.frame()
        }
        val made = joiner.sim!!.tick
        val applyTick = joiner.link.session!!.submit(made, Move(1, Move.MAX, 0))
        assertEquals(made + 3, applyTick)
        while (host.sim!!.tick <= applyTick || joiner.sim!!.tick <= applyTick) {
            assertEquals(host.sim!!.tick > applyTick, (host.sim!!.ships[1].dx != 0), "host at ${host.sim!!.tick}")
            assertEquals(
                joiner.sim!!.tick > applyTick,
                (joiner.sim!!.ships[1].dx != 0),
                "joiner at ${joiner.sim!!.tick}",
            )
            host.frame()
            joiner.frame()
        }
    }

    @Test
    fun unacknowledgedInputSurvivesTwoDropsOnTheSameTick() {
        val (host, joiner) = linked()
        host.playing = false
        joiner.playing = false
        lobbyTogether(host, joiner)
        repeat(10) {
            host.frame()
            joiner.frame()
        }
        val tick = joiner.sim!!.tick
        val due = joiner.link.session!!.submit(tick, Move(1, Move.MAX, 0))
        assertEquals(1, joiner.frame())
        repeat(2) {
            // Drop before the host polls this input, including its first resend.
            host.link.dropTransport()
            val (a, b) = PipeTransport.pair()
            host.link.attach(a)
            joiner.link.attach(b)
            repeat(3) { assertEquals(0, joiner.frame()) }
            host.frame()
            joiner.frame()
        }
        repeat(12) {
            if (host.sim!!.tick <= due) host.frame()
            if (joiner.sim!!.tick <= due) joiner.frame()
        }
        assertEquals(due + 1, host.sim!!.tick)
        assertEquals(due + 1, joiner.sim!!.tick)
        assertTrue(host.sim!!.ships[1].dx != 0)
        assertTrue(joiner.sim!!.ships[1].dx != 0)
        assertEquals(host.sim!!.stateHash(), joiner.sim!!.stateHash())
        assertEquals(2, joiner.link.session!!.resyncs)
        assertEquals(0, host.link.session!!.desyncs)
    }

    @Test
    fun aDesyncIsRepairedByASnapshotFromTheHost() {
        val (host, joiner) = linked()
        lobbyTogether(host, joiner, mission = 2)
        repeat(400) {
            host.frame()
            joiner.frame()
        }
        // Corrupt the joiner: give the allies some Flux the host does not know about.
        val state = joiner.sim!!.save()
        val before = joiner.sim!!.flux(0)
        val at = state.indexOfFirst { it == before }
        state[at] = before + 1000
        joiner.sim!!.load(state)
        assertNotEquals(host.sim!!.flux(0), joiner.sim!!.flux(0))

        repeat(300) {
            host.frame()
            joiner.frame()
        }
        assertTrue(host.link.session!!.desyncs >= 1)
        assertEquals(1, joiner.link.session!!.resyncs)
        assertTrue(logs.any { "DESYNC" in it })

        // From here on they agree again, to the end of the match.
        val desyncsAfterRepair = host.link.session!!.desyncs
        var frames = 0
        while (!(host.sim!!.finished && joiner.sim!!.finished)) {
            host.frame(2)
            joiner.frame(2)
            check(++frames < 200_000)
        }
        assertEquals(host.sim!!.stateHash(), joiner.sim!!.stateHash())
        assertEquals(desyncsAfterRepair, host.link.session!!.desyncs)
    }

    @Test
    fun differentNetworkWindowsKeepCommandsInOrderWhenLatencyChanges() {
        val (host, joiner) = linked()
        lobbyTogether(host, joiner)
        repeat(1000) { frame ->
            if (frame % 25 == 0) {
                host.link.session!!.observeRoundTrip(if (frame < 350) 360 else 40)
                joiner.link.session!!.observeRoundTrip(if (frame in 250..500) 300 else 50)
            }
            host.frame()
            joiner.frame()
        }
        assertEquals(0, host.link.session!!.desyncs)
        assertEquals(0, joiner.link.session!!.desyncs)
        finishTogether(host, joiner)
    }

    @Test
    fun aJoinerThatLostTheLinkComesBackWithASnapshot() {
        val (host, joiner) = linked()
        lobbyTogether(host, joiner, mission = 2)
        repeat(300) {
            host.frame()
            joiner.frame()
        }
        host.link.dropTransport()
        repeat(5) {
            host.frame()
            joiner.frame()
        }
        assertFalse(host.link.linked)
        assertEquals(CoopLink.Stage.MATCH, host.link.stage)
        val stuckAt = host.sim!!.tick
        repeat(20) { host.frame() }
        assertEquals(stuckAt, host.sim!!.tick)

        // The same joiner reconnects with its match still on screen.
        val (a, b) = PipeTransport.pair()
        host.link.attach(a)
        joiner.link.attach(b)
        // HELLO can arrive several frames before the host sends the resume snapshot.
        val frozen = checkNotNull(joiner.sim).tick
        repeat(6) { joiner.frame() }
        assertEquals(frozen, checkNotNull(joiner.sim).tick)
        val sameSim = joiner.sim
        repeat(10) {
            host.frame()
            joiner.frame()
        }
        assertTrue(joiner.sim === sameSim)
        assertEquals(1, joiner.link.session!!.resyncs)
        finishTogether(host, joiner)
    }

    @Test
    fun aRestartedJoinerRejoinsTheRunningMatch() {
        val (host, joiner) = linked()
        lobbyTogether(host, joiner, mission = 2)
        repeat(500) {
            host.frame()
            joiner.frame()
        }
        host.link.dropTransport()
        repeat(3) { host.frame() }

        // A fresh app on the joiner's phone: no match, no session.
        val reborn = Phone(false)
        val (a, b) = PipeTransport.pair()
        host.link.attach(a)
        reborn.link.attach(b)
        repeat(10) {
            host.frame()
            reborn.frame()
        }
        assertEquals(CoopLink.Stage.MATCH, reborn.link.stage)
        assertNotNull(reborn.sim)
        assertEquals(host.sim!!.mission.number, reborn.sim!!.mission.number)
        finishTogether(host, reborn)
    }

    private fun finishTogether(
        host: Phone,
        joiner: Phone,
    ) {
        var frames = 0
        while (!(host.sim!!.finished && joiner.sim!!.finished)) {
            host.frame(2)
            joiner.frame(2)
            check(++frames < 200_000) { "the match never ended" }
        }
        assertEquals(host.sim!!.tick, joiner.sim!!.tick)
        assertEquals(host.sim!!.stateHash(), joiner.sim!!.stateHash())
        assertEquals(0, host.link.session!!.desyncs)
    }

    @Test
    fun pauseAndMapPingsReachTheOtherPhone() {
        val (host, joiner) = linked()
        lobbyTogether(host, joiner)
        joiner.link.setPaused(true)
        joiner.link.mark(70_000, 80_000)
        host.frame()
        assertTrue(host.link.paused)
        assertEquals(Message.Mark(70_000, 80_000), host.link.takeMark())
        assertNull(host.link.takeMark())
        host.link.setPaused(false)
        joiner.frame()
        assertFalse(joiner.link.paused)
    }

    @Test
    fun theHostTakesBothBackToTheLobbyAfterAMatch() {
        val (host, joiner) = linked()
        lobbyTogether(host, joiner)
        host.link.leaveMatch()
        joiner.frame()
        assertEquals(CoopLink.Stage.LOBBY, host.link.stage)
        assertEquals(CoopLink.Stage.LOBBY, joiner.link.stage)
        assertFalse(joiner.link.localLobby.ready)
        assertNull(joiner.link.session)
    }

    @Test
    fun leavingEndsTheOtherSide() {
        val (host, joiner) = linked()
        lobbyTogether(host, joiner)
        joiner.link.close()
        host.frame()
        assertEquals(CoopLink.Stage.CLOSED, host.link.stage)
        assertEquals(Protocol.BYE_LEFT, host.link.closeReason)
    }

    // ---- Over real sockets --------------------------------------------------------------------------------

    @Test
    fun aFullMatchOverTcpEndsWithMatchingHashesAndAMeasuredRoundTrip() {
        val server = Tcp.listen(0)
        val host = Phone(true)
        val joiner = Phone(false)
        val accepting = thread { host.link.attach(Tcp.accept(server)) }
        joiner.link.attach(Tcp.connect("127.0.0.1", server.localPort))
        accepting.join()
        server.close()

        fun both(frames: Int) =
            repeat(frames) {
                host.frame()
                joiner.frame()
                Thread.sleep(1)
            }
        both(50)
        host.link.setLobby(Message.Lobby(1, "normal", true))
        joiner.link.setLobby(joiner.link.localLobby.copy(ready = true))
        both(50)
        host.begin(host.link.start(seed = 5))

        // Each phone runs on its own thread, as fast as its input allows.
        val hostThread = thread { while (!host.sim!!.finished) if (host.frame(4) == 0) Thread.sleep(0, 200_000) }
        val joinerThread =
            thread {
                while (joiner.sim?.finished != true) if (joiner.frame(4) == 0) Thread.sleep(0, 200_000)
            }
        hostThread.join(120_000)
        joinerThread.join(120_000)
        assertTrue(host.sim!!.finished && joiner.sim!!.finished, "match did not finish in time")
        assertEquals(host.sim!!.tick, joiner.sim!!.tick)
        assertEquals(host.sim!!.stateHash(), joiner.sim!!.stateHash())
        assertEquals(0, host.link.session!!.desyncs)
        assertEquals(0, joiner.link.session!!.desyncs)
        assertEquals(0, host.link.session!!.resyncs)
    }
}
