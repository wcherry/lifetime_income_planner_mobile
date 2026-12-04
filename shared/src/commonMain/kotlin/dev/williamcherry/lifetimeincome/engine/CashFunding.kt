package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.Serializable

// The quarterly cash funding schedule and each quarter's funding tasks
// (Cash/CashFundingSchedule.swift and CashFundingTasks.swift).

/** One sale that funds cash. */
@Serializable
data class CashSaleLine(
    val accountId: String,
    val accountName: String,
    val category: AccountCategory,
    val amount: Double,
    /** Long-term gain realized (taxable accounts). */
    val realizedGain: Double,
    /** Ordinary income created (tax-deferred accounts). */
    val ordinaryIncome: Double,
    /** This sale's share of the tax the sales trigger. */
    val estimatedTax: Double,
)

@Serializable
data class CashFundingRow(
    val year: Int,
    val quarter: Int,
    /** The quarter's spending and Medicare premiums. */
    val spending: Double,
    /** Income landing in cash, with any ACA subsidy. */
    val incomeToCash: Double,
    /** How far the reserve was below its target at the quarter's funding. */
    val reserveGap: Double,
    val sales: Double,
    /** The quarter's share of the tax the year's sales add. */
    val estimatedTax: Double,
) {
    val label: String get() = "$year Q$quarter"
}

