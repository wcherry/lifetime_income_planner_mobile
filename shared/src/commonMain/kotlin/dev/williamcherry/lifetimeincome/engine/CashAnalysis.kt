package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.round

// Cash management read-out derived from a projection run (Cash/CashAnalysis.swift): year-by-year cash against
// the reserve target, goal progress, and alerts. Pure derived data; it never feeds back into the projection.

@Serializable
enum class InsightSeverity {
    @SerialName("low") Low,
    @SerialName("medium") Medium,
    @SerialName("high") High,
}

/** One projection year of the household's cash. */
@Serializable
data class CashYear(
    val year: Int,
    val primaryAge: Int,
    val startingCash: Double,
    val endingCash: Double,
    /** Interest the cash accounts earned on their starting balances. */
    val interest: Double,
    val spending: Double,
    /** The reserve wanted at year end; 0 when no reserve is set. */
    val reserveTarget: Double,
    /** Ending cash less the target (negative is a shortfall). */
    val surplus: Double,
    /** Ending cash in months of this year's spending; null without spending. */
    val monthsOfCoverage: Double?,
) {
    val belowTarget: Boolean get() = reserveTarget > 0 && endingCash < reserveTarget - 0.5
}

@Serializable
data class CashSummary(
    val currentCash: Double,
    /** Part of [currentCash] held as CASH funds inside investment accounts. */
    val heldInInvestments: Double,
    /** Cash in retirement accounts not usable until their owner reaches 59½. Not part of [currentCash]. */
    val notYetAccessible: Double,
    /** Value given up by counting unmatured CDs net of their early-withdrawal penalty. */
    val certificateHaircut: Double,
    /** Cash set aside for goals. */
    val earmarked: Double,
    val availableCash: Double,
    val reserveTarget: Double,
    /** Current cash as a share of the target, capped at 1; null without a target. */
    val fundedFraction: Double?,
    /** Months the current cash covers at the current year's spending. */
    val runwayMonths: Double?,
    val firstYearBelowTarget: Int?,
    /** First year the cash accounts run dry after holding cash. */
    val cashDepletionYear: Int?,
    /** Whether cash is run as a spending buffer funded quarterly. */
    val fundingEnabled: Boolean = false,
    val operatingCash: Double = 0.0,
    val reserveCash: Double = 0.0,
    /** The quarter's bills net of income, times the operating buffer. */
    val operatingTarget: Double = 0.0,
    /** Sales planned for the current quarter. */
    val salesThisQuarter: Double = 0.0,
    /** First year the portfolio can't fund the bills, so the reserve is spent. */
    val firstUnfundedYear: Int? = null,
    /** Cash counting toward the reserve: all cash, or with funding on, the reserve accounts (or operating). */
    val reserveHeld: Double = 0.0,
)

/** A CD's face value, what it's worth if cashed today, and when it matures. */
@Serializable
data class CertificateNote(
    val accountId: String,
    val name: String,
    val balance: Double,
    val valueIfCashedToday: Double,
    val maturityDate: CalendarDate?,
) {
    val hasMatured: Boolean get() = valueIfCashedToday >= balance
}

@Serializable
enum class CashAlertKind {
    @SerialName("reserve_below_target") ReserveBelowTarget,
    @SerialName("no_cash_accounts") NoCashAccounts,
    @SerialName("projected_shortfall") ProjectedShortfall,
    @SerialName("cash_depleted") CashDepleted,
    @SerialName("maturing") Maturing,
    @SerialName("idle_cash") IdleCash,
    @SerialName("over_earmarked") OverEarmarked,
    @SerialName("goal_behind") GoalBehind,
    @SerialName("funding_due") FundingDue,
    @SerialName("operating_low") OperatingLow,
    @SerialName("sales_exceed_assets") SalesExceedAssets,
}

@Serializable
data class CashAlert(
    val kind: CashAlertKind,
    val severity: InsightSeverity,
    val title: String,
    val message: String,
    /** Distinguishes several alerts of one kind (an account or goal id). */
    val subject: String? = null,
) {
    val id: String get() = kind.name + (subject?.let { ":$it" } ?: "")
}

