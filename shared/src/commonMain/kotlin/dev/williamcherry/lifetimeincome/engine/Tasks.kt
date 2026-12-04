package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlin.math.floor

// Task lists (Execution/Tasks.swift): this quarter's and year's to-dos, derived
// from the projection. Content is never stored, only which keys are checked off.

@Serializable
enum class PlanTaskCategory {
    @SerialName("withdrawal") Withdrawal,
    @SerialName("estimated_tax") EstimatedTax,
    @SerialName("roth_conversion") RothConversion,
    @SerialName("rmd") Rmd,
    @SerialName("aca_renewal") AcaRenewal,
    @SerialName("regulatory") Regulatory,
    @SerialName("cash_sale") CashSale,
    @SerialName("cash_transfer") CashTransfer,
}

/** Something a task can open: a stock sale from [accountId] aiming to leave [netCash] after tax. */
data class StockSaleAction(val accountId: String, val netCash: Double)

@Serializable
data class PlanTask(
    /** Stable: kind + period (+ account), so a completion survives regeneration. */
    val key: String,
    val category: PlanTaskCategory,
    val title: String,
    val detail: String,
    val period: String,
    val completed: Boolean = false,
    @Transient val action: StockSaleAction? = null,
)

data class TaskContext(
    val currentYear: Int,
    val currentYearProjection: YearProjection?,
    val currentQuarterProjection: QuarterProjection?,
    /** This quarter's cash funding; its sales replace the withdrawal tasks. */
    val cashFunding: QuarterCashFunding? = null,
)

object TaskList {
    const val WITHDRAWAL_TASK_THRESHOLD = 100.0

    fun slug(label: String) = label.replace(" ", "-")

    /** `String(format: "%.0f")`: nearest whole number, an exact half to even. */
    fun dollars(value: Double): String {
        val f = floor(value)
        val d = value - f
        val r = when {
            d > 0.5 -> f + 1
            d < 0.5 -> f
            f % 2.0 == 0.0 -> f
            else -> f + 1
        }
        val whole = r.toLong()
        return if (whole == 0L && value < 0) "-0" else whole.toString()
    }

    private fun usd(value: Double) = "$" + dollars(value)

    fun derive(ctx: TaskContext): List<PlanTask> {
        val tasks = mutableListOf<PlanTask>()
        ctx.cashFunding?.let { tasks += cashFundingTasks(it) }

        ctx.currentQuarterProjection?.let { qp ->
            val period = slug(qp.label)
            val withdrawals = if (ctx.cashFunding == null) qp.withdrawals else emptyList()
            for (w in withdrawals) {
                if (w.amount <= WITHDRAWAL_TASK_THRESHOLD) continue
                tasks += PlanTask("withdrawal:$period:${w.accountId}", PlanTaskCategory.Withdrawal,
                                  "Take a ${usd(w.amount)} withdrawal from ${w.accountName}",
                                  "Planned for ${qp.label}.", qp.label)
            }
            if (qp.estimatedTax > 0) {
                tasks += PlanTask("estimated_tax:$period", PlanTaskCategory.EstimatedTax,
                                  "Pay ${qp.label} estimated taxes: ${usd(qp.estimatedTax)}",
                                  "Based on this quarter's projected tax liability.", qp.label)
            }
        }

        ctx.currentYearProjection?.let { yp ->
            val year = ctx.currentYear
            if (yp.rothConversion > 0) {
                tasks += PlanTask("roth_conversion:$year", PlanTaskCategory.RothConversion,
                                  "Convert ${usd(yp.rothConversion)} to Roth this year", "Planned for $year.", "$year")
            }
            if (yp.rmdAmount > 0) {
                tasks += PlanTask("rmd:$year", PlanTaskCategory.Rmd,
                                  "Take your ${usd(yp.rmdAmount)} required minimum distribution",
                                  "Due by December 31, $year.", "$year")
            }
            if (yp.aca.eligible && yp.aca.benchmarkPremium > 0) {
                tasks += PlanTask("aca_renewal:$year", PlanTaskCategory.AcaRenewal, "Renew your ACA marketplace coverage",
                                  "Confirm your plan and income estimate for open enrollment.", "$year")
            }
            for (m in yp.milestones) {
                if (!m.isRegulatory) continue
                tasks += PlanTask("milestone:$year:${slug(m.label)}", PlanTaskCategory.Regulatory, m.label, m.detail, "$year")
            }
        }
        return tasks
    }

