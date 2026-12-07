package dev.williamcherry.lifetimeincome.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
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
import dev.williamcherry.lifetimeincome.engine.CashAlert
import dev.williamcherry.lifetimeincome.engine.CashDesignation
import dev.williamcherry.lifetimeincome.engine.CashFundingRow
import dev.williamcherry.lifetimeincome.engine.CashFundingSchedule
import dev.williamcherry.lifetimeincome.engine.CertificateNote
import dev.williamcherry.lifetimeincome.engine.InsightSeverity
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

// MARK: Status (the read-out at the top of the Mac's Cash page)

/** Cash on hand, alerts, the quarterly funding schedule, CDs and goals, for the saved cash plan. */
@Composable
fun CashStatus(session: PlanSession, nav: Navigator) {
    val doc = session.document ?: return
    val results = session.results
    SubScreen("Cash", onBack = nav::pop, actions = {
        TextButton(onClick = { nav.push(Screen.Cash) }) { Text("Edit") }
    }) { padding ->
        if (results == null) {
            Column(Modifier.padding(padding).padding(screenPadding)) {
                EmptyState("Add your profile to see your cash: birth dates, filing status, state and planning age.",
                           "Enter profile") { nav.push(Screen.Profile) }
            }
            return@SubScreen
        }
        val analysis = results.cash
        val s = analysis.summary
        val plan = doc.cashPlan
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(screenPadding)) {
            SectionTitle("Cash on hand")
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    if (results.inputs.accounts.none { it.cashFraction > 0 }) {
                        Hint("No cash yet. Add a savings, checking, money market, or CD account on the Accounts screen, " +
                                 "or CASH holdings in a brokerage account on the Mac.")
                    }
                    if (s.fundingEnabled) {
                        ValueRow("Operating", money(s.operatingCash))
                        ValueRow("Reserve", money(s.reserveCash))
                        ValueRow("Cash accounts combined", money(s.operatingCash + s.reserveCash))
                        if (s.operatingTarget > 0) ValueRow("Operating target (bills until the next funding)", money(s.operatingTarget))
                    }
                    ValueRow(if (s.fundingEnabled) "All cash" else "Cash", money(s.currentCash), emphasized = true)
                    if (s.heldInInvestments > 0) ValueRow("  of which CASH funds in investment accounts", money(s.heldInInvestments))
                    if (s.certificateHaircut > 0) ValueRow("  CD early-withdrawal penalty deducted", money(s.certificateHaircut))
                    if (s.notYetAccessible > 0) ValueRow("Cash in retirement accounts (usable after 59½)", money(s.notYetAccessible))
                    if (s.earmarked > 0) {
                        ValueRow("Set aside for goals", money(s.earmarked))
                        ValueRow("Available", money(s.availableCash))
                    }
                    if (s.reserveTarget > 0) {
                        ValueRow("Reserve target", money(s.reserveTarget))
                        val funded = if (s.fundingEnabled) minOf(s.reserveHeld / s.reserveTarget, 1.0) else s.fundedFraction
                        if (funded != null) {
                            LinearProgressIndicator(progress = { funded.toFloat() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                            Text("${if (s.fundingEnabled) "Reserve " else ""}${kotlin.math.round(funded * 100).toInt()}% funded",
                                 style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                    s.runwayMonths?.let { ValueRow("Covers", "${decimal(it, if (it % 1.0 == 0.0) 0 else 1)} months of spending") }
                }
            }

            if (analysis.alerts.isNotEmpty()) {
                SectionTitle("Alerts")
                for (alert in analysis.alerts) AlertCard(alert)
            }

            CashExplainer(initiallyOpen = !plan.policy.enabled)

            if (plan.policy.enabled) {
                SectionTitle("Quarterly funding")
                val rows = CashFundingSchedule.rows(results.inputs, results.projection).take(FUNDING_QUARTERS_SHOWN)
                if (rows.isEmpty()) {
                    Hint("Add a savings, checking, money market, or CD account to fund cash quarterly.")
                } else {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            rows.forEachIndexed { i, row ->
                                if (i > 0) HorizontalDivider()
                                FundingRow(row)
                            }
                        }
                    }
                    Hint("Sales follow your withdrawal strategy and include the tax they trigger. The first quarter also " +
                             "covers any gap in today's balances; each fourth quarter funds the next year's first. This " +
                             "quarter's sales and transfers are on the Tasks tab.")
                }
            }

            if (analysis.certificates.isNotEmpty()) {
                SectionTitle("Certificates of deposit")
                for (note in analysis.certificates) {
                    Text(note.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 4.dp))
                    Hint(certificateText(note))
                }
            }

            if (analysis.goals.isNotEmpty()) {
                SectionTitle("Savings goals")
                for (p in analysis.goals) {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Text(p.goal.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Text("${money(p.goal.savedAmount)} of ${money(p.goal.targetAmount)}", style = MaterialTheme.typography.bodyMedium)
                    }
                    GoalStatusLine(p)
                }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

/** Quarters of the schedule shown, as on the Mac. */
private const val FUNDING_QUARTERS_SHOWN = 8

@Composable
private fun FundingRow(row: CashFundingRow) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row {
            Text(row.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(if (row.sales > 0.5) "Sell ${money(row.sales)}" else "No sales",
                 style = MaterialTheme.typography.bodyLarge,
                 fontWeight = if (row.sales > 0.5) androidx.compose.ui.text.font.FontWeight.SemiBold else null)
        }
        val parts = listOfNotNull(
            "Spending ${money(row.spending)}",
            "income to cash ${money(row.incomeToCash)}",
            if (row.reserveGap > 0.5) "reserve gap ${money(row.reserveGap)}" else null,
            if (row.estimatedTax > 0.5) "est. tax ${money(row.estimatedTax)}" else null,
        )
        Hint(parts.joinToString(" · "))
    }
}

private fun certificateText(note: CertificateNote): String {
    val maturity = note.maturityDate?.let { " · matures ${it.entryText}" } ?: " · no maturity date set"
    return if (note.hasMatured) "Worth ${money(note.balance)}$maturity"
    else "Worth ${money(note.valueIfCashedToday)} if cashed today (${money(note.balance)} less the early-withdrawal penalty)$maturity"
}

@Composable
private fun AlertCard(alert: CashAlert) {
    val (icon, tint, label) = when (alert.severity) {
        InsightSeverity.High -> Triple(Icons.Filled.Warning, MaterialTheme.colorScheme.error, "Important")
        InsightSeverity.Medium -> Triple(Icons.Filled.Warning, MaterialTheme.colorScheme.tertiary, "Warning")
        InsightSeverity.Low -> Triple(Icons.Filled.Info, MaterialTheme.colorScheme.primary, "Note")
    }
    Card(Modifier.fillMaxWidth().padding(vertical = 4.dp),
         colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.padding(12.dp)) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.padding(end = 10.dp))
            Column {
                Text(alert.title, style = MaterialTheme.typography.titleSmall)
                Text(alert.message, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun CashExplainer(initiallyOpen: Boolean) {
    var open by remember { mutableStateOf(initiallyOpen) }
    TextButton(onClick = { open = !open }, modifier = Modifier.padding(top = 8.dp)) {
        Text(if (open) "Hide how cash funding works" else "How cash funding works")
    }
    if (open) {
        for ((title, text) in explainers) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
            Hint(text)
        }
    }
}

private val explainers = listOf(
    "Cash pays the bills." to "Operating accounts (usually checking) pay spending, premiums, and tax. Reserve accounts " +
        "(savings, money market, CDs) are a floor kept for bad times. Set each account's role under Edit.",
    "Once a quarter, cash is refilled." to "Other investments are sold, in your withdrawal strategy's order and including " +
        "the tax the sales trigger, so operating holds the next quarter's bills and the reserve is back at its target. " +
        "Income that lands in cash, such as Social Security or a pension, reduces what's sold. A reserve far below its " +
        "target can be rebuilt over several quarters.",
    "The projection works the same way." to "Cash is no longer drawn like an investment: it earns interest quarter by " +
        "quarter (taxed as income), and the reserve is spent only when there's nothing left to sell. Income above the " +
        "bills is reinvested. With cash management off, cash accounts are drawn with the rest of the portfolio, as before.",
    "You act on it each quarter." to "Tasks lists the quarter's sales and transfers. The quarterly review on the Mac " +
        "compares actual cash with the targets, reconciles what was done, and proposes the next funding from your actual balances.",
)
