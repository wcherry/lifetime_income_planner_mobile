package dev.williamcherry.lifetimeincome.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.williamcherry.lifetimeincome.engine.Account
import dev.williamcherry.lifetimeincome.engine.AccountCategory
import dev.williamcherry.lifetimeincome.engine.AccountType
import dev.williamcherry.lifetimeincome.engine.CalendarDate
import dev.williamcherry.lifetimeincome.engine.CashFlowDirection
import dev.williamcherry.lifetimeincome.engine.EventRecurrence
import dev.williamcherry.lifetimeincome.engine.FilingStatus
import dev.williamcherry.lifetimeincome.engine.IncomeFrequency
import dev.williamcherry.lifetimeincome.engine.IncomeSource
import dev.williamcherry.lifetimeincome.engine.IncomeType
import dev.williamcherry.lifetimeincome.engine.LifeEvent
import dev.williamcherry.lifetimeincome.engine.LifeEventType
import dev.williamcherry.lifetimeincome.engine.MaritalStatus
import dev.williamcherry.lifetimeincome.engine.Owner
import dev.williamcherry.lifetimeincome.engine.PlanAssumptions
import dev.williamcherry.lifetimeincome.engine.Profile
import dev.williamcherry.lifetimeincome.engine.RothConversionMode
import dev.williamcherry.lifetimeincome.engine.SpendingCategory
import dev.williamcherry.lifetimeincome.engine.SpendingFrequency
import dev.williamcherry.lifetimeincome.engine.SpendingItem
import dev.williamcherry.lifetimeincome.engine.SpendingPolicy
import dev.williamcherry.lifetimeincome.engine.SpendingStrategy
import dev.williamcherry.lifetimeincome.engine.Taxability
import dev.williamcherry.lifetimeincome.engine.WithdrawalStrategy
import dev.williamcherry.lifetimeincome.store.PlanDocument

// MARK: The Plan tab

