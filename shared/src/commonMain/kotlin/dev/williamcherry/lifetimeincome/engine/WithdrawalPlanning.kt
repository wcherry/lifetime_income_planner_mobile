package dev.williamcherry.lifetimeincome.engine

// Withdrawal sequencing, Roth-conversion sizing and bracket filling: the
// per-year planning steps of the projection (Projection/WithdrawalPlanning.swift).

/** A settled per-year withdrawal plan. */
internal class WithdrawalPlan {
    /** (account index, amount) pairs to apply, in drawdown order. */
    val takes = mutableListOf<Pair<Int, Double>>()
    var taxDeferred = 0.0
    /** Portion of [taxDeferred] owing the early-withdrawal penalty. */
    var penalizedTaxDeferred = 0.0
    var capitalGains = 0.0
    var shortfall = 0.0
}

/** The year's tax position before spending-driven withdrawals. */
internal data class BaselineIncome(val year: Int, val seniors: Int, val qualifiedDividends: Double, val ssBenefits: Double)

internal object WithdrawalPlanning {
    /** A buffer below an IRMAA threshold so a conversion lands strictly under it. */
    const val IRMAA_AWARE_CONVERSION_BUFFER = 1.0
    /** A buffer below the ACA cutoff so MAGI lands strictly under it. */
    const val ACA_AWARE_CONVERSION_BUFFER = 1.0
    /** Most re-solves while searching for the largest conversion under the ACA cutoff. */
    const val ACA_AWARE_MAX_ATTEMPTS = 8
    const val ACA_AWARE_TOLERANCE = 1.0

    fun baselineTax(inp: ProjectionInputs, baseline: BaselineIncome, ordinaryIncome: Double): TaxResult =
        TaxEngine.compute(
            TaxInput(
                year = baseline.year,
                filingStatus = inp.profile.filingStatus,
                inflationRate = inp.assumptions.inflationRate,
                seniors65Plus = baseline.seniors,
                ordinaryIncome = ordinaryIncome,
                qualifiedDividends = baseline.qualifiedDividends,
                longTermCapitalGains = 0.0,
                socialSecurityBenefits = baseline.ssBenefits,
                state = inp.profile.state,
                earlyWithdrawalPenalty = 0.0,
            ),
            inp.taxTables,
        )

    fun gainFraction(balance: Double, basis: Double): Double =
        if (balance > 0) mn(mx((balance - basis) / balance, 0.0), 1.0) else 0.0

    fun optimizedPriority(category: AccountCategory, swap: Boolean): Int = when (category) {
        AccountCategory.Taxable -> if (swap) 1 else 0
        AccountCategory.TaxDeferred -> if (swap) 0 else 1
        AccountCategory.TaxFree -> 2
        AccountCategory.Other -> 3
    }

    /** This year's tax-optimized order, and which tier goes first. */
    fun optimizedWithdrawalOrder(
        inp: ProjectionInputs, baseline: BaselineIncome, ordinaryIncome: Double,
        balances: List<Double>, basis: List<Double>,
    ): Pair<List<Int>, WithdrawalOrder> {
        val accounts = inp.accounts
        val base = baselineTax(inp, baseline, ordinaryIncome)
        val ordinaryTaxable = mx(base.taxableIncome - baseline.qualifiedDividends, 0.0)
        val cgMarginal = inp.taxTables.capitalGainsMarginalRate(
            inp.profile.filingStatus, baseline.year, inp.assumptions.inflationRate, ordinaryTaxable)
        val taxable = accounts.indices.filter { accounts[it].category == AccountCategory.Taxable }
        val taxableBalance = taxable.map { balances[it] }.sumLeft()
        val taxableBasis = taxable.map { basis[it] }.sumLeft()
        val taxDeferredBalance = accounts.indices.filter { accounts[it].category == AccountCategory.TaxDeferred }
            .map { balances[it] }.sumLeft()
        val taxableMarginalCost = cgMarginal * gainFraction(taxableBalance, taxableBasis)
        val swap = taxableBalance > 0 && taxDeferredBalance > 0 && taxableMarginalCost > base.marginalRate

        val order = accounts.indices
            .filter { ProjectionEngine.categoryPriority(accounts[it].category) != null }
            .stableSorted { x, y ->
                val byPriority = compareInts(optimizedPriority(accounts[x].category, swap),
                                             optimizedPriority(accounts[y].category, swap))
                if (byPriority != 0) return@stableSorted byPriority
                val secondary = if (accounts[x].category == AccountCategory.Taxable &&
                    accounts[y].category == AccountCategory.Taxable
                ) {
                    compareDoubles(gainFraction(balances[x], basis[x]), gainFraction(balances[y], basis[y]))
                } else {
                    compareDoubles(balances[y], balances[x])
                }
                if (secondary != 0) secondary else compareInts(x, y)
            }
        return order to if (swap) WithdrawalOrder.TaxDeferredFirst else WithdrawalOrder.TaxableFirst
    }

