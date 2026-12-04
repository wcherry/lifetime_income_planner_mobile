package dev.williamcherry.lifetimeincome.engine

import kotlinx.coroutines.runBlocking
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// DynamicSpendingTests.swift, ported. Single, Texas, born 1960, plan to 90
// (2026–2050). A $1M brokerage at 0% unless shocked; $30,000 of essentials and
// $20,000 of travel (flexible): a 5% starting withdrawal rate.
class DynamicSpendingTest {
    private fun approx(a: Double, b: Double, within: Double = 1.0) = abs(a - b) < within

    private val zeroAssumptions = PlanAssumptions.Default.copy(
        inflationRate = 0.0, investmentReturnRate = 0.0, healthcareInflationRate = 0.0, socialSecurityColaRate = 0.0,
        rothConversionCeiling = 0.0, withdrawalStrategy = WithdrawalStrategy.Conventional, acaBenchmarkAnnualPremium = 0.0,
        medicarePartBAnnualPremium = 0.0, avoidEarlyWithdrawalPenalty = false, medicareEnrollmentAge = 65,
        rothConversionMode = RothConversionMode.FixedCeiling,
    )

    private fun inputs(
        policy: SpendingPolicy, inflation: Double = 0.0, inflationAdjusted: Boolean = false,
        income: List<IncomeSource> = emptyList(), life: Int = 90, roi: Double = 0.0,
    ) = ProjectionInputs(
        currentYear = 2026,
        profile = Profile("Jane", "Doe", CalendarDate(1960, 6, 1), MaritalStatus.Single, FilingStatus.Single, "TX",
                          CalendarDate(2026, 1, 1), life),
        accounts = listOf(Account(id = "brk", name = "Brokerage", category = AccountCategory.Taxable,
                                  accountType = AccountType.Brokerage, currentBalance = 1_000_000.0, expectedRoi = roi)),
        income = income,
        spending = listOf(
            SpendingItem("Living", "Living", SpendingCategory.Essential, 30_000.0, SpendingFrequency.Annual, inflationAdjusted),
            SpendingItem("Travel", "Travel", SpendingCategory.Travel, 20_000.0, SpendingFrequency.Annual, inflationAdjusted),
        ),
        assumptions = zeroAssumptions.copy(inflationRate = inflation),
        spendingPolicy = policy,
    )

    private val guardrails = SpendingPolicy(strategy = SpendingStrategy.Guardrails)

    private fun flexible(out: ProjectionResponse, year: Int) = out.year(year).spendingAdjustment?.flexible

    @Test fun fixedSpendingIsUnchanged() {
        val out = ProjectionEngine.run(inputs(SpendingPolicy.Fixed))
        assertEquals(out, ProjectionEngine.run(inputs(SpendingPolicy(strategy = SpendingStrategy.Guardrails,
                                                                     flexibleCategories = emptyList()))))
        assertTrue(out.annual.all { it.spendingAdjustment == null })
    }

    @Test fun aRisingWithdrawalRateCutsFlexibleSpendingDownToTheFloor() {
        val out = ProjectionEngine.run(inputs(guardrails))
        for (year in 2026..2029) {
            assertEquals(50_000.0, out.year(year).spending)
            assertEquals(SpendingAction.None, out.year(year).spendingAdjustment?.action)
        }
        assertEquals(0.05, out.year(2026).spendingAdjustment?.initialWithdrawalRate)
        assertEquals(SpendingAction.Cut, out.year(2030).spendingAdjustment?.action)
        assertEquals(18_000.0, flexible(out, 2030))
        assertEquals(48_000.0, out.year(2030).spending)
        assertEquals(16_200.0, flexible(out, 2031))
        val held = out.year(2032).spendingAdjustment!!
        assertEquals(SpendingAction.Cut, held.action)
        assertTrue(held.limited)
        assertEquals(0.75, held.multiplier)
        assertEquals(15_000.0, flexible(out, 2032))
        assertEquals(45_000.0, out.year(2033).spending)
        assertTrue(out.annual.all { it.spending >= 30_000 })
    }

    @Test fun aFallingWithdrawalRateRaisesFlexibleSpending() {
        val out = ProjectionEngine.run(inputs(guardrails), listOf(50.0))
        assertEquals(SpendingAction.Raise, out.year(2027).spendingAdjustment?.action)
        assertEquals(22_000.0, flexible(out, 2027))
        assertEquals(52_000.0, out.year(2027).spending)
    }

    @Test fun afterALosingYearTheInflationIncreaseIsSkipped() {
        val out = ProjectionEngine.run(inputs(guardrails, inflation = 3.0, inflationAdjusted = true), listOf(-10.0))
        val year = out.year(2027).spendingAdjustment!!
        assertEquals(SpendingAction.InflationSkipped, year.action)
        assertEquals(20_600.0, year.plannedFlexible)
        assertEquals(20_000.0, flexible(out, 2027))
        assertTrue(approx(out.year(2027).spending, 50_900.0, 0.01))
    }