    /** One task per sale, one per transfer, then the tax on the sales. */
    fun cashFundingTasks(funding: QuarterCashFunding): List<PlanTask> {
        val label = funding.label
        val period = slug(label) + if (funding.fromReview) ":review" else ""
        val tasks = mutableListOf<PlanTask>()
        val destination = funding.transfers.firstOrNull()?.accountName ?: "cash"
        for (sale in funding.sales) {
            if (sale.amount <= WITHDRAWAL_TASK_THRESHOLD) continue
            val tax = if (sale.estimatedTax >= 1) " (≈${usd(sale.estimatedTax)} tax)" else ""
            var action: StockSaleAction? = null
            val detail = when (sale.category) {
                AccountCategory.Taxable -> {
                    action = StockSaleAction(sale.accountId, round2(sale.amount - sale.estimatedTax))
                    "Funds $destination for $label. Choose the holdings in Stock Sales."
                }
                AccountCategory.TaxDeferred -> "A distribution that funds $destination for $label; it is taxed as ordinary income."
                else -> "Funds $destination for $label."
            }
            tasks += PlanTask("cash_sale:$period:${sale.accountId}", PlanTaskCategory.CashSale,
                              "Sell ${usd(sale.amount)} from ${sale.accountName}$tax", detail, label, action = action)
        }
        for (transfer in funding.transfers) {
            if (transfer.amount <= WITHDRAWAL_TASK_THRESHOLD) continue
            val detail = if (transfer.designation == CashDesignation.Reserve) {
                "Tops the reserve back up toward its ${usd(funding.reserveTarget)} target."
            } else {
                "Covers the coming quarter's bills${if (funding.taxOnSales >= 1) " and the tax on the sales" else ""}."
            }
            val from = transfer.fromAccountName?.let { " from $it" } ?: ""
            val fromKey = transfer.fromAccountId?.let { ":from-$it" } ?: ""
            tasks += PlanTask("cash_transfer:$period:${transfer.accountId}$fromKey", PlanTaskCategory.CashTransfer,
                              "Move ${usd(transfer.amount)}$from into ${transfer.accountName}", detail, label)
        }
        if (funding.taxOnSales >= 1) {
            val due = funding.taxDueDate?.let { CalendarDate.parseIso(it) }?.let { " due ${it.entryText}" } ?: ""
            tasks += PlanTask("cash_sale_tax:$period", PlanTaskCategory.EstimatedTax,
                              "Pay ≈${usd(funding.taxOnSales)} of tax on this quarter's sales",
                              "Keep it in $destination from the transfer and pay it with the estimated-tax installment$due. " +
                                  "It's already part of that installment's projected amount.",
                              label)
        }
        return tasks
    }
}

/** A quarter's balance change split into cash flow and implied investment gain. */
data class Reconciliation(
    val totalStartingBalance: Double,
    val totalEndingBalance: Double,
    val netBalanceChange: Double,
    val netCashFlow: Double,
    val impliedInvestmentGain: Double,
) {
    companion object {
        /** [balances] are (starting, ending) pairs. */
        fun reconcile(actualIncome: Double, actualSpending: Double, actualTax: Double,
                      balances: List<Pair<Double, Double>>): Reconciliation {
            val start = balances.map { it.first }.sumLeft()
            val end = balances.map { it.second }.sumLeft()
            val change = end - start
            val flow = actualIncome - actualSpending - actualTax
            return Reconciliation(start, end, change, flow, change - flow)
        }

        fun quarterOfMonth(month: Int) = (month - 1) / 3 + 1
    }
}
