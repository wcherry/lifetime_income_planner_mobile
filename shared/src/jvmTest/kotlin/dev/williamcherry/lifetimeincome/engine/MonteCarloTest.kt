package dev.williamcherry.lifetimeincome.engine

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals

class MonteCarloTest {
    @Serializable
    data class Block(val numSimulations: Int, val volatility: Double, val expected: MonteCarloResult)

    @Serializable
    data class MC(val inputs: FixtureInputs, val monteCarlo: Block)

    /** Same seed, same draws as the Mac app (values printed by the Swift SeededGenerator). */
    @Test fun generatorMatchesSwift() {
        val g = SeededGenerator(20_261_003uL)
        val swift = listOf(-1.0648908745088292, 0.3569573016293129, -0.3391706819338986, 0.40876975261854975, -0.5501476105645129)
        for (expected in swift) assertEquals(expected, g.nextGaussian(), 1e-15)
    }

    /** The random streams differ from Rust's, so compare summary statistics (ParityTests.swift). */
    @Test fun matchesRustStatistically() = runBlocking {
        val fixture = Fixtures.snake.decodeFromString(MC.serializer(), Fixtures.text("monte_carlo.json"))
        val expected = fixture.monteCarlo.expected
        val actual = MonteCarlo.run(fixture.inputs.inputs(), fixture.monteCarlo.numSimulations,
                                    fixture.monteCarlo.volatility, 20_261_003uL)
        assertEquals(expected.percentileBands.map { it.year }, actual.percentileBands.map { it.year })
        check(abs(actual.successRate - expected.successRate) < 0.04) { "success ${actual.successRate} vs ${expected.successRate}" }
        for (i in listOf(3, 8)) {
            val a = actual.percentileBands[i]
            val e = expected.percentileBands[i]
            for ((av, ev) in listOf(a.p10 to e.p10, a.p50 to e.p50, a.p90 to e.p90)) {
                check(abs(av - ev) <= 0.06 * abs(ev) + 1) { "year ${a.year}: $av vs $ev" }
            }
        }
    }
}