    @Test fun aBadLossSkipsInflationAndCuts() {
        val out = ProjectionEngine.run(inputs(guardrails, inflation = 3.0, inflationAdjusted = true), listOf(-20.0))
        assertEquals(SpendingAction.Cut, out.year(2027).spendingAdjustment?.action)
        assertTrue(approx(flexible(out, 2027) ?: 0.0, 18_000.0, 0.01))
    }

    @Test fun thereAreNoCutsInTheFinalYears() {
        val out = ProjectionEngine.run(inputs(guardrails, life = 80))
        assertTrue(out.annual.all { it.spendingAdjustment?.action != SpendingAction.Cut })
        assertTrue(out.annual.all { it.spending == 50_000.0 })
    }

    @Test fun incomeIsSubtractedFromTheWithdrawalRate() {
        val pension = IncomeSource(id = "pen", name = "Pension", incomeType = IncomeType.Pension, amount = 30_000.0,
                                   frequency = IncomeFrequency.Annual, startDate = CalendarDate(2020, 1, 1),
                                   taxability = Taxability.TaxFree)
        val out = ProjectionEngine.run(inputs(guardrails, income = listOf(pension)))
        assertEquals(0.02, out.year(2026).spendingAdjustment?.withdrawalRate)
    }

    @Test fun variablePercentageAtZeroReturnSpendsThePortfolioEvenly() {
        val policy = SpendingPolicy(strategy = SpendingStrategy.VariablePercentage, floorPercent = 0.0, expectedRealReturn = 0.0)
        val out = ProjectionEngine.run(inputs(policy))
        assertTrue(out.annual.all { approx(it.spending, 40_000.0, 0.01) })
        assertEquals(0.5, out.year(2026).spendingAdjustment?.multiplier)
        assertEquals(SpendingAction.Percentage, out.year(2026).spendingAdjustment?.action)
        assertTrue(approx(out.year(2050).endingBalance, 0.0, 0.05))
        assertNull(out.summary.depletionYear)
    }

    @Test fun variablePercentageAmortizesAtTheExpectedReturn() {
        val out = ProjectionEngine.run(inputs(SpendingPolicy(strategy = SpendingStrategy.VariablePercentage)))
        assertTrue(approx(flexible(out, 2026) ?: 0.0, 27_427.87, 0.01))
        assertEquals(false, out.year(2026).spendingAdjustment?.limited)
    }

    @Test fun variablePercentageIsHeldToTheFloor() {
        val out = ProjectionEngine.run(inputs(SpendingPolicy(strategy = SpendingStrategy.VariablePercentage,
                                                             expectedRealReturn = 0.0)))
        assertEquals(0.75, out.year(2026).spendingAdjustment?.multiplier)
        assertEquals(true, out.year(2026).spendingAdjustment?.limited)
        assertEquals(45_000.0, out.year(2026).spending)
    }

    @Test fun monteCarloReportsSpendingOnlyForADynamicStrategy() = runBlocking {
        val plain = MonteCarlo.run(inputs(SpendingPolicy.Fixed, roi = 5.0), 200, 15.0, 11uL)
        val flexing = MonteCarlo.run(inputs(guardrails, roi = 5.0), 200, 15.0, 11uL)
        assertNull(plain.spending)
        val spending = flexing.spending!!
        assertEquals(flexing.percentileBands.size, spending.bands.size)
        assertTrue(spending.shareWithCuts in 0.0..1.0)
        assertTrue(spending.p10LowestMultiplier <= spending.medianLowestMultiplier)
        assertTrue(spending.p10LowestMultiplier >= 0.75)
        assertTrue(flexing.successRate >= plain.successRate)
    }

    @Test fun policyDecodesTolerantlyAndRoundTrips() {
        val json = kotlinx.serialization.json.Json
        assertEquals(SpendingPolicy.Fixed, json.decodeFromString(SpendingPolicy.serializer(), "{}"))
        assertEquals(SpendingStrategy.Fixed,
                     json.decodeFromString(SpendingPolicy.serializer(), """{"strategy":"something_new"}""").strategy)
        val policy = SpendingPolicy(strategy = SpendingStrategy.Guardrails, floorPercent = 80.0)
        assertEquals(policy, json.decodeFromString(SpendingPolicy.serializer(), json.encodeToString(SpendingPolicy.serializer(), policy)))
        assertTrue(!SpendingPolicy.Fixed.isActive && policy.isActive)
    }

    @Test fun invalidSettingsAreReported() {
        assertTrue(SpendingPolicy().issues.isEmpty())
        assertTrue(SpendingPolicy(floorPercent = 120.0).issues.isNotEmpty())
        assertTrue(SpendingPolicy(ceilingPercent = 90.0).issues.isNotEmpty())
        assertTrue(SpendingPolicy(adjustmentPercent = 0.0).issues.isNotEmpty())
        assertTrue(SpendingPolicy(lowerGuardrailPercent = 100.0).issues.isNotEmpty())
    }
}
