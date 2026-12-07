package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Savings goal progress (Cash/CashAnalysis.swift) and the cash plan's checks (PlannerStore/Validation.swift).

@Serializable
enum class GoalStatus {
    @SerialName("funded") Funded,
    @SerialName("on_track") OnTrack,
    @SerialName("behind") Behind,
    @SerialName("overdue") Overdue,
}

@Serializable
data class GoalProgress(
    val goal: CashGoal,
    val fraction: Double,
    val monthsRemaining: Int,
    /** Monthly saving needed to reach the target by its date. */
    val requiredMonthly: Double,
    /** When the planned contribution reaches the target; null with none. */
    val projectedFundedDate: CalendarDate?,
    val status: GoalStatus,
) {
    companion object {
        fun monthsBetween(from: CalendarDate, to: CalendarDate): Int {
            var months = (to.year - from.year) * 12 + (to.month - from.month)
            if (to.day < from.day) months -= 1
            return maxOf(months, 0)
        }

        fun of(goal: CashGoal, today: CalendarDate): GoalProgress {
            val target = mx(goal.targetAmount, 0.0)
            val remaining = mx(target - goal.savedAmount, 0.0)
            val months = monthsBetween(today, goal.targetDate)
            val required = if (months > 0) remaining / months else remaining
            val contribution = mx(goal.monthlyContribution, 0.0)
            val fundedDate = if (remaining > 0 && contribution > 0) {
                today.addingMonths(kotlin.math.ceil(remaining / contribution).toInt())
            } else null
            val status = when {
                remaining <= 0.005 -> GoalStatus.Funded
                goal.targetDate <= today -> GoalStatus.Overdue
                contribution * months >= remaining - 0.005 -> GoalStatus.OnTrack
                else -> GoalStatus.Behind
            }
            return GoalProgress(
                goal, if (target > 0) mn(goal.savedAmount / target, 1.0) else 1.0, months, round2(required), fundedDate, status,
            )
        }
    }
}

/** What stops the Mac app saving this plan, as sentences; empty when it can be saved. */
val CashPlan.issues: List<String>
    get() = buildList {
        if (policy.reserveMonths !in 0.0..120.0) add("Reserve months must be between 0 and 120.")
        if (policy.cdPenaltyMonths !in 0.0..60.0) add("CD penalty must be between 0 and 60 months.")
        if (policy.reserveFixedAmount !in 0.0..100_000_000.0) add("Reserve amount must be between 0 and 100,000,000.")
        for (goal in goals) {
            val name = goal.name.trim()
            if (name.isEmpty()) add("Goal name is required.")
            if (goal.name.length > 120) add("Goal name must be at most 120 characters.")
            val label = if (name.isEmpty()) "A goal" else "“$name”"
            if (goal.targetAmount <= 0) add("$label needs a target above zero.")
            if (goal.savedAmount < 0) add("$label saved amount cannot be negative.")
            if (goal.monthlyContribution < 0) add("$label monthly contribution cannot be negative.")
        }
    }