    fun inConversionWindow(a: PlanAssumptions, year: Int): Boolean =
        (a.rothConversionStartYear?.let { year >= it } ?: true) && (a.rothConversionEndYear?.let { year <= it } ?: true)

    fun deferredAvailable(inp: ProjectionInputs, balances: List<Double>, order: List<Int>): Double =
        order.filter { inp.accounts[it].category == AccountCategory.TaxDeferred }.map { balances[it] }.sumLeft()

    /** Fixed-ceiling conversion: AGI up to ceiling + standard deduction. */
    fun planRothConversion(
        inp: ProjectionInputs, baseline: BaselineIncome, ordinaryIncome: Double,
        balances: List<Double>, order: List<Int>, rothDest: Int?,
    ): Double {
        val a = inp.assumptions
        if (a.rothConversionCeiling <= 0 || rothDest == null || !inConversionWindow(a, baseline.year)) return 0.0
        val available = deferredAvailable(inp, balances, order)
        if (available <= 0) return 0.0
        val base = baselineTax(inp, baseline, ordinaryIncome)
        val targetAgi = a.rothConversionCeiling + base.standardDeduction
        return mn(mx(targetAgi - base.adjustedGrossIncome, 0.0), available)
    }

    /** IRMAA-aware conversion: just under the next IRMAA tier two years out. */
    fun planIrmaaAwareRothConversion(
        inp: ProjectionInputs, baseline: BaselineIncome, ordinaryIncome: Double,
        filingGroup: IrmaaFilingGroup, balances: List<Double>, order: List<Int>, rothDest: Int?,
    ): Double {
        val a = inp.assumptions
        if (rothDest == null || !inConversionWindow(a, baseline.year)) return 0.0
        val available = deferredAvailable(inp, balances, order)
        if (available <= 0) return 0.0
        val base = baselineTax(inp, baseline, ordinaryIncome)
        val baselineMagi = ProjectionEngine.magi(base, baseline.ssBenefits)
        val threshold = inp.irmaaTables.nextThreshold(filingGroup, baseline.year + 2, a.inflationRate, baselineMagi)
        val irmaaRoom = if (threshold != null) {
            val untaxedSS = baseline.ssBenefits - base.taxableSocialSecurity
            val targetAgi = threshold - IRMAA_AWARE_CONVERSION_BUFFER - untaxedSS
            mx(targetAgi - base.adjustedGrossIncome, 0.0)
        } else {
            Double.POSITIVE_INFINITY
        }
        val room = if (a.rothConversionCeiling > 0) {
            mn(irmaaRoom, mx(a.rothConversionCeiling + base.standardDeduction - base.adjustedGrossIncome, 0.0))
        } else {
            irmaaRoom
        }
        return mn(room, available)
    }

