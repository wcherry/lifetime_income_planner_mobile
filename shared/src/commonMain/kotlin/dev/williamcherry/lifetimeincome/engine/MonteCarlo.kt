package dev.williamcherry.lifetimeincome.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

// Monte Carlo simulation (Simulation/MonteCarlo.swift): re-runs the projection
// with a randomized market-wide return shock each year. The generator is the
// same xoshiro256** as the Mac app, so a seed gives the same shocks there and here.

@Serializable
data class MonteCarloYearBand(val year: Int, val p10: Double, val p25: Double, val p50: Double, val p75: Double, val p90: Double)

@Serializable
data class MonteCarloSpending(
    val bands: List<MonteCarloYearBand>,
    /** Share of trials in which flexible spending fell below plan in some year. */
    val shareWithCuts: Double,
    val medianLowestMultiplier: Double,
    val p10LowestMultiplier: Double,
)

@Serializable
data class MonteCarloResult(
    val numSimulations: Int,
    val volatility: Double,
    /** Share of trials that never ran out of money (0..1). */
    val successRate: Double,
    val medianEndingBalance: Double,
    val bestCaseEndingBalance: Double,
    val worstCaseEndingBalance: Double,
    val percentileBands: List<MonteCarloYearBand>,
    val spending: MonteCarloSpending? = null,
)

object MonteCarlo {
    const val DEFAULT_VOLATILITY = 12.0
    val simulationRange = 100..20_000
    val volatilityRange = 0.0..60.0

    private class Trial(
        val depleted: Boolean,
        val endingBalance: Double,
        val yearBalances: List<Double>,
        val yearSpending: List<Double>,
        val lowestMultiplier: Double,
    )

    /**
     * Run [simulations] trials, each perturbing every account's return by a per-year Normal(0, volatility)
     * shock. Trials run in parallel; the shocks are drawn up front, so the result depends only on the seed.
     */
    suspend fun run(inputs: ProjectionInputs, simulations: Int, volatility: Double, seed: ULong? = null): MonteCarloResult {
        val baseline = ProjectionEngine.run(inputs, emptyList())
        val years = baseline.annual.map { it.year }
        val horizon = maxOf(years.size, 1)
        val n = maxOf(simulations, 1)
        val sigma = mx(volatility, 0.0)

        val rng = SeededGenerator(seed ?: kotlin.random.Random.nextLong().toULong())
        val shocks = List(n) { List(horizon) { rng.nextGaussian() * sigma } }

        val chunk = maxOf(n / 64, 1)
        val trials: List<Trial> = coroutineScope {
            (0 until n step chunk).map { start ->
                async(Dispatchers.Default) {
                    (start until minOf(start + chunk, n)).map { i ->
                        val result = ProjectionEngine.run(inputs, shocks[i])
                        Trial(
                            depleted = result.summary.depletionYear != null,
                            endingBalance = result.summary.projectedEndingBalance,
                            yearBalances = result.annual.take(horizon).map { it.endingBalance },
                            yearSpending = result.annual.take(horizon).map { it.spending },
                            lowestMultiplier = result.annual.mapNotNull { it.spendingAdjustment?.multiplier }
                                .reduceOrNull { x, y -> if (y < x) y else x } ?: 1.0,
                        )
                    }
                }
            }.awaitAll().flatten()
        }

        fun band(year: Int, values: List<Double>) = MonteCarloYearBand(
            year, percentile(values, 10.0), percentile(values, 25.0), percentile(values, 50.0),
            percentile(values, 75.0), percentile(values, 90.0))

        val successes = trials.count { !it.depleted }
        val finalBalances = trials.map { it.endingBalance }.sorted()
        val bands = years.mapIndexed { i, year -> band(year, trials.mapNotNull { it.yearBalances.getOrNull(i) }.sorted()) }

        val spending = if (inputs.spendingPolicy.isActive) {
            val lowest = trials.map { it.lowestMultiplier }.sorted()
            MonteCarloSpending(
                bands = years.mapIndexed { i, year -> band(year, trials.mapNotNull { it.yearSpending.getOrNull(i) }.sorted()) },
                shareWithCuts = lowest.count { it < 1 - 1e-9 }.toDouble() / n,
                medianLowestMultiplier = percentile(lowest, 50.0),
                p10LowestMultiplier = percentile(lowest, 10.0),
            )
        } else {
            null
        }

        return MonteCarloResult(
            numSimulations = simulations,
            volatility = volatility,
            successRate = successes.toDouble() / n,
            medianEndingBalance = percentile(finalBalances, 50.0),
            bestCaseEndingBalance = finalBalances.lastOrNull() ?: 0.0,
            worstCaseEndingBalance = finalBalances.firstOrNull() ?: 0.0,
            percentileBands = bands,
            spending = spending,
        )
    }

    /** Linear-interpolated percentile of a sorted list (p in 0..100). */
    fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = (p / 100) * (sorted.size.toDouble() - 1)
        val lo = kotlin.math.floor(idx).toInt()
        val hi = minOf(kotlin.math.ceil(idx).toInt(), sorted.size - 1)
        if (lo == hi) return sorted[lo]
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (idx - lo.toDouble())
    }
}

/** xoshiro256** seeded through SplitMix64, bit for bit the Mac app's SeededGenerator. */
class SeededGenerator(seed: ULong) {
    private var s0: ULong
    private var s1: ULong
    private var s2: ULong
    private var s3: ULong

    init {
        var x = seed
        fun splitMix(): ULong {
            x += 0x9E3779B97F4A7C15uL
            var z = x
            z = (z xor (z shr 30)) * 0xBF58476D1CE4E5B9uL
            z = (z xor (z shr 27)) * 0x94D049BB133111EBuL
            return z xor (z shr 31)
        }
        s0 = splitMix(); s1 = splitMix(); s2 = splitMix(); s3 = splitMix()
    }

    private fun rotl(x: ULong, k: Int): ULong = (x shl k) or (x shr (64 - k))

    fun next(): ULong {
        val result = rotl(s1 * 5uL, 7) * 9uL
        val t = s1 shl 17
        s2 = s2 xor s0
        s3 = s3 xor s1
        s1 = s1 xor s2
        s0 = s0 xor s3
        s2 = s2 xor t
        s3 = rotl(s3, 45)
        return result
    }

    /** Swift's `Double.random(in: 0..<1, using:)`: the low 53 bits times 2^-53. */
    fun nextUnit(): Double = (next() and ((1uL shl 53) - 1uL)).toDouble() * (Math_ulpOfOne / 2)

    /** A standard normal draw (Box–Muller). */
    fun nextGaussian(): Double {
        val u1 = 1 - nextUnit()
        val u2 = nextUnit()
        return sqrt(-2 * ln(u1)) * cos(2 * PI * u2)
    }

    private companion object {
        const val Math_ulpOfOne = 2.220446049250313E-16
    }
}
