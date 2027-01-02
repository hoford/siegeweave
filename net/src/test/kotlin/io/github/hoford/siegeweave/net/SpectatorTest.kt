package io.github.hoford.siegeweave.net

import io.github.hoford.siegeweave.content.ContentLoader
import io.github.hoford.siegeweave.sim.*
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals

class SpectatorTest {
    private fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + 5000000000L
        while (!condition()) {
            check(System.nanoTime() < end) { "Spectator timeout" }
            Thread.sleep(1)
        }
    }

    @Test
    fun threeLateViewersStayInSyncWithoutPlayerSeats() {
        val content = ContentLoader.load()
        val identity = LocalIdentity("test", content.hash, "host")
        val address = InetAddress.getLoopbackAddress()
        val setup = MatchSetup(content.catalog, content.mission(16), content.difficulty("normal"), 123L, 3)
        val sim = Simulation(setup)
        repeat(300) { sim.step() }
        SpectatorHost(address, identity) { it == address }.use { host ->
            val endpoint = InetSocketAddress(address, host.port)
            fun connect(): Pair<SpectatorFeed, AtomicReference<Simulation>> {
                val feed = SpectatorFeed()
                val state = AtomicReference<Simulation>()
                thread(isDaemon = true) {
                    runCatching {
                        feed.receive(endpoint, identity) { start, snapshot ->
                            check(start.seed == setup.seed && snapshot.epoch == 3)
                            state.set(Simulation(setup).apply { load(snapshot.state) })
                        }
                    }.getOrDefault(Unit)
                }
                return feed to state
            }
            val viewers = List(3) { connect() }
            await {
                host.admit(sim)
                viewers.all { it.second.get() != null }
            }
            val fourth = connect()
            await { fourth.first.disconnected }
            assertEquals(null, fourth.second.get())
            host.paused = true
            await { viewers.all { it.first.paused } }
            host.paused = false
            var ns = 0L
            var bytes = 0L
            repeat(900) { i ->
                val commands = listOf(0, 1, 2, 3).map { Move(it, i % 101, -it * 12) }
                val tick = sim.tick
                sim.step(commands)
                bytes += 4 + Protocol.encode(Message.Cmd(tick, commands)).size
                val before = System.nanoTime()
                host.publish(tick, commands)
                ns += System.nanoTime() - before
                for ((feed, state) in viewers) {
                    await { feed.ready(tick) }
                    state.get().step(feed.take(tick))
                }
            }
            println("3 viewers, bytes/s = ${bytes * 3 / 30}, publish ns/tick = ${ns / 900}")
            viewers.forEach { (feed, state) ->
                assertEquals(false, feed.paused)
                assertEquals(sim.stateHash(), state.get().stateHash())
                feed.close()
            }
        }
    }
}