    /** ACA-aware conversion: the room under the ACA cutoff, or the flat ceiling without one. */
    fun planAcaAwareRothConversion(
        inp: ProjectionInputs, baseline: BaselineIncome, ordinaryIncome: Double,
        cutoffMagi: Double?, balances: List<Double>, order: List<Int>, rothDest: Int?,
    ): Double {
        val a = inp.assumptions
        if (rothDest == null || !inConversionWindow(a, baseline.year)) return 0.0
        val available = deferredAvailable(inp, balances, order)
        if (available <= 0) return 0.0
        val base = baselineTax(inp, baseline, ordinaryIncome)
        val ceilingRoom = if (a.rothConversionCeiling > 0) {
            mx(a.rothConversionCeiling + base.standardDeduction - base.adjustedGrossIncome, 0.0)
        } else {
            null
        }
        val room = if (cutoffMagi != null) {
            val untaxedSS = baseline.ssBenefits - base.taxableSocialSecurity
            val targetAgi = cutoffMagi - ACA_AWARE_CONVERSION_BUFFER - untaxedSS
            val acaRoom = mx(targetAgi - base.adjustedGrossIncome, 0.0)
            if (ceilingRoom != null) mn(acaRoom, ceilingRoom) else acaRoom
        } else {
            ceilingRoom ?: return 0.0
        }
        return mn(room, available)
    }

    /** Maximize-income voluntary withdrawal: fill ordinary income to the top of [targetBracket]. */
    fun planBracketFillWithdrawal(
        inp: ProjectionInputs, baseline: BaselineIncome, ordinaryIncome: Double,
        balances: List<Double>, targetBracket: Int?, hasReinvestDestination: Boolean,
    ): Double {
        if (targetBracket == null || !hasReinvestDestination) return 0.0
        val accounts = inp.accounts
        val available = accounts.indices.filter { accounts[it].category == AccountCategory.TaxDeferred }
            .map { balances[it] }.sumLeft()
        if (available <= 0) return 0.0
        val base = baselineTax(inp, baseline, ordinaryIncome)
        val ordinaryTaxable = mx(base.taxableIncome - baseline.qualifiedDividends, 0.0)
        val ceiling = inp.taxTables.ordinaryBracketTop(inp.profile.filingStatus, baseline.year,
                                                       inp.assumptions.inflationRate, targetBracket)
            ?: Double.POSITIVE_INFINITY
        return mn(mx(ceiling - ordinaryTaxable, 0.0), available)
    }

    /**
     * Raise [need] in drawdown [order] without mutating anything, then top up tax-deferred draws to
     * [rmdFloor]. Taxable draws realize gains in proportion to each account's embedded gain.
     */
    fun planWithdrawals(
        need: Double, rmdFloor: Double, balances: List<Double>, basis: List<Double>,
        order: List<Int>, accounts: List<Account>, penalized: List<Boolean>,
    ): WithdrawalPlan {
        val plan = WithdrawalPlan()
        val raised = DoubleArray(balances.size)
        var remaining = mx(need, 0.0)
        for (idx in order) {
            if (remaining <= 0) break
            val take = mn(balances[idx], remaining)
            if (take <= 0) continue
            remaining -= take
            raised[idx] += take
            if (accounts[idx].category == AccountCategory.TaxDeferred) {
                plan.taxDeferred += take
                if (penalized[idx]) plan.penalizedTaxDeferred += take
            }
        }
        plan.shortfall = mx(remaining, 0.0)

        if (rmdFloor > plan.taxDeferred) {
            var extra = rmdFloor - plan.taxDeferred
            for (idx in order) {
                if (extra <= 0) break
                if (accounts[idx].category != AccountCategory.TaxDeferred) continue
                val take = mn(balances[idx] - raised[idx], extra)
                if (take <= 0) continue
                raised[idx] += take
                plan.taxDeferred += take
                if (penalized[idx]) plan.penalizedTaxDeferred += take
                extra -= take
            }
        }

        for (idx in order) {
            if (raised[idx] <= 0) continue
            plan.takes += idx to raised[idx]
            if (accounts[idx].category == AccountCategory.Taxable) {
                plan.capitalGains += raised[idx] * gainFraction(balances[idx], basis[idx])
            }
        }
        return plan
    }
}
