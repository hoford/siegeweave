package io.github.hoford.siegeweave.headless

import io.github.hoford.siegeweave.ai.Commander
import io.github.hoford.siegeweave.content.ContentLoader
import io.github.hoford.siegeweave.sim.MatchSetup
import io.github.hoford.siegeweave.sim.SimConfig
import io.github.hoford.siegeweave.sim.Simulation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BalanceTest {
    private val content = ContentLoader.load()

    @Test
    fun rivalWaitsBeforeIssuingOrders() {
        val mission = content.mission(1)
        for (skill in content.difficulties) {
            val sim = Simulation(MatchSetup(content.catalog, mission, skill, 1, 1))
            val rival = Commander(SimConfig.RIVAL_SEAT, skill, mission.rival)
            assertTrue(skill.startTicks > 0)
            repeat(skill.startTicks) {
                assertTrue(rival.decide(sim).isEmpty())
                sim.step()
            }
            assertTrue(
                (1..SimConfig.TICK_HZ).any {
                    val commands = rival.decide(sim)
                    sim.step(commands)
                    commands.isNotEmpty()
                },
            )
        }
    }

    @Test
    fun campaignScalesOnlyRivalFundsForTeamSizeAndDifficulty() {
        for (mission in content.missions) {
            for (players in 1..2) {
                var previous = 0
                for (skill in content.difficulties) {
                    val sim = Simulation(MatchSetup(content.catalog, mission, skill, 1, players))
                    val scale =
                        if (players == 1) {
                            skill.incomeMilli * mission.rival.income / 1000
                        } else {
                            skill.coopIncomeMilli * mission.rival.coopIncome / 1000
                        }
                    val start = mission.startingFlux * scale / 1000
                    assertTrue(start > previous)
                    previous = start
                    assertEquals(mission.startingFlux, sim.flux(SimConfig.ALLIES))
                    assertEquals(start, sim.flux(SimConfig.RIVALS))
                    repeat(10 * SimConfig.TICK_HZ) { sim.step() }
                    val income = sim.rules.incomeMilli
                    assertEquals(mission.startingFlux + income / 100, sim.flux(SimConfig.ALLIES))
                    assertEquals(start + income * scale / 1000 / 100, sim.flux(SimConfig.RIVALS))
                }
            }
        }
    }

    @Test
    fun pacedMatchesReplayWithTheSameSeed() {
        fun replay() = play(content, 7, "hard", 2, 42, maxTicks = 1800, paced = true)
        val first = replay()
        assertTrue(first.sim.stats[SimConfig.ALLIES].built > 0)
        assertEquals(first.hash, replay().hash)
    }
}
