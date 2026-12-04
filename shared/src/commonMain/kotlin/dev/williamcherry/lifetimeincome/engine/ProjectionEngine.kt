package dev.williamcherry.lifetimeincome.engine

import kotlin.math.abs

// Projection engine, ported line for line from Projection/ProjectionEngine.swift
// (itself a port of the Rust `projection.rs`). A year-by-year cash flow: income
// split into tax buckets, growth, Medicare and IRMAA, Roth conversions, and the
// withdrawals, tax and ACA subsidy solved together by a short fixed-point
// iteration each year. Pure.

/** IRC §72(t) additional tax on tax-deferred withdrawals before 59½. */
const val EARLY_WITHDRAWAL_PENALTY_RATE = 0.10

data class ProjectionInputs(
    val currentYear: Int,
    val profile: Profile,
    val accounts: List<Account> = emptyList(),
    val income: List<IncomeSource> = emptyList(),
    val spending: List<SpendingItem> = emptyList(),
    val lifeEvents: List<LifeEvent> = emptyList(),
    val assumptions: PlanAssumptions = PlanAssumptions.Default,
    /** True when the household hasn't saved its own assumptions. */
    val assumptionsAreDefault: Boolean = false,
    val taxTables: TaxTables = TaxTables.Default2025,
    val acaTables: AcaTables = AcaTables.Default2025,
    val irmaaTables: IrmaaTables = IrmaaTables.Default2025,
    val cash: CashPolicy = CashPolicy.Off,
    /** Operating/reserve roles set on cash accounts, by account id. */
    val cashDesignations: Map<String, CashDesignation> = emptyMap(),
    /** Income id to the account it's deposited to, other than operating cash. */
    val cashIncomeDeposits: Map<String, String> = emptyMap(),
    val spendingPolicy: SpendingPolicy = SpendingPolicy.Fixed,
) {
    /** The inputs with designated brokerage cash funds split out. */
    fun splittingCashFunds(): ProjectionInputs {
        val (accounts, designations) = accounts.splittingCashFunds(cashDesignations)
        return copy(accounts = accounts, cashDesignations = designations)
    }

    /** Use a whole reference-table set. */
    fun using(tables: ReferenceTableSet): ProjectionInputs =
        copy(taxTables = tables.taxTables, acaTables = tables.acaTables, irmaaTables = tables.irmaaTables)
}

object ProjectionEngine {
    /** Bracket-fill targets the maximize-income strategy searches; null behaves like tax-optimized. */
    private val maximizeIncomeBracketTargets: List<Int?> = listOf(null, 0, 1, 2, 3)

    fun run(inputs: ProjectionInputs): ProjectionResponse = dispatch(inputs, null)

    /** Run with per-year return shocks (percentage points) added to every account's return. */
    fun run(inputs: ProjectionInputs, returnShocks: List<Double>): ProjectionResponse = dispatch(inputs, returnShocks)

    private fun maximizeIncomeScore(s: ProjectionSummary): Double =
        if (s.depletionYear != null) -Double.MAX_VALUE else s.projectedEndingBalance

    internal fun dispatch(original: ProjectionInputs, returnShocks: List<Double>?): ProjectionResponse {
        val inputs = if (original.cash.isActive) original.splittingCashFunds() else original
        if (inputs.assumptions.withdrawalStrategy != WithdrawalStrategy.MaximizeIncome) {
            return runPass(inputs, returnShocks, null)
        }
        var best: ProjectionResponse? = null
        for (target in maximizeIncomeBracketTargets) {
            val candidate = runPass(inputs, returnShocks, target)
            val current = best
            if (current != null && maximizeIncomeScore(current.summary) > maximizeIncomeScore(candidate.summary)) continue
            best = candidate
        }
        return best!!
    }

    fun categoryPriority(category: AccountCategory): Int? = when (category) {
        AccountCategory.Taxable -> 0
        AccountCategory.TaxDeferred -> 1
        AccountCategory.TaxFree -> 2
        AccountCategory.Other -> null
    }

    private fun annualize(amount: Double, monthly: Boolean): Double = if (monthly) amount * 12 else amount

    /** Income received in a calendar year from one source. */
    fun incomeForYear(source: IncomeSource, year: Int, ssCola: Double): Double {
        val start = source.startDate.year
        val endsAfter = source.endDate?.let { it.year >= year } ?: true
        if (start > year || !endsAfter) return 0.0
        val base = annualize(source.amount, source.frequency == IncomeFrequency.Monthly)
        var rate = source.growthRate
        if (source.cola) rate += ssCola
        return base * growthFactor(rate, year - start) * activeFractionOfYear(source.startDate, source.endDate, year)
    }