/** What to do this quarter to fund cash. */
@Serializable
data class QuarterCashFunding(
    val year: Int,
    val quarter: Int,
    /** In the plan's withdrawal order. */
    val sales: List<CashSaleLine>,
    /** Operating first, then the reserve. */
    val transfers: List<CashTransferLine>,
    val taxOnSales: Double,
    /** The estimated-tax installment that pays it, YYYY-MM-DD. */
    val taxDueDate: String? = null,
    val reserveTarget: Double,
    /** Proposed by a quarterly review from actual balances. */
    val fromReview: Boolean = false,
) {
    val label: String get() = "$year Q$quarter"
    val totalSales: Double get() = sales.map { it.amount }.sumLeft()

    companion object {
        /**
         * The funding for [quarter] of the projection's first year, or null when cash management is off or
         * there's nothing to fund. [reserveGap] null measures the gap from today's balances.
         */
        fun build(inputs: ProjectionInputs, projection: ProjectionResponse, quarter: Int, reserveGap: Double? = null): QuarterCashFunding? {
            val inp = inputs.splittingCashFunds()
            val year = projection.startYear
            val yp = projection.annual.firstOrNull { it.year == year } ?: return null
            val funding = yp.cashFunding ?: return null
            val qp = projection.quarterly.firstOrNull { it.quarter == quarter } ?: return null
            val buffer = CashBuffer.make(inp.accounts, inp.cashDesignations) ?: return null

            val byId = LinkedHashMap<String, Account>().apply { for (a in inp.accounts) if (a.id !in this) put(a.id, a) }
            val lineTax = annualTaxBySale(inp, yp)
            val annualAmount = LinkedHashMap<String, Double>()
            for (w in yp.withdrawalSources) annualAmount[w.accountId] = (annualAmount[w.accountId] ?: 0.0) + w.amount

            val sales = qp.withdrawals.mapNotNull { w ->
                val account = byId[w.accountId]
                if (w.amount <= 0.005 || account == null) return@mapNotNull null
                val total = annualAmount[w.accountId] ?: 0.0
                val share = if (total > 0) w.amount / total else 0.0
                val gain = if (account.category == AccountCategory.Taxable) {
                    w.amount * WithdrawalPlanning.gainFraction(account.currentBalance, account.costBasis ?: account.currentBalance)
                } else {
                    0.0
                }
                CashSaleLine(
                    w.accountId, w.accountName, w.category, w.amount, round2(gain),
                    if (account.category == AccountCategory.TaxDeferred) w.amount else 0.0,
                    round2((lineTax[w.accountId] ?: 0.0) * share),
                )
            }

            val transfer = funding.quarterSales.getOrElse(quarter - 1) { 0.0 }
            val reserveTarget = inp.cash.reserveTarget(yp.spending)
            val balances = inp.accounts.map { it.currentBalance }
            val today = buffer.balances(balances)
            val gap = reserveGap ?: (reserveTarget - today.reserve)
            val toReserve = if (buffer.reserveInOperating) 0.0 else mn(transfer, mx(gap, 0.0))
            var move = 0.0
            if (reserveGap == null) {
                val bills = (yp.spending + yp.medicarePremiums + yp.irmaaSurcharge + yp.taxes - yp.incomeToOperating) / 4
                move = CashBuffer.rebalance(
                    today.operating + transfer - toReserve, today.reserve + toReserve,
                    mx(bills, 0.0) * mx(inp.cash.operatingBufferQuarters, 0.0), reserveTarget, funding.reserveDeferred)
            }
            val transfers = buffer.transferLines(inp.accounts, balances, transfer - toReserve, toReserve, move)
            if (sales.isEmpty() && transfers.isEmpty()) return null
            val payments = projection.estimatedTaxes.payments
            return QuarterCashFunding(
                year, quarter, sales, transfers,
                taxOnSales = round2(sales.map { it.estimatedTax }.sumLeft()),
                taxDueDate = payments.getOrNull(quarter - 1)?.dueDate,
                reserveTarget = round2(reserveTarget),
            )
        }

        /** The year's tax the withdrawals add, by account, shared by the taxable income each creates. */
        fun annualTaxBySale(inputs: ProjectionInputs, yp: YearProjection): Map<String, Double> {
            val byId = LinkedHashMap<String, Account>().apply { for (a in inputs.accounts) if (a.id !in this) put(a.id, a) }
            val deferred = yp.withdrawalSources.filter { it.category == AccountCategory.TaxDeferred }.map { it.amount }.sumLeft()
            val without = TaxEngine.compute(
                TaxInput(
                    year = yp.year, filingStatus = inputs.profile.filingStatus, inflationRate = inputs.assumptions.inflationRate,
                    seniors65Plus = ProjectionEngine.seniors65Plus(inputs.profile, inputs.profile.filingStatus, yp.year),
                    ordinaryIncome = mx(yp.tax.ordinaryIncome - deferred, 0.0),
                    qualifiedDividends = yp.tax.qualifiedDividends, longTermCapitalGains = 0.0,
                    socialSecurityBenefits = yp.tax.socialSecurityBenefits, state = inputs.profile.state,
                    earlyWithdrawalPenalty = 0.0,
                ),
                inputs.taxTables,
            )
            val salesTax = mx(yp.tax.totalTax - without.totalTax, 0.0)
            val weights = LinkedHashMap<String, Double>()
            for (w in yp.withdrawalSources) {
                val add = when (w.category) {
                    AccountCategory.TaxDeferred -> w.amount
                    AccountCategory.Taxable -> {
                        val account = byId[w.accountId] ?: continue
                        w.amount * WithdrawalPlanning.gainFraction(account.currentBalance, account.costBasis ?: account.currentBalance)
                    }
                    AccountCategory.TaxFree, AccountCategory.Other -> 0.0
                }
                weights[w.accountId] = (weights[w.accountId] ?: 0.0) + add
            }
            val total = weights.values.sumLeft()
            if (total <= 0) return emptyMap()
            return weights.mapValues { salesTax * it.value / total }
        }
    }
}

object CashFundingSchedule {
    /** Every projected quarter's bills, income, reserve gap, sales and their tax; empty with cash off. */
    fun rows(inputs: ProjectionInputs, projection: ProjectionResponse): List<CashFundingRow> =
        projection.annual.flatMap { yp ->
            val funding = yp.cashFunding ?: return@flatMap emptyList()
            val salesTax = QuarterCashFunding.annualTaxBySale(inputs, yp).values.sumLeft()
            val yearSales = funding.quarterSales.sumLeft()
            (1..4).map { q ->
                val sales = funding.quarterSales.getOrElse(q - 1) { 0.0 }
                CashFundingRow(
                    year = yp.year, quarter = q,
                    spending = round2((yp.spending + yp.medicarePremiums + yp.irmaaSurcharge) / 4),
                    incomeToCash = round2(yp.incomeToCash / 4),
                    reserveGap = funding.quarterReserveGaps.getOrElse(q - 1) { 0.0 },
                    sales = sales,
                    estimatedTax = if (yearSales > 0) round2(salesTax * sales / yearSales) else 0.0,
                )
            }
        }
}
