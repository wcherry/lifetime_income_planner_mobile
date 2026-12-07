package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test

/** The cash golden fixtures the Swift engine recorded (CashGoldenTests.swift); Kotlin must reproduce them. */
class CashGoldenTest {
    data class Scenario(val name: String, val inputs: ProjectionInputs, val returnShocks: List<Double>? = null) {
        fun projection() = returnShocks?.let { ProjectionEngine.run(inputs, it) } ?: ProjectionEngine.run(inputs)

        /** The cash plan behind [inputs]: its policy and roles, maturity dates and cash fund yields, and [goals]. */
        val plan: CashPlan
            get() = CashPlan(
                policy = inputs.cash, goals = goals,
                accountDetails = inputs.accounts.mapNotNull { a ->
                    val role = inputs.cashDesignations[a.id]
                    if (role == null && a.maturityDate == null && a.cashYield == null) null
                    else CashAccountDetail(a.id, a.maturityDate, role, a.cashYield)
                },
            )
    }

    companion object {
        fun date(y: Int, m: Int, d: Int) = CalendarDate(y, m, d)

        /** The day the read-out is taken. */
        val analysisDay = date(2026, 5, 15)

        /** Goals that are behind, funded and overdue on [analysisDay]. */
        val goals = listOf(
            CashGoal("roof", "Roof", 9_000.0, date(2027, 1, 1), savedAmount = 2_000.0, monthlyContribution = 200.0),
            CashGoal("trip", "Trip", 5_000.0, date(2026, 9, 1), savedAmount = 5_000.0),
            CashGoal("car", "Car", 20_000.0, date(2026, 3, 1), savedAmount = 4_000.0),
        )

        /** Swift's `String.capitalized`: each word's first letter upper case, the rest lower. */
        fun capitalized(s: String) = s.split(" ").joinToString(" ") { w -> w.lowercase().replaceFirstChar { it.uppercase() } }

        fun couple(state: String = "CO") = Profile(
            "Alex", "Rivera", date(1960, 4, 15), MaritalStatus.Married, FilingStatus.MarriedFilingJointly, state,
            date(2026, 1, 1), 92, "Sam", "Rivera", date(1962, 9, 1), 94)

        fun single(born: Int, state: String = "TX", life: Int = 90) = Profile(
            "Jordan", "Lee", date(born, 3, 1), MaritalStatus.Single, FilingStatus.Single, state, date(2026, 1, 1), life)

        fun cash(id: String, type: AccountType, balance: Double, rate: Double, maturity: CalendarDate? = null) =
            Account(id = id, name = capitalized(id), category = AccountCategory.Taxable, accountType = type,
                    currentBalance = balance, expectedRoi = rate, maturityDate = maturity)

        fun brokerage(balance: Double, basis: Double, id: String = "brokerage") =
            Account(id = id, name = "Brokerage", category = AccountCategory.Taxable, accountType = AccountType.Brokerage,
                    owner = Owner.Joint, currentBalance = balance, expectedRoi = 6.0, dividendYield = 1.8, costBasis = basis)

        fun ira(balance: Double, id: String = "ira", owner: Owner = Owner.Primary) =
            Account(id = id, name = "Traditional IRA", category = AccountCategory.TaxDeferred,
                    accountType = AccountType.Traditional401k, owner = owner, currentBalance = balance, expectedRoi = 6.0)

        fun roth(balance: Double) =
            Account(id = "roth", name = "Roth IRA", category = AccountCategory.TaxFree, accountType = AccountType.RothIra,
                    owner = Owner.Spouse, currentBalance = balance, expectedRoi = 6.5)

        fun source(id: String, type: IncomeType, amount: Double, frequency: IncomeFrequency, start: CalendarDate,
                   owner: Owner = Owner.Primary, cola: Boolean = false, taxability: Taxability = Taxability.Taxable) =
            IncomeSource(id = id, name = capitalized(id), incomeType = type, owner = owner, amount = amount,
                         frequency = frequency, startDate = start, cola = cola, taxability = taxability)

        val coupleSpending = listOf(
            SpendingItem("living", "Living", SpendingCategory.Essential, 7_000.0, SpendingFrequency.Monthly, true),
            SpendingItem("travel", "Travel", SpendingCategory.Travel, 12_000.0, SpendingFrequency.Annual, true),
        )

        fun inputs(
            profile: Profile, accounts: List<Account>, income: List<IncomeSource>, spending: List<SpendingItem>,
            lifeEvents: List<LifeEvent> = emptyList(), assumptions: PlanAssumptions = PlanAssumptions.Default,
            cash: CashPolicy, designations: Map<String, CashDesignation> = emptyMap(), deposits: Map<String, String> = emptyMap(),
        ) = ProjectionInputs(
            currentYear = 2026, profile = profile, accounts = accounts, income = income, spending = spending,
            lifeEvents = lifeEvents, assumptions = assumptions, taxTables = TaxTables.Default2025,
            acaTables = AcaTables.BuiltIn, irmaaTables = IrmaaTables.Default2025, cash = cash,
            cashDesignations = designations, cashIncomeDeposits = deposits,
        )

        fun coupleInputs(cash: CashPolicy, strategy: WithdrawalStrategy = WithdrawalStrategy.TaxOptimized) = inputs(
            couple(),
            accounts = listOf(
                cash("checking", AccountType.Checking, 12_000.0, 0.5), cash("savings", AccountType.Savings, 40_000.0, 4.0),
                brokerage(600_000.0, 350_000.0), ira(900_000.0), roth(200_000.0),
            ),
            income = listOf(
                source("social security", IncomeType.SocialSecurity, 3_200.0, IncomeFrequency.Monthly, date(2027, 5, 1), cola = true),
                source("pension", IncomeType.Pension, 18_000.0, IncomeFrequency.Annual, date(2026, 1, 1), owner = Owner.Spouse),
            ),
            spending = coupleSpending,
            lifeEvents = listOf(LifeEvent("roof", "Roof", LifeEventType.Other, date(2028, 6, 1), CashFlowDirection.Outflow, 25_000.0)),
            assumptions = PlanAssumptions.Default.copy(withdrawalStrategy = strategy), cash = cash,
        )

        val all = listOf(
            Scenario("couple_reserve_tax_optimized", coupleInputs(CashPolicy(reserveMonths = 6.0))),
            Scenario("market_aware_down_years",
                     coupleInputs(CashPolicy(reserveMonths = 6.0, fundingTiming = CashFundingTiming.SkipReserveAfterDownMarket),
                                  WithdrawalStrategy.Conventional),
                     listOf(-25.0, 4.0, -12.0, 10.0)),
            Scenario("checking_only_two_quarter_buffer", inputs(
                single(1957),
                accounts = listOf(cash("checking", AccountType.Checking, 20_000.0, 1.0), brokerage(400_000.0, 300_000.0), ira(300_000.0)),
                income = listOf(source("social security", IncomeType.SocialSecurity, 2_400.0, IncomeFrequency.Monthly, date(2024, 1, 1), cola = true)),
                spending = listOf(SpendingItem("living", "Living", SpendingCategory.Essential, 4_500.0, SpendingFrequency.Monthly, true)),
                cash = CashPolicy(reserveFixedAmount = 15_000.0, operatingBufferQuarters = 2.0))),
            Scenario("rebuild_and_income_deposits", inputs(
                couple(),
                accounts = listOf(cash("checking", AccountType.Checking, 15_000.0, 0.5), cash("savings", AccountType.Savings, 0.0, 4.0),
                                  brokerage(500_000.0, 300_000.0), ira(700_000.0), roth(150_000.0)),
                income = listOf(
                    source("social security", IncomeType.SocialSecurity, 3_000.0, IncomeFrequency.Monthly, date(2026, 1, 1), cola = true),
                    source("pension", IncomeType.Pension, 15_000.0, IncomeFrequency.Annual, date(2026, 1, 1), owner = Owner.Spouse),
                    source("rental", IncomeType.Rental, 1_500.0, IncomeFrequency.Monthly, date(2026, 1, 1)),
                ),
                spending = coupleSpending,
                cash = CashPolicy(reserveMonths = 9.0, reserveRebuildQuarters = 4),
                deposits = mapOf("pension" to "savings", "rental" to "brokerage"))),
            Scenario("cash_fund_and_cd", inputs(
                couple("CA"),
                accounts = listOf(
                    cash("checking", AccountType.Checking, 10_000.0, 0.25),
                    cash("cd", AccountType.Cd, 25_000.0, 4.5, maturity = date(2027, 6, 1)),
                    cash("money market", AccountType.MoneyMarket, 8_000.0, 4.0),
                    brokerage(450_000.0, 280_000.0).copy(cashHoldings = 30_000.0, cashYield = 4.2),
                    ira(600_000.0),
                ),
                income = listOf(source("social security", IncomeType.SocialSecurity, 3_600.0, IncomeFrequency.Monthly, date(2026, 1, 1), cola = true)),
                spending = coupleSpending,
                cash = CashPolicy(reserveMonths = 6.0, reserveFixedAmount = 40_000.0),
                designations = mapOf("brokerage" to CashDesignation.Reserve, "money market" to CashDesignation.Operating))),
            Scenario("early_retiree_reserve_drawn", inputs(
                single(1970, "CO", 85),
                accounts = listOf(cash("checking", AccountType.Checking, 5_000.0, 0.5), cash("savings", AccountType.Savings, 25_000.0, 4.0),
                                  brokerage(180_000.0, 150_000.0), ira(120_000.0)),
                income = listOf(source("consulting", IncomeType.Consulting, 20_000.0, IncomeFrequency.Annual, date(2026, 1, 1))),
                spending = listOf(SpendingItem("living", "Living", SpendingCategory.Essential, 5_000.0, SpendingFrequency.Monthly, true)),
                assumptions = PlanAssumptions.Default.copy(acaBenchmarkAnnualPremium = 9_000.0, avoidEarlyWithdrawalPenalty = true),
                cash = CashPolicy(reserveMonths = 6.0))),
        )
    }