    /** Share of a calendar year within start...end, by day within each month. */
    fun activeFractionOfYear(start: CalendarDate, end: CalendarDate?, year: Int): Double {
        var first = 0.0
        if (start.year == year) {
            val dim = CalendarDate.daysInMonth(year, start.month).toDouble()
            first = (start.month - 1).toDouble() + (start.day - 1).toDouble() / dim
        }
        var last = 12.0
        if (end != null && end.year == year) {
            val dim = CalendarDate.daysInMonth(year, end.month).toDouble()
            last = (end.month - 1).toDouble() + end.day.toDouble() / dim
        }
        return mx(0.0, mn(12.0, last) - first) / 12
    }

    /** Spending incurred in a calendar year for one item. */
    fun spendingForYear(item: SpendingItem, year: Int, currentYear: Int, inflation: Double, healthcareInflation: Double): Double {
        val active = if (item.frequency == SpendingFrequency.OneTime) {
            year == (item.startYear ?: currentYear)
        } else {
            (item.startYear?.let { it <= year } ?: true) && (item.endYear?.let { it >= year } ?: true)
        }
        if (!active) return 0.0
        val base = annualize(item.amount, item.frequency == SpendingFrequency.Monthly)
        if (!item.inflationAdjusted) return base
        val rate = if (item.category == SpendingCategory.Healthcare) healthcareInflation else inflation
        return base * growthFactor(rate, year - currentYear)
    }

    /** Signed cash flow from one life event in a calendar year. */
    fun lifeEventForYear(event: LifeEvent, year: Int, currentYear: Int, inflation: Double): Double {
        val occurs = when (event.recurrence) {
            EventRecurrence.OneTime -> year == event.eventDate.year
            EventRecurrence.Monthly, EventRecurrence.Annual ->
                event.eventDate.year <= year && (event.endDate?.let { it.year >= year } ?: true)
        }
        if (!occurs) return 0.0
        val base = annualize(event.amount, event.recurrence == EventRecurrence.Monthly)
        val inflated = if (event.inflationAdjusted) base * growthFactor(inflation, year - currentYear) else base
        return if (event.direction == CashFlowDirection.Outflow) -inflated else inflated
    }

    private fun taxDeferredBalance(accounts: List<Account>, balances: List<Double>, spouse: Boolean): Double =
        accounts.indices
            .filter { accounts[it].category == AccountCategory.TaxDeferred }
            .filter { (accounts[it].owner == Owner.Spouse) == spouse }
            .map { balances[it] }
            .sumLeft()

    /** Household RMD: each owner's tax-deferred balance over their Uniform Lifetime divisor. */
    fun householdRmd(
        accounts: List<Account>, startingBalances: List<Double>, primaryBirthYear: Int, primaryAge: Int,
        spouse: Pair<Int, Int>?,
    ): Double {
        var total = 0.0
        val primaryDivisor = Regulations.rmdDivisor(primaryAge)
        if (primaryAge >= Regulations.rmdAge(primaryBirthYear) && primaryDivisor != null) {
            val balance = taxDeferredBalance(accounts, startingBalances, false)
            if (balance > 0) total += balance / primaryDivisor
        }
        if (spouse != null) {
            val (spouseBirthYear, spouseAge) = spouse
            val divisor = Regulations.rmdDivisor(spouseAge)
            if (spouseAge >= Regulations.rmdAge(spouseBirthYear) && divisor != null) {
                val balance = taxDeferredBalance(accounts, startingBalances, true)
                if (balance > 0) total += balance / divisor
            }
        }
        return total
    }

    fun medicarePartBPremiums(
        annualPremium: Double, primaryBirthYear: Int, year: Int, currentYear: Int,
        healthcareInflationRate: Double, spouseBirthYear: Int?, enrollmentAge: Int,
    ): Double {
        if (annualPremium <= 0) return 0.0
        val perPerson = annualPremium * growthFactor(healthcareInflationRate, year - currentYear)
        var total = 0.0
        if (year - primaryBirthYear >= enrollmentAge) total += perPerson
        if (spouseBirthYear != null && year - spouseBirthYear >= enrollmentAge) total += perPerson
        return total
    }

    /** MAGI: AGI plus untaxed Social Security. */
    fun magi(tax: TaxResult, ssBenefits: Double): Double = tax.adjustedGrossIncome + mx(ssBenefits - tax.taxableSocialSecurity, 0.0)

