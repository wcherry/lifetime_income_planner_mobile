package dev.williamcherry.lifetimeincome.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.williamcherry.lifetimeincome.engine.AccountType
import dev.williamcherry.lifetimeincome.engine.CalendarDate
import dev.williamcherry.lifetimeincome.engine.CashDesignation
import dev.williamcherry.lifetimeincome.engine.CashFundingTiming
import dev.williamcherry.lifetimeincome.engine.CashGoal
import dev.williamcherry.lifetimeincome.engine.CashPlan
import dev.williamcherry.lifetimeincome.engine.CashPolicy
import dev.williamcherry.lifetimeincome.engine.GoalProgress
import dev.williamcherry.lifetimeincome.engine.GoalStatus
import dev.williamcherry.lifetimeincome.engine.canReceiveIncomeDeposit
import dev.williamcherry.lifetimeincome.engine.cashFraction
import dev.williamcherry.lifetimeincome.engine.holdsCashFund
import dev.williamcherry.lifetimeincome.engine.isCash
import dev.williamcherry.lifetimeincome.engine.isSpendableCash
import dev.williamcherry.lifetimeincome.engine.issues
import dev.williamcherry.lifetimeincome.engine.newId

// Cash management (the Mac app's Cash/CashView.swift): the reserve and quarterly funding, the roles of the cash
// accounts, where income lands, and savings goals. Balances and rates are edited on the Accounts screen.

/** The Plan tab's one-line summary of the cash settings. */
fun cashSummary(plan: CashPlan): String {
    val p = plan.policy
    val parts = mutableListOf<String>()
    parts += when {
        !p.enabled -> "Off"
        p.reserveMonths > 0 && p.reserveFixedAmount > 0 ->
            "Reserve ${fieldText(p.reserveMonths)} months or ${money(p.reserveFixedAmount)}"
        p.reserveMonths > 0 -> "Reserve ${fieldText(p.reserveMonths)} months"
        p.reserveFixedAmount > 0 -> "Reserve ${money(p.reserveFixedAmount)}"
        else -> "Bills paid from cash, no reserve"
    }
    if (plan.goals.isNotEmpty()) parts += "${plan.goals.size} goal${if (plan.goals.size == 1) "" else "s"}"
    return parts.joinToString(" · ")
}

/** One savings goal being edited. */
private class GoalDraft(val original: CashGoal) {
    var name by mutableStateOf(original.name)
    val target = NumberDraft(original.targetAmount.takeIf { it > 0 }, range = 0.0..1e10)
    val date = DateDraft(original.targetDate)
    val saved = NumberDraft(original.savedAmount, range = 0.0..1e10)
    val monthly = NumberDraft(original.monthlyContribution, range = 0.0..1e10)

    val nameError: String?
        get() = when {
            name.isBlank() -> "Required"
            name.length > 120 -> "At most 120 characters"
            else -> null
        }
    val targetError: String? get() = target.error ?: if ((target.value ?: 0.0) <= 0) "Above zero" else null
    val valid: Boolean get() = nameError == null && targetError == null && date.error == null && saved.error == null && monthly.error == null

    fun goal(): CashGoal = original.copy(
        name = name.trim(), targetAmount = target.value!!, targetDate = date.value!!,
        savedAmount = saved.value!!, monthlyContribution = monthly.value!!,
    )
}