@Serializable
data class CashAnalysis(
    val summary: CashSummary,
    val years: List<CashYear>,
    val goals: List<GoalProgress>,
    val certificates: List<CertificateNote>,
    /** Highest severity first. */
    val alerts: List<CashAlert>,
) {
    companion object {
        /** A maturity within this many days is called out. */
        const val MATURITY_WARNING_DAYS = 90
        /** Cash above this multiple of the reserve target is "idle". */
        const val IDLE_CASH_MULTIPLE = 1.5
        /** A sale smaller than this isn't worth an alert. */
        const val FUNDING_ALERT_THRESHOLD = 100.0

        fun build(inputs: ProjectionInputs, response: ProjectionResponse, plan: CashPlan, today: CalendarDate): CashAnalysis {
            val accounts = inputs.accounts.applying(plan.accountDetails)
            val policy = plan.policy
            val cashAccounts = accounts.filter { it.isCash }
            val cashIds = cashAccounts.map { it.id }.toSet()
            val rates = HashMap<String, Double>().apply { for (a in cashAccounts) if (a.id !in this) put(a.id, a.expectedRoi) }

            val primaryFreeYear = Regulations.milestoneYear(inputs.profile.dateOfBirth, Regulations.PENALTY_FREE_AGE_MONTHS)
            val spouseFreeYear = inputs.profile.spouseDateOfBirth?.let {
                Regulations.milestoneYear(it, Regulations.PENALTY_FREE_AGE_MONTHS)
            }
            val byId = HashMap<String, Account>().apply { for (a in accounts) if (a.id !in this) put(a.id, a) }

            val years = response.annual.map { yp ->
                // Cash accounts plus the cash funds inside accounts that can use them.
                fun usable(row: YearAccountBalance, balance: Double): Double {
                    val account = byId[row.accountId] ?: return 0.0
                    if (!isCashAccessible(account, yp.year, primaryFreeYear, spouseFreeYear)) return 0.0
                    return account.usableCash(balance, yp.year, policy)
                }
                val start = yp.accountBalances.map { usable(it, it.startingBalance) }.sumLeft()
                val end = yp.accountBalances.map { usable(it, it.endingBalance) }.sumLeft()
                val cashRows = yp.accountBalances.filter { it.accountId in cashIds }
                // With cash management on, the projection tracked the interest earned on the quarterly balances.
                val interest = yp.cashFunding?.interest
                    ?: cashRows.map { it.startingBalance * (rates[it.accountId] ?: 0.0) / 100 }.sumLeft()
                val target = policy.reserveTarget(yp.spending)
                CashYear(
                    year = yp.year, primaryAge = yp.primaryAge,
                    startingCash = round2(start), endingCash = round2(end), interest = round2(interest),
                    spending = yp.spending, reserveTarget = round2(target), surplus = round2(end - target),
                    monthsOfCoverage = if (yp.spending > 0) round2(end / (yp.spending / 12)) else null,
                )
            }

            val currentYear = response.currentYear
            var currentCash = 0.0
            var heldInInvestments = 0.0
            var notYetAccessible = 0.0
            var certificateHaircut = 0.0
            val certificates = mutableListOf<CertificateNote>()
            for (account in accounts) {
                val cash = account.usableCash(account.currentBalance, currentYear, policy, today)
                if (account.accountType == AccountType.Cd) {
                    certificates += CertificateNote(account.id, account.name, round2(account.currentBalance), round2(cash),
                                                    account.maturityDate)
                    certificateHaircut += account.currentBalance - cash
                }
                if (isCashAccessible(account, currentYear, primaryFreeYear, spouseFreeYear)) {
                    currentCash += cash
                    if (!account.isCash) heldInInvestments += cash
                } else {
                    notYetAccessible += cash
                }
            }
            val spendingNow = response.annual.firstOrNull()?.spending ?: 0.0
            val targetNow = policy.reserveTarget(spendingNow)
            val goals = plan.goals.map { GoalProgress.of(it, today) }
            val earmarked = plan.goals.map { it.savedAmount }.sumLeft()

            val firstBelow = years.firstOrNull { it.belowTarget }?.year
            val depletion = if (currentCash > 0) years.firstOrNull { it.endingCash <= 0.5 }?.year else null

            var summary = CashSummary(
                currentCash = round2(currentCash),
                heldInInvestments = round2(heldInInvestments),
                notYetAccessible = round2(notYetAccessible),
                certificateHaircut = round2(certificateHaircut),
                earmarked = round2(earmarked),
                availableCash = round2(currentCash - earmarked),
                reserveTarget = round2(targetNow),
                fundedFraction = if (targetNow > 0) mn(currentCash / targetNow, 1.0) else null,
                runwayMonths = if (spendingNow > 0) round2(currentCash / (spendingNow / 12)) else null,
                firstYearBelowTarget = firstBelow,
                cashDepletionYear = depletion,
                reserveHeld = round2(currentCash),
            )
            summary = fundingFacts(summary, response, plan, accounts, today)
            return CashAnalysis(summary, years, goals, certificates, alerts(summary, policy, cashAccounts, plan, goals, today))
        }

        /** The cash-buffer figures: balances by role, operating target, this quarter's sales, first unfunded year. */
        private fun fundingFacts(
            summary: CashSummary, response: ProjectionResponse, plan: CashPlan, unsplit: List<Account>, today: CalendarDate,
        ): CashSummary {
            val (accounts, designations) = unsplit.splittingCashFunds(plan.designations)
            if (!plan.policy.enabled) return summary
            val buffer = CashBuffer.make(accounts, designations) ?: return summary
            val year = today.year
            fun usable(i: Int) = accounts[i].usableCash(accounts[i].currentBalance, year, plan.policy, today)
            val operatingCash = round2(buffer.operating.map(::usable).sumLeft())
            val reserveCash = round2(buffer.reserve.map(::usable).sumLeft())
            var operatingTarget = summary.operatingTarget
            var salesThisQuarter = summary.salesThisQuarter
            response.annual.firstOrNull { it.year == year }?.let { first ->
                val bills = (first.spending + first.medicarePremiums + first.irmaaSurcharge + first.taxes - first.incomeToOperating) / 4
                operatingTarget = round2(mx(bills, 0.0) * mx(plan.policy.operatingBufferQuarters, 0.0))
                val quarter = (today.month - 1) / 3
                first.cashFunding?.quarterSales?.getOrNull(quarter)?.let { salesThisQuarter = it }
            }
            return summary.copy(
                fundingEnabled = true, operatingCash = operatingCash, reserveCash = reserveCash,
                operatingTarget = operatingTarget, salesThisQuarter = salesThisQuarter,
                // With no reserve account, operating cash counts toward the reserve first, as in the funding schedule.
                reserveHeld = if (buffer.reserveInOperating) operatingCash else reserveCash,
                firstUnfundedYear = response.annual.firstOrNull {
                    (it.cashFunding?.reserveDrawn ?: 0.0) > 0.5 || (it.cashFunding != null && it.shortfall > 0.5)
                }?.year,
            )
        }

        /** Swift's `String(format: "$%.0f")`: whole dollars, ties to even, no separators. */
        fun money(value: Double): String {
            val r = round(value)
            return "$" + if (r == 0.0 && value < 0) "-0" else r.toLong().toString()
        }

        fun alerts(
            summary: CashSummary, policy: CashPolicy, cashAccounts: List<Account>, plan: CashPlan,
            goals: List<GoalProgress>, today: CalendarDate,
        ): List<CashAlert> {
            val alerts = mutableListOf<CashAlert>()

            if (policy.hasReserve && cashAccounts.isEmpty() && summary.currentCash <= 0) {
                alerts += CashAlert(CashAlertKind.NoCashAccounts, InsightSeverity.Medium, "No cash accounts",
                    "A cash reserve is set, but there is no savings, checking, money market or CD account to hold it.")
            } else if (summary.reserveTarget > 0 && summary.reserveHeld < summary.reserveTarget - 0.5) {
                val gap = summary.reserveTarget - summary.reserveHeld
                val severe = summary.reserveHeld < summary.reserveTarget / 2
                val what = if (summary.fundingEnabled) "The reserve" else "Cash"
                val next = if (summary.fundingEnabled) " The next quarterly funding tops it up." else ""
                alerts += CashAlert(CashAlertKind.ReserveBelowTarget, if (severe) InsightSeverity.High else InsightSeverity.Medium,
                    "Cash reserve below target",
                    "$what of ${money(summary.reserveHeld)} is ${money(gap)} short of the ${money(summary.reserveTarget)} reserve target.$next")
            } else if (summary.firstYearBelowTarget != null && summary.reserveTarget > 0) {
                alerts += CashAlert(CashAlertKind.ProjectedShortfall, InsightSeverity.Medium, "Reserve projected to fall short",
                    "Cash is projected to end ${summary.firstYearBelowTarget} below the reserve target.")
            }

            summary.cashDepletionYear?.let { year ->
                alerts += CashAlert(CashAlertKind.CashDepleted, InsightSeverity.Medium, "Cash projected to run out",
                    "Cash accounts are projected to be empty by the end of $year.")
            }

            if (summary.fundingEnabled) {
                fundingAlerts(summary, alerts)
            } else if (summary.reserveTarget > 0 && summary.currentCash > summary.reserveTarget * IDLE_CASH_MULTIPLE) {
                val excess = summary.currentCash - summary.reserveTarget
                alerts += CashAlert(CashAlertKind.IdleCash, InsightSeverity.Low, "Cash above reserve target",
                    "${money(excess)} is held above the reserve target and may be earning less than it could elsewhere.")
            }

            if (summary.earmarked > summary.currentCash + 0.5) {
                alerts += CashAlert(CashAlertKind.OverEarmarked, InsightSeverity.Medium, "Goals hold more than your cash",
                    "Goals earmark ${money(summary.earmarked)} but cash is ${money(summary.currentCash)}.")
            }

            for (account in cashAccounts) {
                val maturity = plan.maturityDate(account.id) ?: continue
                val days = daysBetween(today, maturity)
                if (days <= MATURITY_WARNING_DAYS) {
                    val whenText = if (days < 0) "matured on ${maturity.entryText}" else "matures on ${maturity.entryText}"
                    alerts += CashAlert(CashAlertKind.Maturing, if (days < 0) InsightSeverity.Medium else InsightSeverity.Low,
                        "${account.name} ${if (days < 0) "has matured" else "is maturing"}",
                        "${account.name} $whenText. Decide whether to renew or move the funds.", account.id)
                }
            }

            for (p in goals) {
                if (p.status != GoalStatus.Behind && p.status != GoalStatus.Overdue) continue
                val overdue = p.status == GoalStatus.Overdue
                val detail = if (overdue) {
                    "The target date has passed with ${money(p.goal.targetAmount - p.goal.savedAmount)} still to fund."
                } else {
                    "Saving ${money(p.requiredMonthly)} a month is needed to reach ${money(p.goal.targetAmount)} " +
                        "by ${p.goal.targetDate.entryText}."
                }
                alerts += CashAlert(CashAlertKind.GoalBehind, if (overdue) InsightSeverity.High else InsightSeverity.Medium,
                    "${p.goal.name} is ${if (overdue) "overdue" else "behind"}", detail, p.goal.id)
            }

            return alerts.stableSorted { a, b -> b.severity.ordinal.compareTo(a.severity.ordinal) }
        }

        private fun fundingAlerts(summary: CashSummary, alerts: MutableList<CashAlert>) {
            summary.firstUnfundedYear?.let { year ->
                alerts += CashAlert(CashAlertKind.SalesExceedAssets, InsightSeverity.High, "Sales needed exceed available assets",
                    "From $year the portfolio can't fund the bills: the reserve is spent, and then the bills go unpaid.")
            }
            if (summary.salesThisQuarter > FUNDING_ALERT_THRESHOLD) {
                alerts += CashAlert(CashAlertKind.FundingDue, InsightSeverity.Low, "Funding due this quarter",
                    "Sell about ${money(summary.salesThisQuarter)} this quarter to refill cash. " +
                        "The sales and transfers are on the Tasks page.")
            }
            val quarterBills = summary.operatingTarget
            if (quarterBills > 0 && summary.operatingCash < quarterBills - 0.5 && summary.salesThisQuarter <= FUNDING_ALERT_THRESHOLD) {
                alerts += CashAlert(CashAlertKind.OperatingLow, InsightSeverity.Medium, "Operating cash low before next funding",
                    "Operating cash of ${money(summary.operatingCash)} is short of the ${money(quarterBills)} the bills need " +
                        "before the next funding. If the reserve has cash to spare, Tasks lists the move.")
            }
            // Idle: buffer cash beyond what operating and the reserve need.
            val wanted = summary.operatingTarget + summary.reserveTarget
            val excess = summary.operatingCash + summary.reserveCash - wanted
            if (excess > mx(1_000.0, wanted * (IDLE_CASH_MULTIPLE - 1))) {
                alerts += CashAlert(CashAlertKind.IdleCash, InsightSeverity.Low, "Cash above what the plan needs",
                    "${money(excess)} is held above the operating buffer and reserve and may be earning less than " +
                        "it could elsewhere. The plan spends it before selling anything.")
            }
        }

        /** Whole days from [from] to [to]; negative when [to] is earlier. */
        fun daysBetween(from: CalendarDate, to: CalendarDate): Int = (epochDay(to) - epochDay(from)).toInt()

        /** Days since 1970-01-01 in the proleptic Gregorian calendar. */
        private fun epochDay(d: CalendarDate): Long {
            val y = if (d.month <= 2) d.year - 1L else d.year.toLong()
            val era = (if (y >= 0) y else y - 399) / 400
            val yoe = y - era * 400
            val m = d.month.toLong()
            val doy = (153 * (if (m > 2) m - 3 else m + 9) + 2) / 5 + d.day - 1
            val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
            return era * 146_097 + doe - 719_468
        }
    }
}