    fun seniors65Plus(profile: Profile, filingStatus: FilingStatus, year: Int): Int {
        var n = 0
        if (year - profile.dateOfBirth.year >= 65) n += 1
        val spouseDob = profile.spouseDateOfBirth
        if (filingStatus.isJoint && spouseDob != null && year - spouseDob.year >= 65) n += 1
        return n
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    internal fun runPass(inp: ProjectionInputs, returnShocks: List<Double>?, bracketFillTarget: Int?): ProjectionResponse {
        val a = inp.assumptions
        val accounts = inp.accounts
        val startYear = inp.currentYear
        val birthYear = inp.profile.dateOfBirth.year
        var endYear = birthYear + inp.profile.lifeExpectancy
        val spouseDob = inp.profile.spouseDateOfBirth
        val spouseLE = inp.profile.spouseLifeExpectancy
        if (spouseDob != null && spouseLE != null) endYear = maxOf(endYear, spouseDob.year + spouseLE)
        if (endYear < startYear) endYear = startYear

        val spouseBirthYear = spouseDob?.year
        val primaryPenaltyFreeYear = Regulations.milestoneYear(inp.profile.dateOfBirth, Regulations.PENALTY_FREE_AGE_MONTHS)
        val spousePenaltyFreeYear = spouseDob?.let { Regulations.milestoneYear(it, Regulations.PENALTY_FREE_AGE_MONTHS) }

        val milestones = Milestones.build(inp.profile, startYear, endYear)

        val balances = accounts.map { it.currentBalance }.toMutableList()
        val basis = accounts.map { if (it.category == AccountCategory.Taxable) (it.costBasis ?: it.currentBalance) else 0.0 }
            .toMutableList()

        val filingStatus = inp.profile.filingStatus
        val irmaaGroup = IrmaaFilingGroup.of(filingStatus)
        val strategy = a.withdrawalStrategy
        val householdSize = if (filingStatus.isJoint) 2 else 1

        val order: List<Int> = accounts.indices
            .filter { categoryPriority(accounts[it].category) != null }
            .stableSorted { x, y ->
                val byCategory = compareInts(categoryPriority(accounts[x].category)!!, categoryPriority(accounts[y].category)!!)
                if (byCategory != 0) return@stableSorted byCategory
                val byBalance = compareDoubles(accounts[y].currentBalance, accounts[x].currentBalance)
                if (byBalance != 0) byBalance else compareInts(x, y)
            }
        val rothDest = order.firstOrNull { accounts[it].category == AccountCategory.TaxFree }

        val cashPolicy = inp.cash
        val buffer = if (cashPolicy.isActive) CashBuffer.make(accounts, inp.cashDesignations) else null
        val bufferAccounts = buffer?.all ?: emptySet()
        val saleAccounts = order.filter { it !in bufferAccounts }
        val incomeRoutes: List<Pair<IncomeSource, CashBuffer.IncomeRoute>> = buffer?.let { b ->
            inp.income.mapNotNull { source ->
                val route = b.incomeRoute(inp.cashIncomeDeposits[source.id], accounts)
                if (route == CashBuffer.IncomeRoute.Operating) null else source to route
            }
        } ?: emptyList()

        fun incomeOutsideOperating(year: Int): Pair<Double, List<Pair<Int, Double>>> {
            var reserve = 0.0
            val deposits = mutableListOf<Pair<Int, Double>>()
            for ((source, route) in incomeRoutes) {
                val amount = incomeForYear(source, year, a.socialSecurityColaRate)
                if (amount <= 0) continue
                when (route) {
                    CashBuffer.IncomeRoute.Reserve -> reserve += amount
                    is CashBuffer.IncomeRoute.ToAccount -> deposits += route.index to amount
                    CashBuffer.IncomeRoute.Operating -> {}
                }
            }
            return reserve to deposits
        }

        val taxableDest = saleAccounts.firstOrNull { accounts[it].category == AccountCategory.Taxable }
        val reinvestTarget = if (strategy == WithdrawalStrategy.MaximizeIncome) {
            taxableDest ?: rothDest ?: saleAccounts.firstOrNull()
        } else {
            saleAccounts.firstOrNull()
        }

        val currentNetWorth = balances.sumLeft()

        val annual = mutableListOf<YearProjection>()
        val firstYearWithdrawals = mutableListOf<QuarterWithdrawal>()
        var firstYearQuarterSales: List<Double>? = null
        var firstYearTax = 0.0
        var totalIncome = 0.0
        var totalSpending = 0.0
        var totalWithdrawals = 0.0
        var totalTaxes = 0.0
        var totalFederalTaxes = 0.0
        var totalStateTaxes = 0.0
        var totalRothConversions = 0.0
        var totalAcaSubsidies = 0.0
        var totalMedicarePremiums = 0.0
        var totalIrmaaSurcharges = 0.0
        var totalRmd = 0.0
        var totalSSBenefits = 0.0
        var depletionYear: Int? = null
        val spendingPolicy = inp.spendingPolicy
        val spendingState = SpendingRuleState()
        var priorReturn: Double? = null

        fun spendingSplit(year: Int): Pair<Double, Double> {
            var fixed = 0.0
            var flexible = 0.0
            for (item in inp.spending) {
                val amount = spendingForYear(item, year, inp.currentYear, a.inflationRate, a.healthcareInflationRate)
                if (spendingPolicy.isFlexible(item.category)) flexible += amount else fixed += amount
            }
            return fixed to flexible
        }

        for (year in startYear..endYear) {
            val startingBalance = balances.sumLeft()
            val startingAccountBalances = balances.toList()
            val primaryAge = year - birthYear
            val spouseAge = spouseBirthYear?.let { year - it }
            val rmdAmount = householdRmd(accounts, startingAccountBalances, birthYear, primaryAge,
                                         spouseBirthYear?.let { it to year - it })

            var income = 0.0
            var ordinaryIncomeSources = 0.0
            var ssBenefits = 0.0
            for (source in inp.income) {
                val amount = incomeForYear(source, year, a.socialSecurityColaRate)
                if (amount == 0.0) continue
                income += amount
                if (source.incomeType == IncomeType.SocialSecurity) {
                    ssBenefits += amount
                } else {
                    when (source.taxability) {
                        Taxability.Taxable -> ordinaryIncomeSources += amount
                        Taxability.PartiallyTaxable -> ordinaryIncomeSources += 0.5 * amount
                        Taxability.TaxFree -> {}
                    }
                }
            }

            var spendingAdjustment: YearSpendingAdjustment? = null
            val spending: Double
            if (spendingPolicy.isActive) {
                val (fixed, flexible) = spendingSplit(year)
                val portfolio = accounts.indices.filter { accounts[it].category != AccountCategory.Other }.map { balances[it] }.sumLeft()
                val adjustment = SpendingRule.step(
                    spendingPolicy, spendingState, fixed, flexible, income, portfolio, priorReturn,
                    a.inflationRate, endYear - year + 1)
                spendingAdjustment = adjustment
                spending = fixed + adjustment.multiplier * flexible
            } else {
                spending = inp.spending.map {
                    spendingForYear(it, year, inp.currentYear, a.inflationRate, a.healthcareInflationRate)
                }.sumLeft()
            }

            var lifeEventsNet = 0.0
            var taxableLifeInflow = 0.0
            val yearEvents = mutableListOf<LifeEventOccurrence>()
            for (event in inp.lifeEvents) {
                val amount = lifeEventForYear(event, year, inp.currentYear, a.inflationRate)
                if (amount != 0.0) {
                    lifeEventsNet += amount
                    if (event.taxable && amount > 0) taxableLifeInflow += amount
                    yearEvents += LifeEventOccurrence(event.name, round2(amount))
                }
            }

            var growth = 0.0
            var nonCashGrowth = 0.0
            var qualifiedDividends = 0.0
            val offset = year - startYear
            val shock = returnShocks?.let { if (offset < it.size) it[offset] else null } ?: 0.0
            val bufferStart = balances.toList()
            for ((i, account) in accounts.withIndex()) {
                if (i in bufferAccounts) continue
                val startBalance = balances[i]
                val g = startBalance * (account.expectedRoi + shock) / 100
                balances[i] += g
                growth += g
                if (!account.isCash) nonCashGrowth += g
                if (account.category == AccountCategory.Taxable && account.dividendYield > 0) {
                    val dividend = startBalance * account.dividendYield / 100
                    qualifiedDividends += dividend
                    basis[i] += dividend
                }
            }

            val medicarePremiums = medicarePartBPremiums(
                a.medicarePartBAnnualPremium, birthYear, year, inp.currentYear, a.healthcareInflationRate,
                spouseBirthYear, a.medicareEnrollmentAge)

            val irmaaLookbackMagi = if (a.medicarePartBAnnualPremium > 0 && annual.size >= 2) annual[annual.size - 2].tax.magi else null
            val irmaa = IRMAAEngine.compute(IrmaaInput(year, a.inflationRate, irmaaLookbackMagi, irmaaGroup), inp.irmaaTables)
            val irmaaEnrolledCount = (if (year - birthYear >= a.medicareEnrollmentAge) 1 else 0) +
                (spouseBirthYear?.let { if (year - it >= a.medicareEnrollmentAge) 1 else 0 } ?: 0)
            val irmaaSurcharge = if (irmaa.applies) {
                irmaaEnrolledCount.toDouble() * (irmaa.partBSurchargeMonthly + irmaa.partDSurchargeMonthly) * 12
            } else {
                0.0
            }

            val baseCash = income + lifeEventsNet - spending - medicarePremiums - irmaaSurcharge
            val seniors = seniors65Plus(inp.profile, filingStatus, year)
            val baseline = BaselineIncome(year, seniors, qualifiedDividends, ssBenefits)

            val penalized: List<Boolean> = accounts.map { account ->
                if (account.category != AccountCategory.TaxDeferred) {
                    false
                } else {
                    val freeYear = if (account.owner == Owner.Spouse) spousePenaltyFreeYear else primaryPenaltyFreeYear
                    year < (freeYear ?: Int.MAX_VALUE)
                }
            }

            val operatingRate = buffer?.let { CashBuffer.rate(it.operating, accounts, balances) } ?: 0.0
            val reserveRate = buffer?.let { CashBuffer.rate(it.reserve, accounts, balances) } ?: 0.0
            val reserveTarget = cashPolicy.reserveTarget(spending)
            val deferReserve = cashPolicy.fundingTiming == CashFundingTiming.SkipReserveAfterDownMarket && nonCashGrowth < 0
            val depositsThisYear = incomeOutsideOperating(year)
            val incomeToInvestments = depositsThisYear.second.map { it.second }.sumLeft()
            val incomeElsewhere = depositsThisYear.first + incomeToInvestments
            val nextDeposits = incomeOutsideOperating(year + 1)
            val nextIncomeElsewhere = nextDeposits.first + nextDeposits.second.map { it.second }.sumLeft()
            val nextYearCashChange = if (buffer == null) {
                0.0
            } else {
                val nextIncome = inp.income.map { incomeForYear(it, year + 1, a.socialSecurityColaRate) }.sumLeft()
                val nextSpending = if (spendingPolicy.isActive) {
                    val (fixed, flexible) = spendingSplit(year + 1)
                    fixed + spendingState.multiplier * flexible
                } else {
                    inp.spending.map {
                        spendingForYear(it, year + 1, inp.currentYear, a.inflationRate, a.healthcareInflationRate)
                    }.sumLeft()
                }
                val nextEvents = inp.lifeEvents.map { lifeEventForYear(it, year + 1, inp.currentYear, a.inflationRate) }.sumLeft()
                (nextIncome + nextEvents - nextSpending) - (income + lifeEventsNet - spending)
            }

            val youngestAge = spouseBirthYear?.let { minOf(year - birthYear, year - it) } ?: (year - birthYear)
            val acaWindow = a.acaBenchmarkAnnualPremium > 0 && youngestAge < 65
            val benchmarkThisYear = a.acaBenchmarkAnnualPremium * growthFactor(a.healthcareInflationRate, year - inp.currentYear)
            val acaCutoffMagi = if (acaWindow) inp.acaTables.cutoffMagi(year, a.inflationRate, householdSize) else null

            val balancesBeforeConversion = balances.toList()
            var conversionCap = Double.POSITIVE_INFINITY
            var underCutoff: Pair<Double, Double>? = null
            var overCutoff: Pair<Double, Double>? = null
            var rothConversion = 0.0
            var withdrawalOrderLabel = WithdrawalOrder.TaxableFirst
            var plan = WithdrawalPlan()
            var cashYear: CashBufferResult? = null
            var tax = TaxResult()
            var aca = AcaResult()
            var subsidy = 0.0
            for (attempt in 0..WithdrawalPlanning.ACA_AWARE_MAX_ATTEMPTS) {
                for (i in balances.indices) balances[i] = balancesBeforeConversion[i]

                val plannedConversion = when (a.rothConversionMode) {
                    RothConversionMode.IrmaaAware -> WithdrawalPlanning.planIrmaaAwareRothConversion(
                        inp, baseline, ordinaryIncomeSources + taxableLifeInflow + rmdAmount, irmaaGroup, balances, order, rothDest)
                    RothConversionMode.FixedCeiling -> WithdrawalPlanning.planRothConversion(
                        inp, baseline, ordinaryIncomeSources + taxableLifeInflow, balances, order, rothDest)
                    RothConversionMode.AcaAware -> WithdrawalPlanning.planAcaAwareRothConversion(
                        inp, baseline, ordinaryIncomeSources + taxableLifeInflow + rmdAmount, acaCutoffMagi, balances, order, rothDest)
                }
                rothConversion = mn(plannedConversion, conversionCap)
                if (rothConversion > 0 && rothDest != null) {
                    var remaining = rothConversion
                    for (i in order) {
                        if (remaining <= 0) break
                        if (accounts[i].category != AccountCategory.TaxDeferred) continue
                        val take = mn(balances[i], remaining)
                        balances[i] -= take
                        remaining -= take
                    }
                    balances[rothDest] += rothConversion - remaining
                }

                var withdrawalOrder: List<Int>
                if (strategy == WithdrawalStrategy.TaxOptimized || strategy == WithdrawalStrategy.MaximizeIncome) {
                    val orderBalances = accounts.indices.map { if (it in bufferAccounts) 0.0 else balances[it] }
                    val (o, label) = WithdrawalPlanning.optimizedWithdrawalOrder(
                        inp, baseline, ordinaryIncomeSources + taxableLifeInflow + rothConversion, orderBalances, basis)
                    withdrawalOrder = o
                    withdrawalOrderLabel = label
                } else {
                    withdrawalOrder = order
                    withdrawalOrderLabel = WithdrawalOrder.TaxableFirst
                }
                withdrawalOrder = withdrawalOrder.filter { it !in bufferAccounts }
                if (a.avoidEarlyWithdrawalPenalty) withdrawalOrder = withdrawalOrder.filter { !penalized[it] }

                val deferredFloor = if (strategy == WithdrawalStrategy.MaximizeIncome) {
                    val bracketFill = WithdrawalPlanning.planBracketFillWithdrawal(
                        inp, baseline, ordinaryIncomeSources + taxableLifeInflow + rothConversion, balances,
                        bracketFillTarget, taxableDest != null || rothDest != null)
                    mx(rmdAmount, bracketFill)
                } else {
                    rmdAmount
                }

                plan = WithdrawalPlan()
                tax = TaxResult()
                aca = AcaResult()
                var taxEstimate = 0.0
                subsidy = 0.0
                for (iteration in 0 until 12) {
                    if (buffer != null) {
                        val sim = CashBuffer.simulate(
                            start = buffer.balances(balances), operatingRate = operatingRate, reserveRate = reserveRate,
                            outflow = taxEstimate - baseCash - subsidy + incomeElsewhere,
                            nextOutflow = taxEstimate - baseCash - subsidy - nextYearCashChange + nextIncomeElsewhere,
                            bufferQuarters = cashPolicy.operatingBufferQuarters, reserveTarget = reserveTarget,
                            reserveInOperating = buffer.reserveInOperating, deferReserve = deferReserve,
                            capacity = withdrawalOrder.map { balances[it] }.sumLeft(),
                            reserveRebuildStep = cashPolicy.reserveRebuildStep(reserveTarget),
                            reserveInflow = depositsThisYear.first,
                        )
                        cashYear = sim
                        plan = WithdrawalPlanning.planWithdrawals(sim.sales, deferredFloor, balances, basis, withdrawalOrder,
                                                                  accounts, penalized)
                        plan.shortfall = sim.shortfall
                    } else {
                        val need = mx(taxEstimate - baseCash - subsidy, 0.0)
                        plan = WithdrawalPlanning.planWithdrawals(need, deferredFloor, balances, basis, withdrawalOrder,
                                                                  accounts, penalized)
                    }
                    val ordinaryIncome = ordinaryIncomeSources + taxableLifeInflow + rothConversion + plan.taxDeferred +
                        (cashYear?.interest ?: 0.0)
                    tax = TaxEngine.compute(
                        TaxInput(
                            year = year, filingStatus = filingStatus, inflationRate = a.inflationRate,
                            seniors65Plus = seniors, ordinaryIncome = ordinaryIncome,
                            qualifiedDividends = qualifiedDividends, longTermCapitalGains = plan.capitalGains,
                            socialSecurityBenefits = ssBenefits, state = inp.profile.state,
                            earlyWithdrawalPenalty = plan.penalizedTaxDeferred * EARLY_WITHDRAWAL_PENALTY_RATE,
                        ),
                        inp.taxTables,
                    )
                    var newSubsidy = 0.0
                    if (acaWindow) {
                        aca = ACAEngine.computeSubsidy(
                            AcaInput(year, a.inflationRate, magi(tax, ssBenefits), householdSize, benchmarkThisYear),
                            inp.acaTables)
                        newSubsidy = aca.subsidy
                    }
                    val converged = abs(tax.totalTax - taxEstimate) < 0.5 && abs(newSubsidy - subsidy) < 0.5
                    taxEstimate = tax.totalTax
                    subsidy = newSubsidy
                    if (converged) break
                }

                val cutoff = acaCutoffMagi
                if (a.rothConversionMode == RothConversionMode.AcaAware && cutoff != null && rothConversion > 0 &&
                    attempt < WithdrawalPlanning.ACA_AWARE_MAX_ATTEMPTS
                ) {
                    val target = cutoff - WithdrawalPlanning.ACA_AWARE_CONVERSION_BUFFER
                    val now = rothConversion to magi(tax, ssBenefits)
                    if (now.second > target + WithdrawalPlanning.ACA_AWARE_TOLERANCE) {
                        overCutoff = now
                    } else {
                        underCutoff = now
                        if (overCutoff == null || target - now.second <= WithdrawalPlanning.ACA_AWARE_TOLERANCE) break
                    }
                    val under = underCutoff
                    val over = overCutoff
                    conversionCap = if (attempt == WithdrawalPlanning.ACA_AWARE_MAX_ATTEMPTS - 1) {
                        under?.first ?: 0.0
                    } else if (under != null && over != null && over.second > under.second) {
                        under.first + (target - under.second) * (over.first - under.first) / (over.second - under.second)
                    } else {
                        mx(rothConversion - (now.second - target), 0.0)
                    }
                    continue
                }
                break
            }

            var withdrawals = 0.0
            var contributions = 0.0
            var shortfall = 0.0
            val withdrawalSources = mutableListOf<QuarterWithdrawal>()
            for ((idx, take) in plan.takes) {
                val balanceBefore = balances[idx]
                balances[idx] -= take
                withdrawals += take
                if (accounts[idx].category == AccountCategory.Taxable && balanceBefore > 0) {
                    basis[idx] = mx(basis[idx] * (balances[idx] / balanceBefore), 0.0)
                }
                val account = accounts[idx]
                val source = QuarterWithdrawal(account.id, account.name, account.category, take)
                if (year == startYear) firstYearWithdrawals += source
                withdrawalSources += source
            }
            if (plan.shortfall > 0.01) {
                shortfall = plan.shortfall
                if (depletionYear == null) depletionYear = year
            }

            var surplus = baseCash + subsidy + withdrawals - tax.totalTax
            val cy = cashYear
            if (buffer != null && cy != null) {
                cy.funding = cy.funding.copy(
                    incomeToReserve = round2(depositsThisYear.first),
                    incomeToInvestments = round2(incomeToInvestments),
                )
                for ((idx, amount) in depositsThisYear.second) {
                    balances[idx] += amount
                    contributions += amount
                    if (accounts[idx].category == AccountCategory.Taxable) basis[idx] += amount
                }
                CashBuffer.distribute(cy.end.operating, buffer.operating, bufferStart, balances)
                CashBuffer.distribute(cy.end.reserve, buffer.reserve, bufferStart, balances)
                for (idx in buffer.all) if (accounts[idx].category == AccountCategory.Taxable) basis[idx] = balances[idx]
                growth += cy.interest
                surplus = mx(withdrawals - cy.sales, 0.0) + cy.reinvested
                val firstOperating = buffer.operating.firstOrNull()
                if (reinvestTarget == null && surplus > 0 && firstOperating != null) {
                    balances[firstOperating] += surplus
                    basis[firstOperating] += surplus
                    surplus = 0.0
                }
                if (year == startYear) firstYearQuarterSales = cy.quarterSales
            }
            if (surplus > 0 && reinvestTarget != null) {
                balances[reinvestTarget] += surplus
                contributions += surplus
                if (accounts[reinvestTarget].category == AccountCategory.Taxable) basis[reinvestTarget] += surplus
            }

            val endingBalance = balances.sumLeft()
            val accountBalances = accounts.indices.map { i ->
                YearAccountBalance(
                    accounts[i].id, accounts[i].name, accounts[i].category,
                    round2(startingAccountBalances[i]), round2(balances[i]), round2(balances[i] - startingAccountBalances[i]))
            }
            val ordinaryIncomeTotal = ordinaryIncomeSources + taxableLifeInflow + rothConversion + plan.taxDeferred +
                (cashYear?.interest ?: 0.0)

            totalIncome += income
            totalSpending += spending
            totalWithdrawals += withdrawals
            totalTaxes += tax.totalTax
            totalFederalTaxes += tax.federalTax
            totalStateTaxes += tax.stateTax
            totalRothConversions += rothConversion
            totalAcaSubsidies += subsidy
            totalMedicarePremiums += medicarePremiums
            totalIrmaaSurcharges += irmaaSurcharge
            totalRmd += rmdAmount
            totalSSBenefits += ssBenefits
            if (year == startYear) firstYearTax = tax.totalTax

            val yearMagi = magi(tax, ssBenefits)
            annual += YearProjection(
                year = year,
                primaryAge = primaryAge,
                spouseAge = spouseAge,
                startingBalance = round2(startingBalance),
                income = round2(income),
                spending = round2(spending),
                lifeEventsNet = round2(lifeEventsNet),
                lifeEvents = yearEvents,
                milestones = milestones.remove(year) ?: emptyList(),
                growth = round2(growth),
                withdrawals = round2(withdrawals),
                rmdAmount = round2(rmdAmount),
                medicarePremiums = round2(medicarePremiums),
                irmaaSurcharge = round2(irmaaSurcharge),
                contributions = round2(contributions),
                rothConversion = round2(rothConversion),
                taxes = round2(tax.totalTax),
                tax = YearTax(
                    ordinaryIncome = round2(ordinaryIncomeTotal),
                    qualifiedDividends = round2(qualifiedDividends),
                    capitalGains = round2(plan.capitalGains),
                    socialSecurityBenefits = round2(ssBenefits),
                    taxableSocialSecurity = round2(tax.taxableSocialSecurity),
                    adjustedGrossIncome = round2(tax.adjustedGrossIncome),
                    magi = round2(yearMagi),
                    standardDeduction = round2(tax.standardDeduction),
                    taxableIncome = round2(tax.taxableIncome),
                    federalOrdinaryTax = round2(tax.federalOrdinaryTax),
                    federalCapitalGainsTax = round2(tax.federalCapitalGainsTax),
                    earlyWithdrawalPenalty = round2(tax.earlyWithdrawalPenalty),
                    federalTax = round2(tax.federalTax),
                    stateTaxableIncome = round2(tax.stateTaxableIncome),
                    stateStandardDeduction = round2(tax.stateStandardDeduction),
                    stateTax = round2(tax.stateTax),
                    stateMarginalRate = tax.stateMarginalRate,
                    propertyTax = 0.0,
                    totalTax = round2(tax.totalTax),
                    effectiveRate = tax.effectiveRate,
                    marginalRate = tax.marginalRate,
                ),
                withdrawalOrder = withdrawalOrderLabel,
                aca = YearAca(
                    eligible = aca.eligible,
                    magi = round2(aca.magi),
                    federalPovertyLine = round2(aca.federalPovertyLine),
                    fplPercent = round2(aca.fplPercent),
                    applicablePercentage = aca.applicablePercentage,
                    expectedContribution = round2(aca.expectedContribution),
                    benchmarkPremium = round2(aca.benchmarkPremium),
                    subsidy = round2(subsidy),
                ),
                irmaa = YearIrmaa(
                    applies = irmaa.applies,
                    hasLookbackData = irmaa.hasLookbackData,
                    lookbackYear = year - 2,
                    lookbackMagi = round2(irmaa.lookbackMagi),
                    partBSurchargeMonthly = irmaa.partBSurchargeMonthly,
                    partDSurchargeMonthly = irmaa.partDSurchargeMonthly,
                    enrolledCount = irmaaEnrolledCount,
                    totalSurcharge = round2(irmaaSurcharge),
                ),
                endingBalance = round2(endingBalance),
                accountBalances = accountBalances,
                shortfall = round2(shortfall),
                withdrawalSources = withdrawalSources,
                cashFunding = cashYear?.funding,
                spendingAdjustment = spendingAdjustment,
            )
            priorReturn = if (startingBalance > 0) growth / startingBalance else null
        }

        val first = annual.firstOrNull()
        return ProjectionResponse(
            currentYear = inp.currentYear,
            startYear = startYear,
            endYear = endYear,
            assumptions = ProjectionAssumptions.of(a, inp.assumptionsAreDefault),
            summary = ProjectionSummary(
                currentNetWorth = round2(currentNetWorth),
                projectedEndingBalance = annual.lastOrNull()?.endingBalance ?: 0.0,
                totalLifetimeIncome = round2(totalIncome),
                totalLifetimeSpending = round2(totalSpending),
                totalLifetimeWithdrawals = round2(totalWithdrawals),
                totalLifetimeTaxes = round2(totalTaxes),
                totalLifetimeFederalTaxes = round2(totalFederalTaxes),
                totalLifetimeStateTaxes = round2(totalStateTaxes),
                totalLifetimeRothConversions = round2(totalRothConversions),
                totalLifetimeAcaSubsidies = round2(totalAcaSubsidies),
                totalLifetimeMedicarePremiums = round2(totalMedicarePremiums),
                totalLifetimeIrmaaSurcharges = round2(totalIrmaaSurcharges),
                totalLifetimeRmd = round2(totalRmd),
                totalLifetimeSocialSecurity = round2(totalSSBenefits),
                depletionYear = depletionYear,
            ),
            annual = annual,
            quarterly = Schedules.quarterly(startYear, first?.income ?: 0.0, first?.spending ?: 0.0, firstYearTax,
                                            firstYearWithdrawals, firstYearQuarterSales),
            estimatedTaxes = Schedules.estimatedTaxes(startYear, firstYearTax),
        )
    }
}