@Composable
fun CashEditor(session: PlanSession, nav: Navigator) {
    val doc = session.document ?: return
    val saved = doc.cashPlan
    val p = saved.policy
    val today = session.today
    val accounts = doc.accountsWithCashHoldings
    val cashAccounts = accounts.filter { it.isCash }
    val fundAccounts = accounts.filter { it.holdsCashFund }
    val income = doc.income

    var enabled by remember { mutableStateOf(p.enabled) }
    val months = remember { NumberDraft(p.reserveMonths, range = 0.0..120.0) }
    val fixed = remember { NumberDraft(p.reserveFixedAmount, range = 0.0..100_000_000.0) }
    val buffer = remember { NumberDraft(p.operatingBufferQuarters, range = 0.0..40.0) }
    val penalty = remember { NumberDraft(p.cdPenaltyMonths, range = 0.0..60.0) }
    var rebuild by remember { mutableStateOf(p.reserveRebuildQuarters.coerceIn(CashPolicy.ReserveRebuildRange)) }
    var timing by remember { mutableStateOf(p.fundingTiming) }

    // Each account's role as shown: cash accounts default to their type's role, cash funds to invested (null).
    val roles = remember {
        mutableStateMapOf<String, CashDesignation?>().apply {
            for (a in cashAccounts + fundAccounts) put(a.id, saved.designation(a))
        }
    }
    val maturities = remember {
        cashAccounts.filter { it.accountType == AccountType.Cd }
            .associate { it.id to DateDraft(saved.maturityDate(it.id), required = false) }
    }
    val yields = remember {
        // A fund already used as cash shows its saved yield; one that isn't starts from its holdings' yield, as on the Mac.
        fundAccounts.associate { a ->
            val rate = if (saved.designation(a) != null) saved.accountDetails.firstOrNull { it.accountId == a.id }?.cashRate
            else doc.cashFundYield(a.id)
            a.id to NumberDraft(rate, required = false, range = 0.0..30.0)
        }
    }
    // An account that can no longer take deposits reads as operating cash, as on the Mac.
    fun depositTargets() = accounts.filter { canReceiveIncomeDeposit(it) && roles[it.id] != CashDesignation.Operating }
    val initialDeposits = remember {
        val targets = depositTargets().map { it.id }.toSet()
        income.associate { s -> s.id to saved.depositAccount(s.id)?.takeIf { it in targets } }
    }
    val deposits = remember { mutableStateMapOf<String, String?>().apply { putAll(initialDeposits) } }
    val goals = remember { mutableStateListOf<GoalDraft>().apply { saved.goals.forEach { add(GoalDraft(it)) } } }
    var confirmOff by remember { mutableStateOf(false) }

    val valid = listOf(months, fixed, buffer, penalty).all { it.error == null } &&
        maturities.values.all { it.error == null } &&
        fundAccounts.all { roles[it.id] == null || yields.getValue(it.id).error == null } &&
        goals.all { it.valid }

    fun build(): CashPlan {
        var plan = saved.copy(
            policy = CashPolicy(
                reserveMonths = months.value!!, reserveFixedAmount = fixed.value!!, enabled = enabled,
                cdPenaltyMonths = penalty.value!!, operatingBufferQuarters = buffer.value!!, fundingTiming = timing,
                reserveRebuildQuarters = rebuild,
            ),
            goals = goals.map { it.goal() },
        )
        // Only what changed is written, so an untouched plan saves back as it was.
        for (a in cashAccounts + fundAccounts) {
            val role = roles[a.id]
            if (role != saved.designation(a)) {
                plan = plan.updatingDetail(a.id) { d ->
                    d.copy(designation = role, cashRate = if (a.holdsCashFund && role == null) null else d.cashRate)
                }
            }
        }
        for ((id, draft) in maturities) {
            if (draft.value != saved.maturityDate(id)) plan = plan.updatingDetail(id) { it.copy(maturityDate = draft.value) }
        }
        for (a in fundAccounts) {
            if (roles[a.id] == null) continue
            val rate = yields.getValue(a.id).value
            if (rate != plan.accountDetails.firstOrNull { it.accountId == a.id }?.cashRate) {
                plan = plan.updatingDetail(a.id) { it.copy(cashRate = rate) }
            }
        }
        for (s in income) {
            val target = deposits[s.id]
            if (target != initialDeposits[s.id]) plan = plan.settingDeposit(s.id, target)
        }
        return plan
    }

    EditorScreen("Cash management", nav, valid, onSave = {
        val plan = build()
        if (plan.issues.isEmpty() && (doc.hasCashPlan || plan != CashPlan.Empty)) session.edit { it.withCashPlan(plan) }
    }) {
        SwitchRow("Pay bills from cash, funded quarterly", enabled, { enabled = it },
                  "Cash accounts pay the bills and are refilled each quarter by selling other assets, following " +
                      "your withdrawal strategy. Off, cash accounts are ordinary taxable accounts in the drawdown order.")
        if (enabled) {
            SectionTitle("Reserve & funding")
            NumberField("Reserve target", months, suffix = "months",
                        hint = "Months of that year's spending to keep in cash. 0 for no months-based target.")
            NumberField("Reserve target", fixed, prefix = "$",
                        hint = "A fixed minimum. The larger of the two targets applies; 0 for both turns the reserve off.")
            NumberField("Operating buffer", buffer, suffix = "quarters",
                        hint = "Each quarterly funding leaves this many quarters of bills in operating cash. 1 funds the next quarter.")
            Picker("Rebuild the reserve", CashPolicy.ReserveRebuildRange.toList(), rebuild, ::reserveRebuildLabel) { rebuild = it }
            Hint("When the reserve is far below its target, each quarter's sales top it up by at most the target " +
                     "divided by this many quarters, so one large sale is spread out.")
            NumberField("CD early-withdrawal penalty", penalty, suffix = "months",
                        hint = "Months of interest. A CD that hasn't matured counts as cash net of this. 0 counts it in full.")
            Picker("Funding timing", CashFundingTiming.entries, timing, { it.label }) { timing = it }
            Hint("Sales that fund cash are taxed like any other withdrawal. Income above the bills is reinvested.")
        }

        if (cashAccounts.isNotEmpty() || (enabled && fundAccounts.isNotEmpty())) {
            SectionTitle("Cash accounts")
            for (a in cashAccounts) {
                Text(a.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
                Hint("${a.accountType.label} · ${money(a.currentBalance)} at ${fieldText(a.expectedRoi)}%")
                if (a.isSpendableCash && enabled) {
                    Picker("Role", CashDesignation.entries, roles[a.id] ?: CashDesignation.Reserve, { it.label }) { roles[a.id] = it }
                }
                maturities[a.id]?.let { DateField("Matures", it, hint = "Leave empty if it has no maturity date.") }
            }
            if (enabled) {
                for (a in fundAccounts) {
                    Text("${a.name} cash fund", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
                    Hint("${money(a.currentBalance * a.cashFraction)} in an investment account")
                    Picker("Use as", listOf<CashDesignation?>(null) + CashDesignation.entries, roles[a.id],
                           { it?.label ?: "Invested (not used as cash)" }) { roles[a.id] = it }
                    if (roles[a.id] != null) {
                        NumberField("Cash fund yield", yields.getValue(a.id), suffix = "%",
                                    hint = "The rest of the account stays invested at a return that keeps its overall rate the same.")
                    }
                }
                val anyCash = cashAccounts.any { it.isSpendableCash } || fundAccounts.any { roles[it.id] != null }
                if (anyCash && roles.values.none { it == CashDesignation.Operating }) {
                    Hint("No account is set to Operating, so the largest cash account pays the bills.")
                }
            }
            Hint("Balances and rates are edited on the Accounts screen.")
        }

        val targets = depositTargets()
        if (enabled && income.isNotEmpty() && targets.isNotEmpty()) {
            SectionTitle("Where income is deposited")
            for (s in income) {
                val current = deposits[s.id]?.takeIf { id -> targets.any { it.id == id } }
                Picker(s.name, listOf<String?>(null) + targets.map { it.id }, current,
                       { id -> id?.let { i -> targets.first { it.id == i }.name } ?: "Operating cash" }) { deposits[s.id] = it }
            }
            Hint("Income lands in operating cash and pays the bills unless set here. Paid into a reserve account, it moves " +
                     "to operating at the next funding. Paid into a brokerage account, it's invested, so more is sold.")
        }

        SectionTitle("Savings goals")
        if (goals.isEmpty()) Hint("Set money aside for a known expense, such as a roof, a trip, or a car.")
        for (g in goals) GoalCard(g, today, onRemove = { goals.remove(g) })
        OutlinedButton(onClick = {
            goals.add(GoalDraft(CashGoal(id = newId(), name = "", targetAmount = 0.0, targetDate = today.addingMonths(12))))
        }) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Text("Add goal")
        }

        if (doc.hasCashPlan) {
            Spacer(Modifier.height(24.dp))
            TextButton(onClick = { confirmOff = true }) { Text("Turn off cash management", color = MaterialTheme.colorScheme.error) }
        }
    }

    if (confirmOff) {
        AlertDialog(
            onDismissRequest = { confirmOff = false },
            title = { Text("Turn off cash management?") },
            text = { Text("This removes the reserve, account roles, maturity dates, income deposits and savings goals.") },
            confirmButton = {
                TextButton(onClick = { confirmOff = false; session.edit { it.withCashPlan(null) }; nav.pop() }) { Text("Turn off") }
            },
            dismissButton = { TextButton(onClick = { confirmOff = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun GoalCard(g: GoalDraft, today: CalendarDate, onRemove: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp),
         colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    FormField("Goal", g.name, { g.name = it }, error = g.nameError, placeholder = "e.g. New roof")
                }
                IconButton(onClick = onRemove) { Icon(Icons.Filled.Delete, contentDescription = "Remove goal") }
            }
            FormField("Target", g.target.text, { g.target.text = it }, error = g.targetError, prefix = "$",
                      keyboard = androidx.compose.ui.text.input.KeyboardType.Decimal)
            DateField("Target date", g.date)
            NumberField("Saved so far", g.saved, prefix = "$")
            NumberField("Monthly contribution", g.monthly, prefix = "$")
            if (g.valid) GoalStatusLine(GoalProgress.of(g.goal(), today))
        }
    }
}

@Composable
private fun GoalStatusLine(progress: GoalProgress) {
    LinearProgressIndicator(progress = { progress.fraction.toFloat() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    val (text, warn) = when (progress.status) {
        GoalStatus.Funded -> "Fully funded" to false
        GoalStatus.OnTrack -> "On track, funded ${progress.projectedFundedDate?.entryText ?: "by the target date"}" to false
        GoalStatus.Behind -> "Behind: save ${money(progress.requiredMonthly)} a month to finish on time" to true
        GoalStatus.Overdue -> "The target date has passed" to true
    }
    Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp),
         color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
         modifier = Modifier.padding(bottom = 4.dp))
}
