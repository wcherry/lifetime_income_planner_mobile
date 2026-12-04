package dev.williamcherry.lifetimeincome.engine

import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.truncate

// Numeric helpers shared by every engine, ported from the Swift engine
// (Support/Numerics.swift). Each reproduces the exact floating-point behavior
// of the Rust original so results match the golden fixtures bit for bit.

/** Integer power by square-and-multiply, the evaluation order of Rust's `f64::powi`. */
fun powi(base: Double, exponent: Int): Double {
    var a = base
    var b = exponent
    val reciprocal = b < 0
    var r = 1.0
    while (true) {
        if (b and 1 != 0) r *= a
        b /= 2
        if (b == 0) break
        a *= a
    }
    return if (reciprocal) 1 / r else r
}

/** Round half away from zero (Swift's `rounded()`, Rust's `f64::round`). Exact: `x - truncate(x)` never rounds. */
fun roundHalfAway(x: Double): Double {
    if (x.isNaN() || x.isInfinite()) return x
    val t = truncate(x)
    return if (abs(x - t) >= 0.5) t + sign(x) else t
}

/** Round to cents, half away from zero. */
fun round2(value: Double): Double = roundHalfAway(value * 100) / 100

/** `(1 + rate/100)^years`; never inflates for a negative number of years. */
fun growthFactor(ratePct: Double, years: Int): Double = if (years <= 0) 1.0 else powi(1 + ratePct / 100, years)

/** Inflation factor relative to a table's base year; a year before it deflates. */
fun inflationFactor(baseYear: Int, year: Int, inflationRatePct: Double): Double {
    val n = year - baseYear
    return if (n == 0) 1.0 else powi(1 + inflationRatePct / 100, n)
}

fun compareDoubles(a: Double, b: Double): Int = if (a < b) -1 else if (a > b) 1 else 0

fun compareInts(a: Int, b: Int): Int = if (a < b) -1 else if (a > b) 1 else 0

/** Stable sort by a three-way comparator (Kotlin's sortedWith is stable). */
fun <T> List<T>.stableSorted(compare: (T, T) -> Int): List<T> = sortedWith { x, y -> compare(x, y) }

/** Left-to-right sum, the evaluation order of Rust's `Iterator::sum`. */
fun Iterable<Double>.sumLeft(): Double {
    var total = 0.0
    for (x in this) total += x
    return total
}

/** Swift's `max(x, y)`: `y >= x ? y : x` (Kotlin's maxOf treats -0.0 and NaN differently). */
fun mx(x: Double, y: Double): Double = if (y >= x) y else x

fun mx(x: Double, y: Double, z: Double): Double = mx(mx(x, y), z)

/** Swift's `min(x, y)`: `y < x ? y : x`. */
fun mn(x: Double, y: Double): Double = if (y < x) y else x

fun mn(x: Double, y: Double, z: Double): Double = mn(mn(x, y), z)
