package dev.williamcherry.lifetimeincome.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the cash golden fixtures don't reach: maturities, cash management off, and the alert text helpers. */
class CashAnalysisTest {
    private fun date(y: Int, m: Int, d: Int) = CalendarDate(y, m, d)

    @Test fun daysAndDollars() {
        assertEquals(0, CashAnalysis.daysBetween(date(2026, 5, 15), date(2026, 5, 15)))
        assertEquals(366, CashAnalysis.daysBetween(date(2024, 1, 1), date(2025, 1, 1)))
        assertEquals(-17, CashAnalysis.daysBetween(date(2026, 3, 1), date(2026, 2, 12)))
        assertEquals(20_454, CashAnalysis.daysBetween(date(1970, 1, 1), date(2026, 1, 1)))
        // Swift's "%.0f": ties to even, no separators.
        assertEquals("$12346", CashAnalysis.money(12_345.5))
        assertEquals("$12344", CashAnalysis.money(12_344.5))
        assertEquals("$0", CashAnalysis.money(0.2))
    }

    private val brokerage = Account(id = "b", name = "Brokerage", category = AccountCategory.Taxable,
                                    accountType = AccountType.Brokerage, currentBalance = 300_000.0, expectedRoi = 6.0,
                                    costBasis = 200_000.0)
    private val cd = Account(id = "cd", name = "Bank CD", category = AccountCategory.Taxable, accountType = AccountType.Cd,
                             currentBalance = 20_000.0, expectedRoi = 4.0)
    private val savings = Account(id = "s", name = "Savings", category = AccountCategory.Taxable,
                                  accountType = AccountType.Savings, currentBalance = 100_000.0, expectedRoi = 4.0)

    private fun inputs(accounts: List<Account>, cash: CashPolicy) = ProjectionInputs(
        currentYear = 2026,
        profile = Profile("Jo", "Lee", date(1960, 3, 1), MaritalStatus.Single, FilingStatus.Single, "TX", date(2026, 1, 1), 90),
        accounts = accounts, income = emptyList(),
        spending = listOf(SpendingItem("l", "Living", SpendingCategory.Essential, 4_000.0, SpendingFrequency.Monthly, true)),
        lifeEvents = emptyList(), assumptions = PlanAssumptions.Default, cash = cash,
    )

    @Test fun maturingCertificatesAreCalledOut() {
        val today = date(2026, 5, 15)
        val plan = CashPlan(policy = CashPolicy(reserveMonths = 6.0),
                            accountDetails = listOf(CashAccountDetail("cd", maturityDate = date(2026, 7, 1))))
        val i = inputs(listOf(brokerage, cd, savings), plan.policy)
        val analysis = CashAnalysis.build(i, ProjectionEngine.run(i), plan, today)
        val maturing = analysis.alerts.single { it.kind == CashAlertKind.Maturing }
        assertEquals(InsightSeverity.Low, maturing.severity)
        assertEquals("Bank CD is maturing", maturing.title)
        assertEquals("Bank CD matures on 07/01/2026. Decide whether to renew or move the funds.", maturing.message)
        val note = analysis.certificates.single()
        assertFalse(note.hasMatured)
        assertEquals(20_000.0 - 20_000.0 * 0.04 * 3 / 12, note.valueIfCashedToday)

        val matured = plan.updatingDetail("cd") { it.copy(maturityDate = date(2026, 4, 1)) }
        val later = CashAnalysis.build(i, ProjectionEngine.run(i), matured, today)
        assertEquals(InsightSeverity.Medium, later.alerts.single { it.kind == CashAlertKind.Maturing }.severity)
        assertTrue(later.certificates.single().hasMatured)
        // Highest severity first.
        assertEquals(later.alerts.map { it.severity }.sortedDescending(), later.alerts.map { it.severity })
    }

    @Test fun withCashManagementOffCashIsOnlyComparedWithTheReserve() {
        val plan = CashPlan(policy = CashPolicy(reserveMonths = 6.0, enabled = false))
        val i = inputs(listOf(brokerage, savings), plan.policy)
        val analysis = CashAnalysis.build(i, ProjectionEngine.run(i), plan, date(2026, 5, 15))
        assertFalse(analysis.summary.fundingEnabled)
        assertEquals(100_000.0, analysis.summary.currentCash)
        assertEquals(1.0, analysis.summary.fundedFraction)
        assertEquals("Cash above reserve target", analysis.alerts.single { it.kind == CashAlertKind.IdleCash }.title)

        val none = CashPlan(policy = CashPolicy(reserveMonths = 6.0))
        val noCash = inputs(listOf(brokerage), none.policy)
        val empty = CashAnalysis.build(noCash, ProjectionEngine.run(noCash), none, date(2026, 5, 15))
        assertEquals(CashAlertKind.NoCashAccounts, empty.alerts.first().kind)
        assertNull(empty.summary.runwayMonths?.takeIf { it > 0 })
    }
}