@Composable
fun PlanTab(session: PlanSession, nav: Navigator) {
    val doc = session.document ?: return
    val profile = doc.profile
    val accounts = doc.accounts
    val income = doc.income
    val spending = doc.spending
    val policy = doc.spendingPolicy
    val events = doc.lifeEvents
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding) {
        item {
            PlanRow("Profile", profile?.let { p ->
                listOfNotNull(
                    "${p.firstName} ${p.lastName}".trim().ifEmpty { null },
                    p.spouseFirstName?.takeIf { it.isNotBlank() }?.let { "and $it" },
                    p.filingStatus.label, p.state,
                ).joinToString(" · ")
            } ?: "Not entered yet") { nav.push(Screen.Profile) }
            PlanRow("Assumptions",
                    if (doc.savedAssumptions == null) "Built-in defaults" else
                        "Inflation ${decimal(doc.assumptions.inflationRate, 1)}% · ${doc.assumptions.withdrawalStrategy.label.substringBefore(" (")}") {
                nav.push(Screen.Assumptions)
            }
            PlanRow("Accounts", "${accounts.size} · ${money(accounts.sumOf { it.currentBalance })}") { nav.push(Screen.Accounts) }
            PlanRow("Income", "${income.size} source${if (income.size == 1) "" else "s"}") { nav.push(Screen.Income) }
            PlanRow("Spending", "${spending.size} item${if (spending.size == 1) "" else "s"} · ${policy.strategy.shortLabel}") {
                nav.push(Screen.Spending)
            }
            PlanRow("Life events", if (events.isEmpty()) "None yet" else
                        "${events.size} event${if (events.size == 1) "" else "s"} · next ${nextEventText(events)}") {
                nav.push(Screen.LifeEvents)
            }
            PlanRow("Cash management", cashSummary(doc.cashPlan)) { nav.push(Screen.CashStatus) }
            Spacer(Modifier.height(16.dp))
            Text(
                "Scenarios, reviews and the spending tracker are edited in the Mac app. " +
                    "They're kept in the plan file and still shape the projection here.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PlanRow(title: String, detail: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
    }
    HorizontalDivider()
}

/** An editor's frame: Cancel goes back, Done saves when [canSave]. */
@Composable
internal fun EditorScreen(
    title: String, nav: Navigator, canSave: Boolean, onSave: () -> Unit,
    onDelete: (() -> Unit)? = null, content: @Composable () -> Unit,
) {
    var confirmDelete by remember { mutableStateOf(false) }
    SubScreen(title, onBack = nav::pop, actions = {
        TextButton(onClick = { onSave(); nav.pop() }, enabled = canSave) { Text("Done") }
    }) { padding ->
        Column(Modifier.padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(screenPadding)) {
            content()
            if (onDelete != null) {
                Spacer(Modifier.height(24.dp))
                OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
            Spacer(Modifier.height(32.dp))
        }
    }
    if (confirmDelete && onDelete != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this item?") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete(); nav.pop() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

/** A list screen with an add button. */
@Composable
private fun <T> ListScreen(
    title: String, nav: Navigator, items: List<T>, key: (T) -> String, empty: String,
    onAdd: () -> Unit, footer: @Composable () -> Unit = {}, row: @Composable (T) -> Unit,
) {
    SubScreen(title, onBack = nav::pop, actions = {
        IconButton(onClick = onAdd) { Icon(Icons.Filled.Add, contentDescription = "Add") }
    }) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = screenPadding) {
            if (items.isEmpty()) item { EmptyState(empty, "Add", onAdd) }
            items(items, key = key) { row(it); HorizontalDivider() }
            item { footer() }
        }
    }
}

@Composable
private fun ItemRow(title: String, detail: String, trailing: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(trailing, style = MaterialTheme.typography.bodyLarge)
    }
}

// MARK: Profile

@Composable
fun ProfileEditor(session: PlanSession, nav: Navigator) {
    val p = session.document?.profile
    val thisYear = session.today.year
    var first by remember { mutableStateOf(p?.firstName ?: "") }
    var last by remember { mutableStateOf(p?.lastName ?: "") }
    val dob = remember { DateDraft(p?.dateOfBirth) }
    var marital by remember { mutableStateOf(p?.maritalStatus ?: MaritalStatus.Single) }
    var filing by remember { mutableStateOf(p?.filingStatus ?: FilingStatus.Single) }
    var state by remember { mutableStateOf(p?.state ?: "TX") }
    val retirement = remember { DateDraft(p?.retirementDate ?: CalendarDate(thisYear, 1, 1)) }
    val life = remember { NumberDraft(p?.lifeExpectancy?.toDouble() ?: 90.0, range = 50.0..120.0) }
    var spouseFirst by remember { mutableStateOf(p?.spouseFirstName ?: "") }
    var spouseLast by remember { mutableStateOf(p?.spouseLastName ?: "") }
    val spouseDob = remember { DateDraft(p?.spouseDateOfBirth, required = false) }
    val spouseLife = remember { NumberDraft(p?.spouseLifeExpectancy?.toDouble(), required = false, range = 50.0..120.0) }
    val married = marital == MaritalStatus.Married
    val spouseValid = !married || (spouseDob.value != null && spouseLife.value != null && spouseLife.error == null)
    val valid = first.isNotBlank() && dob.error == null && retirement.error == null && life.error == null && spouseValid

    EditorScreen("Profile", nav, valid, onSave = {
        val profile = Profile(
            firstName = first.trim(), lastName = last.trim(), dateOfBirth = dob.value!!, maritalStatus = marital,
            filingStatus = filing, state = state, retirementDate = retirement.value!!,
            lifeExpectancy = life.value!!.toInt(),
            spouseFirstName = if (married) spouseFirst.trim() else null,
            spouseLastName = if (married) spouseLast.trim() else null,
            spouseDateOfBirth = if (married) spouseDob.value else null,
            spouseLifeExpectancy = if (married) spouseLife.value?.toInt() else null,
        )
        session.edit { it.withProfile(profile) }
    }) {
        FormField("First name", first, { first = it }, error = if (first.isBlank()) "Required" else null)
        FormField("Last name", last, { last = it })
        DateField("Date of birth", dob)
        Picker("Marital status", MaritalStatus.entries, marital, { it.label }) {
            marital = it
            filing = when (it) {
                MaritalStatus.Married -> FilingStatus.MarriedFilingJointly
                else -> if (filing.isJoint) FilingStatus.Single else filing
            }
        }
        Picker("Filing status", FilingStatus.entries, filing, { it.label }) { filing = it }
        Picker("State", usStates.map { it.first }, state, { code -> usStates.firstOrNull { it.first == code }?.second ?: code }) {
            state = it
        }
        DateField("Retirement date", retirement)
        NumberField("Plan to age", life, decimals = false, hint = "The projection runs to this age.")
        if (married) {
            SectionTitle("Spouse")
            FormField("First name", spouseFirst, { spouseFirst = it })
            FormField("Last name", spouseLast, { spouseLast = it })
            DateField("Date of birth", spouseDob)
            NumberField("Plan to age", spouseLife, decimals = false)
        }
    }
}

// MARK: Assumptions

@Composable
fun AssumptionsEditor(session: PlanSession, nav: Navigator) {
    val doc = session.document ?: return
    val a = doc.assumptions
    val inflation = remember { NumberDraft(a.inflationRate, range = -5.0..20.0) }
    val returns = remember { NumberDraft(a.investmentReturnRate, range = -20.0..30.0) }
    val healthcare = remember { NumberDraft(a.healthcareInflationRate, range = -5.0..30.0) }
    val cola = remember { NumberDraft(a.socialSecurityColaRate, range = -5.0..20.0) }
    var strategy by remember { mutableStateOf(a.withdrawalStrategy) }
    val ceiling = remember { NumberDraft(a.rothConversionCeiling, range = 0.0..10_000_000.0) }
    var rothMode by remember { mutableStateOf(a.rothConversionMode) }
    val rothStart = remember { NumberDraft(a.rothConversionStartYear?.toDouble(), required = false, range = 1900.0..2200.0) }
    val rothEnd = remember { NumberDraft(a.rothConversionEndYear?.toDouble(), required = false, range = 1900.0..2200.0) }
    val aca = remember { NumberDraft(a.acaBenchmarkAnnualPremium, range = 0.0..1_000_000.0) }
    val partB = remember { NumberDraft(a.medicarePartBAnnualPremium, range = 0.0..100_000.0) }
    val medicareAge = remember { NumberDraft(a.medicareEnrollmentAge.toDouble(), range = 60.0..75.0) }
    var avoidPenalty by remember { mutableStateOf(a.avoidEarlyWithdrawalPenalty) }
    val drafts = listOf(inflation, returns, healthcare, cola, ceiling, rothStart, rothEnd, aca, partB, medicareAge)
    val valid = drafts.all { it.error == null }

    EditorScreen("Assumptions", nav, valid, onSave = {
        val value = PlanAssumptions(
            inflationRate = inflation.value!!, investmentReturnRate = returns.value!!,
            healthcareInflationRate = healthcare.value!!, socialSecurityColaRate = cola.value!!,
            rothConversionCeiling = ceiling.value!!, rothConversionStartYear = rothStart.value?.toInt(),
            rothConversionEndYear = rothEnd.value?.toInt(), withdrawalStrategy = strategy,
            acaBenchmarkAnnualPremium = aca.value!!, medicarePartBAnnualPremium = partB.value!!,
            avoidEarlyWithdrawalPenalty = avoidPenalty, medicareEnrollmentAge = medicareAge.value!!.toInt(),
            rothConversionMode = rothMode,
        )
        session.edit { it.withAssumptions(value) }
    }) {
        if (doc.savedAssumptions == null) {
            Text("This plan uses the built-in defaults. Changing anything here saves your own.",
                 style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            TextButton(onClick = { session.edit { it.withAssumptions(null) }; nav.pop() }) { Text("Use the built-in defaults") }
        }
        SectionTitle("Rates")
        NumberField("Inflation", inflation, suffix = "%")
        NumberField("Investment return", returns, suffix = "%", hint = "Used for new accounts; each account has its own.")
        NumberField("Healthcare inflation", healthcare, suffix = "%")
        NumberField("Social Security COLA", cola, suffix = "%")
        SectionTitle("Withdrawals")
        Picker("Withdrawal strategy", WithdrawalStrategy.entries, strategy, { it.label }) { strategy = it }
        SwitchRow("Avoid early-withdrawal penalties", avoidPenalty, { avoidPenalty = it },
                  "Don't draw tax-deferred accounts before their owner turns 59½.")
        SectionTitle("Roth conversions")
        NumberField("Taxable-income ceiling", ceiling, prefix = "$", hint = "0 turns conversions off.")
        Picker("Conversion mode", RothConversionMode.entries, rothMode, { it.label }) { rothMode = it }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) { NumberField("From year", rothStart, decimals = false) }
            Box(Modifier.weight(1f)) { NumberField("Through year", rothEnd, decimals = false) }
        }
        SectionTitle("Healthcare")
        NumberField("ACA benchmark premium (annual)", aca, prefix = "$", hint = "0 turns ACA modeling off.")
        NumberField("Medicare Part B premium (annual, per person)", partB, prefix = "$")
        NumberField("Medicare enrollment age", medicareAge, decimals = false)
    }
}

// MARK: Accounts

@Composable
fun AccountsList(session: PlanSession, nav: Navigator) {
    val accounts = session.document?.accounts ?: return
    ListScreen("Accounts", nav, accounts, { it.id }, "No accounts yet.", onAdd = { nav.push(Screen.AccountEditor(null)) },
               footer = {
                   if (accounts.isNotEmpty()) {
                       Row(Modifier.padding(vertical = 12.dp)) {
                           Text("Total", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                           Text(money(accounts.sumOf { it.currentBalance }), style = MaterialTheme.typography.titleSmall)
                       }
                   }
               }) { a ->
        ItemRow(a.name, "${a.accountType.label} · ${a.category.label} · ${a.owner.label}", money(a.currentBalance)) {
            nav.push(Screen.AccountEditor(a.id))
        }
    }
}

@Composable
fun AccountEditor(session: PlanSession, nav: Navigator, id: String?) {
    val doc = session.document ?: return
    val existing = id?.let { i -> doc.accounts.firstOrNull { it.id == i } }
    val defaultReturn = doc.assumptions.investmentReturnRate
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var type by remember { mutableStateOf(existing?.accountType ?: AccountType.Brokerage) }
    var category by remember { mutableStateOf(existing?.category ?: AccountCategory.Taxable) }
    var owner by remember { mutableStateOf(existing?.owner ?: Owner.Primary) }
    val balance = remember { NumberDraft(existing?.currentBalance, range = 0.0..1e12) }
    val roi = remember { NumberDraft(existing?.expectedRoi ?: defaultReturn, range = -50.0..50.0) }
    val dividend = remember { NumberDraft(existing?.dividendYield ?: 0.0, range = 0.0..30.0) }
    val basis = remember { NumberDraft(existing?.costBasis, required = false, range = 0.0..1e12) }
    val valid = name.isNotBlank() && listOf(balance, roi, dividend, basis).all { it.error == null }

    EditorScreen(if (existing == null) "New account" else "Account", nav, valid, onSave = {
        val base = existing ?: Account(name = "", category = category, accountType = type, currentBalance = 0.0, expectedRoi = 0.0)
        val value = base.copy(
            name = name.trim(), accountType = type, category = category, owner = owner, currentBalance = balance.value!!,
            expectedRoi = roi.value!!, dividendYield = dividend.value!!,
            costBasis = if (category == AccountCategory.Taxable) basis.value else null,
        )
        session.edit { d -> d.withAccounts(if (existing == null) d.accounts + value else d.accounts.map { if (it.id == value.id) value else it }) }
    }, onDelete = existing?.let { e -> { session.edit { d -> d.withAccounts(d.accounts.filter { it.id != e.id }) } } }) {
        FormField("Name", name, { name = it }, error = if (name.isBlank()) "Required" else null)
        Picker("Type", AccountType.entries, type, { it.label }) { type = it; category = it.naturalCategory }
        Picker("Tax treatment", AccountCategory.entries, category, { it.label }) { category = it }
        Picker("Owner", Owner.entries, owner, { it.label }) { owner = it }
        NumberField("Balance", balance, prefix = "$")
        NumberField("Expected return", roi, suffix = "%")
        if (category == AccountCategory.Taxable) {
            NumberField("Dividend yield", dividend, suffix = "%")
            NumberField("Cost basis", basis, prefix = "$", hint = "Leave empty if it equals the balance.")
        }
    }
}

// MARK: Income

@Composable
fun IncomeList(session: PlanSession, nav: Navigator) {
    val income = session.document?.income ?: return
    ListScreen("Income", nav, income, { it.id }, "No income sources yet.", onAdd = { nav.push(Screen.IncomeEditor(null)) }) { s ->
        val period = if (s.frequency == IncomeFrequency.Monthly) "/mo" else "/yr"
        ItemRow(s.name, "${s.incomeType.label} · from ${s.startDate.entryText}${s.endDate?.let { " to ${it.entryText}" } ?: ""}",
                money(s.amount) + period) { nav.push(Screen.IncomeEditor(s.id)) }
    }
}

@Composable
fun IncomeEditor(session: PlanSession, nav: Navigator, id: String?) {
    val doc = session.document ?: return
    val existing = id?.let { i -> doc.income.firstOrNull { it.id == i } }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var type by remember { mutableStateOf(existing?.incomeType ?: IncomeType.SocialSecurity) }
    var owner by remember { mutableStateOf(existing?.owner ?: Owner.Primary) }
    val amount = remember { NumberDraft(existing?.amount, range = 0.0..1e10) }
    var frequency by remember { mutableStateOf(existing?.frequency ?: IncomeFrequency.Monthly) }
    val start = remember { DateDraft(existing?.startDate) }
    val end = remember { DateDraft(existing?.endDate, required = false) }
    val growth = remember { NumberDraft(existing?.growthRate ?: 0.0, range = -20.0..20.0) }
    var cola by remember { mutableStateOf(existing?.cola ?: true) }
    var taxability by remember { mutableStateOf(existing?.taxability ?: Taxability.Taxable) }
    val endBeforeStart = start.value != null && end.value != null && end.value!! < start.value!!
    val valid = name.isNotBlank() && amount.error == null && start.error == null && end.error == null && growth.error == null &&
        !endBeforeStart

    EditorScreen(if (existing == null) "New income" else "Income", nav, valid, onSave = {
        val value = (existing ?: IncomeSource(name = "", incomeType = type, amount = 0.0, frequency = frequency,
                                              startDate = start.value!!)).copy(
            name = name.trim(), incomeType = type, owner = owner, amount = amount.value!!, frequency = frequency,
            startDate = start.value!!, endDate = end.value, growthRate = growth.value!!, cola = cola, taxability = taxability,
        )
        session.edit { d -> d.withIncome(if (existing == null) d.income + value else d.income.map { if (it.id == value.id) value else it }) }
    }, onDelete = existing?.let { e -> { session.edit { d -> d.withIncome(d.income.filter { it.id != e.id }) } } }) {
        FormField("Name", name, { name = it }, error = if (name.isBlank()) "Required" else null)
        Picker("Type", IncomeType.entries, type, { it.label }) { type = it }
        Picker("Owner", Owner.entries, owner, { it.label }) { owner = it }
        NumberField("Amount", amount, prefix = "$")
        Picker("Frequency", IncomeFrequency.entries, frequency, { it.label }) { frequency = it }
        DateField("Starts", start)
        DateField("Ends", end, hint = if (endBeforeStart) "Ends before it starts" else "Leave empty if it continues for life.")
        SwitchRow("Cost-of-living adjustments", cola, { cola = it }, "Grows with the Social Security COLA.")
        NumberField("Other annual growth", growth, suffix = "%")
        Picker("Taxes", Taxability.entries, taxability, { it.label }) { taxability = it }
    }
}

// MARK: Spending

@Composable
fun SpendingList(session: PlanSession, nav: Navigator) {
    val doc = session.document ?: return
    val spending = doc.spending
    val policy = doc.spendingPolicy
    ListScreen("Spending", nav, spending, { it.id }, "No spending yet.", onAdd = { nav.push(Screen.SpendingEditor(null)) },
               footer = {
                   Spacer(Modifier.height(12.dp))
                   PlanRow("Spending strategy", policy.strategy.label) { nav.push(Screen.SpendingStrategy) }
               }) { s ->
        val period = when (s.frequency) {
            SpendingFrequency.Monthly -> "/mo"
            SpendingFrequency.Annual -> "/yr"
            SpendingFrequency.OneTime -> ""
        }
        val flexible = policy.isActive && policy.isFlexible(s.category)
        ItemRow(s.name, s.category.label + (if (flexible) " · flexible" else "") +
                    (s.startYear?.let { " · from $it" } ?: "") + (s.endYear?.let { " to $it" } ?: ""),
                money(s.amount) + period) { nav.push(Screen.SpendingEditor(s.id)) }
    }
}

@Composable
fun SpendingEditor(session: PlanSession, nav: Navigator, id: String?) {
    val doc = session.document ?: return
    val existing = id?.let { i -> doc.spending.firstOrNull { it.id == i } }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var category by remember { mutableStateOf(existing?.category ?: SpendingCategory.Essential) }
    val amount = remember { NumberDraft(existing?.amount, range = 0.0..1e10) }
    var frequency by remember { mutableStateOf(existing?.frequency ?: SpendingFrequency.Monthly) }
    var inflation by remember { mutableStateOf(existing?.inflationAdjusted ?: true) }
    val startYear = remember { NumberDraft(existing?.startYear?.toDouble(), required = frequency == SpendingFrequency.OneTime, range = 1900.0..2200.0) }
    val endYear = remember { NumberDraft(existing?.endYear?.toDouble(), required = false, range = 1900.0..2200.0) }
    val valid = name.isNotBlank() && amount.error == null && startYear.error == null && endYear.error == null

    EditorScreen(if (existing == null) "New spending" else "Spending", nav, valid, onSave = {
        val value = (existing ?: SpendingItem(name = "", category = category, amount = 0.0, frequency = frequency,
                                              inflationAdjusted = inflation)).copy(
            name = name.trim(), category = category, amount = amount.value!!, frequency = frequency,
            inflationAdjusted = inflation, startYear = startYear.value?.toInt(),
            endYear = if (frequency == SpendingFrequency.OneTime) null else endYear.value?.toInt(),
        )
        session.edit { d -> d.withSpending(if (existing == null) d.spending + value else d.spending.map { if (it.id == value.id) value else it }) }
    }, onDelete = existing?.let { e -> { session.edit { d -> d.withSpending(d.spending.filter { it.id != e.id }) } } }) {
        FormField("Name", name, { name = it }, error = if (name.isBlank()) "Required" else null)
        Picker("Category", SpendingCategory.entries, category, { it.label }) { category = it }
        NumberField("Amount", amount, prefix = "$")
        Picker("Frequency", SpendingFrequency.entries, frequency, { it.label }) { frequency = it }
        SwitchRow("Rises with inflation", inflation, { inflation = it },
                  if (category == SpendingCategory.Healthcare) "Healthcare uses the healthcare inflation rate." else null)
        if (frequency == SpendingFrequency.OneTime) {
            NumberField("Year", startYear, decimals = false)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { NumberField("From year", startYear, decimals = false) }
                Box(Modifier.weight(1f)) { NumberField("Through year", endYear, decimals = false) }
            }
        }
    }
}

// MARK: Life events

/** The first event this year or later, or the last one if they're all past. */
private fun nextEventText(events: List<LifeEvent>): String {
    val year = PlanDocument.today().year
    val next = events.filter { it.eventDate.year >= year }.minByOrNull { it.eventDate } ?: events.maxBy { it.eventDate }
    return "${next.name} (${next.eventDate.year})"
}

private val EventRecurrence.period get() = when (this) {
    EventRecurrence.OneTime -> ""
    EventRecurrence.Monthly -> "/mo"
    EventRecurrence.Annual -> "/yr"
}

@Composable
fun LifeEventsList(session: PlanSession, nav: Navigator) {
    val events = session.document?.lifeEvents ?: return
    ListScreen("Life events", nav, events, { it.id },
               "Plan for a home sale, an inheritance, a big purchase, or care costs.",
               onAdd = { nav.push(Screen.LifeEventEditor(null)) }) { e ->
        val repeats = when (e.recurrence) {
            EventRecurrence.OneTime -> e.eventDate.entryText
            else -> "${e.recurrence.label} from ${e.eventDate.entryText}${e.endDate?.let { " to ${it.entryText}" } ?: ""}"
        }
        val signed = if (e.direction == CashFlowDirection.Outflow) -e.amount else e.amount
        ItemRow(e.name, "${e.eventType.label} · $repeats", money(signed) + e.recurrence.period) {
            nav.push(Screen.LifeEventEditor(e.id))
        }
    }
}

@Composable
fun LifeEventEditor(session: PlanSession, nav: Navigator, id: String?) {
    val doc = session.document ?: return
    val existing = id?.let { i -> doc.lifeEvents.firstOrNull { it.id == i } }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var type by remember { mutableStateOf(existing?.eventType ?: LifeEventType.Other) }
    // New events start a year out, as on the Mac.
    val date = remember { DateDraft(existing?.eventDate ?: PlanDocument.today().addingMonths(12)) }
    var direction by remember { mutableStateOf(existing?.direction ?: CashFlowDirection.Outflow) }
    val amount = remember { NumberDraft(existing?.amount, range = 0.0..1e10) }
    var taxable by remember { mutableStateOf(existing?.taxable ?: false) }
    var inflation by remember { mutableStateOf(existing?.inflationAdjusted ?: false) }
    var recurrence by remember { mutableStateOf(existing?.recurrence ?: EventRecurrence.OneTime) }
    val end = remember { DateDraft(existing?.endDate, required = false) }
    var notes by remember { mutableStateOf(existing?.notes ?: "") }

    val repeats = recurrence != EventRecurrence.OneTime
    val nameError = when {
        name.isBlank() -> "Required"
        name.length > 120 -> "At most 120 characters"
        else -> null
    }
    val endBeforeStart = repeats && date.value != null && end.value != null && end.value!! < date.value!!
    val notesError = if (notes.length > 500) "At most 500 characters" else null
    val valid = nameError == null && date.error == null && amount.error == null && notesError == null &&
        (!repeats || end.error == null) && !endBeforeStart

    EditorScreen(if (existing == null) "New life event" else "Life event", nav, valid, onSave = {
        val value = (existing ?: LifeEvent(name = "", eventType = type, eventDate = date.value!!, direction = direction,
                                           amount = 0.0)).copy(
            name = name.trim(), eventType = type, eventDate = date.value!!, direction = direction, amount = amount.value!!,
            // Only money coming in can be taxable income, and a one-time event has no end.
            taxable = direction == CashFlowDirection.Inflow && taxable, inflationAdjusted = inflation,
            recurrence = recurrence, endDate = if (repeats) end.value else null,
            notes = notes.trim().ifEmpty { null },
        )
        session.edit { d ->
            d.withLifeEvents(if (existing == null) d.lifeEvents + value else d.lifeEvents.map { if (it.id == value.id) value else it })
        }
    }, onDelete = existing?.let { e -> { session.edit { d -> d.withLifeEvents(d.lifeEvents.filter { it.id != e.id }) } } }) {
        FormField("Name", name, { name = it }, error = nameError, placeholder = "e.g. Sell the lake house")
        Picker("Event type", LifeEventType.entries, type, { it.label }) { type = it }
        DateField(if (repeats) "Starts" else "Date", date)
        SectionTitle("Money")
        Picker("Direction", CashFlowDirection.entries, direction, { it.label }) { direction = it }
        NumberField("Amount", amount, prefix = "$", hint = when (recurrence) {
            EventRecurrence.OneTime -> null
            EventRecurrence.Monthly -> "Each month"
            EventRecurrence.Annual -> "Each year"
        })
        if (direction == CashFlowDirection.Inflow) {
            SwitchRow("Taxable income", taxable, { taxable = it }, "Counted as ordinary income in the year it arrives.")
        }
        SwitchRow("Adjust for inflation", inflation, { inflation = it }, "Grows with general inflation from today.")
        SectionTitle("Repeat")
        Picker("Repeat", EventRecurrence.entries, recurrence, { it.label }) { recurrence = it }
        if (repeats) {
            DateField("Until", end, hint = if (endBeforeStart) "Ends before it starts" else "Leave empty to repeat for life.")
        }
        FormField("Notes", notes, { notes = it }, error = notesError, singleLine = false)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpendingStrategyEditor(session: PlanSession, nav: Navigator) {
    val p = session.document?.spendingPolicy ?: return
    val d = SpendingPolicy()
    var strategy by remember { mutableStateOf(p.strategy) }
    var flexible by remember { mutableStateOf(p.flexibleCategories.toSet()) }
    val floor = remember { NumberDraft(p.floorPercent) }
    val ceiling = remember { NumberDraft(p.ceilingPercent) }
    val upper = remember { NumberDraft(p.upperGuardrailPercent) }
    val lower = remember { NumberDraft(p.lowerGuardrailPercent) }
    val step = remember { NumberDraft(p.adjustmentPercent) }
    var skipInflation by remember { mutableStateOf(p.skipInflationAfterLoss) }
    val finalYears = remember { NumberDraft(p.noCutsInFinalYears.toDouble(), range = 0.0..60.0) }
    val realReturn = remember { NumberDraft(p.expectedRealReturn, range = -10.0..20.0) }
    val drafts = listOf(floor, ceiling, upper, lower, step, finalYears, realReturn)
    val draftsValid = drafts.all { it.error == null }
    val policy = if (!draftsValid) null else SpendingPolicy(
        strategy = strategy,
        flexibleCategories = SpendingCategory.entries.filter { it in flexible },
        floorPercent = floor.value!!, ceilingPercent = ceiling.value!!, upperGuardrailPercent = upper.value!!,
        lowerGuardrailPercent = lower.value!!, adjustmentPercent = step.value!!, skipInflationAfterLoss = skipInflation,
        noCutsInFinalYears = finalYears.value!!.toInt(), expectedRealReturn = realReturn.value!!,
    )
    val issues = policy?.issues ?: emptyList()

    EditorScreen("Spending strategy", nav, policy != null && issues.isEmpty(), onSave = {
        session.edit { it.withSpendingPolicy(policy!!) }
    }) {
        for (s in SpendingStrategy.entries) {
            Row(Modifier.fillMaxWidth().clickable { strategy = s }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.RadioButton(selected = strategy == s, onClick = { strategy = s })
                Text(s.label, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (strategy != SpendingStrategy.Fixed) {
            SectionTitle("Flexible categories")
            Text("Only these are adjusted; the rest is spent as planned.", style = MaterialTheme.typography.bodySmall,
                 color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (c in SpendingCategory.entries) {
                    FilterChip(selected = c in flexible, onClick = { flexible = if (c in flexible) flexible - c else flexible + c },
                               label = { Text(c.label) })
                }
            }
            SectionTitle("Limits")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { NumberField("Floor", floor, suffix = "%", hint = "of planned") }
                Box(Modifier.weight(1f)) { NumberField("Ceiling", ceiling, suffix = "%", hint = "of planned") }
            }
            if (strategy == SpendingStrategy.Guardrails) {
                SectionTitle("Guardrails")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1f)) { NumberField("Upper", upper, suffix = "%", hint = "above the starting rate") }
                    Box(Modifier.weight(1f)) { NumberField("Lower", lower, suffix = "%", hint = "below the starting rate") }
                }
                NumberField("Adjustment", step, suffix = "%", hint = "Each cut or raise.")
                SwitchRow("Skip inflation after a losing year", skipInflation, { skipInflation = it })
                NumberField("No cuts in the final years", finalYears, decimals = false, suffix = "years")
            } else {
                NumberField("Expected real return", realReturn, suffix = "%",
                            hint = "The rate the portfolio is spent down at, after inflation.")
            }
            if (p.strategy == SpendingStrategy.Fixed && strategy != SpendingStrategy.Fixed) {
                Text("Defaults: floor ${fieldText(d.floorPercent)}%, ceiling ${fieldText(d.ceilingPercent)}%.",
                     style = MaterialTheme.typography.bodySmall)
            }
        }
        for (issue in issues) Text(issue, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}