    @Test fun cashPlansMatchTheirGoldenOutput() {
        check(Fixtures.names("cash").toSet() == all.map { it.name }.toSet())
        val failures = mutableListOf<String>()
        for (s in all) {
            val projection = s.projection()
            check(projection.annual.first().cashFunding != null) { "${s.name} doesn't run the buffer" }
            val actual = buildJsonObject {
                put("projection", Fixtures.tree(ProjectionResponse.serializer(), projection))
                put("schedule", Fixtures.tree(ListSerializer(CashFundingRow.serializer()),
                                              CashFundingSchedule.rows(s.inputs, projection)))
                put("tasks", Fixtures.tree(ListSerializer(QuarterCashFunding.serializer().nullable),
                                           (1..4).map { q -> QuarterCashFunding.build(s.inputs, projection, q, if (q == 1) null else 0.0) }))
                put("analysis", Fixtures.tree(CashAnalysis.serializer(), CashAnalysis.build(s.inputs, projection, s.plan, analysisDay)))
            }
            val diff = JsonDiff(tolerance = 1e-9)
            diff.compare(Fixtures.tree(Fixtures.text("cash/${s.name}.json")), actual)
            if (diff.mismatches.isNotEmpty()) failures += "${s.name}: ${diff.mismatches.size} mismatches\n${diff.summary}"
        }
        check(failures.isEmpty()) { failures.joinToString("\n\n") }
    }
}
