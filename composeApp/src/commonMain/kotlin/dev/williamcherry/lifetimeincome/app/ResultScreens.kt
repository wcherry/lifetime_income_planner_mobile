package dev.williamcherry.lifetimeincome.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.williamcherry.lifetimeincome.engine.CashAnalysis
import dev.williamcherry.lifetimeincome.engine.InsightSeverity
import dev.williamcherry.lifetimeincome.engine.MonteCarlo
import dev.williamcherry.lifetimeincome.engine.PlanTask
import dev.williamcherry.lifetimeincome.engine.YearProjection

/** Shown until the plan has a profile (the engine needs birth dates and life expectancy). */
@Composable
private fun NeedsProfile(nav: Navigator) =
    EmptyState("Add your profile to see the projection: birth dates, filing status, state and planning age.",
               "Enter profile") { nav.push(Screen.Profile) }

@Composable
fun OverviewTab(session: PlanSession, nav: Navigator, onShowTasks: () -> Unit) {
    val results = session.results
    if (results == null) {
        if (session.document?.profile == null) NeedsProfile(nav) else Loading()
        return
    }
    val p = results.projection
    val s = p.summary
    val first = p.annual.firstOrNull()
    val last = p.annual.lastOrNull()
    val open = results.tasks.count { !it.completed }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(screenPadding)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Net worth today", compactMoney(s.currentNetWorth), Modifier.weight(1f))
            StatTile(
                "Money lasts", s.depletionYear?.let { "Until $it" } ?: "Through ${p.endYear}", Modifier.weight(1f),
                detail = s.depletionYear?.let { "Runs short in $it" } ?: "Age ${last?.primaryAge ?: ""} at plan end",
                warn = s.depletionYear != null,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Ending balance", compactMoney(s.projectedEndingBalance), Modifier.weight(1f), detail = "In ${p.endYear}")
            StatTile("Lifetime taxes", compactMoney(s.totalLifetimeTaxes), Modifier.weight(1f))
        }
        SectionTitle("Portfolio by year")
        BalanceChart(p.annual.map { it.year }, p.annual.map { it.endingBalance }, depletionYear = s.depletionYear,
                     onSelect = { nav.push(Screen.YearDetail(it)) })
        if (first != null) {
            SectionTitle("This year (${first.year})")
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    ValueRow("Income", money(first.income))
                    ValueRow("Spending", money(first.spending))
                    ValueRow("Withdrawals", money(first.withdrawals))
                    if (first.rothConversion > 0) ValueRow("Roth conversion", money(first.rothConversion))
                    if (first.rmdAmount > 0) ValueRow("Required distribution", money(first.rmdAmount))
                    ValueRow("Taxes", money(first.taxes))
                    first.spendingAdjustment?.let { ValueRow("Spending strategy", it.action.label) }
                    TextButton(onClick = { nav.push(Screen.YearDetail(first.year)) }) { Text("Year details") }
                }
            }
        }
        SectionTitle("This quarter")
        Card(Modifier.fillMaxWidth().clickable(onClick = onShowTasks)) {
            Text(
                if (open == 0) "Nothing to do this quarter." else "$open task${if (open == 1) "" else "s"} to do this quarter.",
                Modifier.padding(16.dp),
            )
        }
        val cash = results.cash.summary
        if (session.document?.hasCashPlan == true || cash.currentCash > 0) {
            SectionTitle("Cash")
            Card(Modifier.fillMaxWidth().clickable { nav.push(Screen.CashStatus) }) {
                Column(Modifier.padding(16.dp)) {
                    Text(cashOverviewText(results.cash))
                    val alerts = results.cash.alerts.count { it.severity != InsightSeverity.Low }
                    if (alerts > 0) {
                        Text("$alerts alert${if (alerts == 1) "" else "s"}", color = MaterialTheme.colorScheme.error,
                             style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** One line for the Overview: cash on hand and how full the reserve is. */
private fun cashOverviewText(analysis: CashAnalysis): String {
    val s = analysis.summary
    val funded = when {
        s.reserveTarget <= 0 -> null
        s.fundingEnabled -> minOf(s.reserveHeld / s.reserveTarget, 1.0)
        else -> s.fundedFraction
    }
    return money(s.currentCash) + " on hand" + (funded?.let { " · reserve ${kotlin.math.round(it * 100).toInt()}% funded" } ?: "")
}

@Composable
private fun Loading() = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }

private data class Column_(val title: String, val width: Int, val value: (YearProjection) -> String)

private val tableColumns = listOf(
    Column_("Year", 52) { it.year.toString() },
    Column_("Age", 52) { y -> y.primaryAge.toString() + (y.spouseAge?.let { "/$it" } ?: "") },
    Column_("Income", 84) { compactMoney(it.income) },
    Column_("Spending", 84) { compactMoney(it.spending) },
    Column_("Withdrawn", 84) { compactMoney(it.withdrawals) },
    Column_("Roth", 72) { if (it.rothConversion > 0) compactMoney(it.rothConversion) else "–" },
    Column_("Taxes", 76) { compactMoney(it.taxes) },
    Column_("Balance", 90) { compactMoney(it.endingBalance) },
)

@Composable
fun ProjectionTab(session: PlanSession, nav: Navigator) {
    val results = session.results
    if (results == null) {
        if (session.document?.profile == null) NeedsProfile(nav) else Loading()
        return
    }
    val p = results.projection
    var selected by remember(p) { mutableStateOf(p.annual.firstOrNull()?.year) }
    val scroll = rememberScrollState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding) {
        item {
            BalanceChart(p.annual.map { it.year }, p.annual.map { it.endingBalance }, selectedYear = selected,
                         depletionYear = p.summary.depletionYear, onSelect = { selected = it })
            p.annual.firstOrNull { it.year == selected }?.let { y ->
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${y.year} · age ${y.primaryAge}${y.spouseAge?.let { " / $it" } ?: ""}",
                             style = MaterialTheme.typography.titleSmall)
                        Text("Balance ${money(y.endingBalance)} · spending ${money(y.spending)}",
                             style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { nav.push(Screen.YearDetail(y.year)) }) { Text("Details") }
                }
            }
            HorizontalDivider()
            Row(Modifier.horizontalScroll(scroll).padding(vertical = 6.dp)) {
                for (c in tableColumns) {
                    Text(c.title, Modifier.width(c.width.dp), style = MaterialTheme.typography.labelMedium,
                         textAlign = if (c.title == "Year") TextAlign.Start else TextAlign.End)
                }
            }
            HorizontalDivider()
        }
        items(p.annual, key = { it.year }) { y ->
            Row(
                Modifier.fillMaxWidth().clickable { nav.push(Screen.YearDetail(y.year)) }.horizontalScroll(scroll)
                    .padding(vertical = 8.dp),
            ) {
                for (c in tableColumns) {
                    val short = y.shortfall > 0 && c.title == "Balance"
                    Text(c.value(y), Modifier.width(c.width.dp), style = MaterialTheme.typography.bodySmall,
                         textAlign = if (c.title == "Year") TextAlign.Start else TextAlign.End,
                         color = if (short) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

@Composable
fun YearDetail(session: PlanSession, nav: Navigator, year: Int) {
    val y = session.results?.projection?.annual?.firstOrNull { it.year == year }
    SubScreen("$year", onBack = nav::pop) { padding ->
        if (y == null) {
            EmptyState("That year isn't in the projection any more.")
            return@SubScreen
        }
        Column(Modifier.padding(padding).verticalScroll(rememberScrollState()).padding(screenPadding)) {
            ValueRow("Age", y.primaryAge.toString() + (y.spouseAge?.let { " / $it (spouse)" } ?: ""))
            ValueRow("Starting balance", money(y.startingBalance))
            SectionTitle("Cash flow")
            ValueRow("Income", money(y.income))
            ValueRow("Spending", money(y.spending))
            y.spendingAdjustment?.let { a ->
                ValueRow("Flexible spending", "${money(a.flexible)} (${percentOf(a.multiplier, 0)} of plan)")
                ValueRow("Withdrawal rate", percentOf(a.withdrawalRate))
                ValueRow("Strategy", a.action.label + if (a.limited) " (at the limit)" else "")
            }
            for (e in y.lifeEvents) ValueRow(e.name, money(e.amount))
            if (y.medicarePremiums > 0) ValueRow("Medicare premiums", money(y.medicarePremiums))
            if (y.irmaaSurcharge > 0) ValueRow("IRMAA surcharge", money(y.irmaaSurcharge))
            if (y.aca.subsidy > 0) ValueRow("ACA subsidy", money(y.aca.subsidy))
            ValueRow("Investment growth", money(y.growth))
            SectionTitle("Withdrawals")
            if (y.withdrawalSources.isEmpty()) ValueRow("None", "")
            for (w in y.withdrawalSources) ValueRow(w.accountName, money(w.amount))
            if (y.rmdAmount > 0) ValueRow("Required minimum distribution", money(y.rmdAmount))
            if (y.rothConversion > 0) ValueRow("Roth conversion", money(y.rothConversion))
            if (y.contributions > 0) ValueRow("Reinvested", money(y.contributions))
            if (y.shortfall > 0) ValueRow("Shortfall", money(y.shortfall), emphasized = true)
            SectionTitle("Taxes")
            ValueRow("Adjusted gross income", money(y.tax.adjustedGrossIncome))
            ValueRow("Taxable income", money(y.tax.taxableIncome))
            ValueRow("Federal tax", money(y.tax.federalTax))
            ValueRow("State tax", money(y.tax.stateTax))
            if (y.tax.earlyWithdrawalPenalty > 0) ValueRow("Early-withdrawal penalty", money(y.tax.earlyWithdrawalPenalty))
            ValueRow("Total tax", money(y.tax.totalTax), emphasized = true)
            ValueRow("Effective / marginal rate", "${percentOf(y.tax.effectiveRate)} / ${percentOf(y.tax.marginalRate)}")
            SectionTitle("Accounts at year end")
            for (a in y.accountBalances) ValueRow(a.accountName, money(a.endingBalance))
            ValueRow("Total", money(y.endingBalance), emphasized = true)
            if (y.milestones.isNotEmpty()) {
                SectionTitle("Milestones")
                for (m in y.milestones) {
                    Text(m.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(m.detail, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 6.dp))
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
fun MonteCarloTab(session: PlanSession) {
    val results = session.results
    if (results == null) {
        EmptyState("Add your profile and accounts first.")
        return
    }
    val simulations = remember { NumberDraft(2_000.0, range = MonteCarlo.simulationRange.first.toDouble()..MonteCarlo.simulationRange.last.toDouble()) }
    val volatility = remember { NumberDraft(MonteCarlo.DEFAULT_VOLATILITY, range = MonteCarlo.volatilityRange) }
    val mc = session.monteCarlo
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(screenPadding)) {
        Text(
            "Re-runs the projection many times with a random market return each year, to show how often the plan " +
                "lasts and the range of outcomes.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) { NumberField("Trials", simulations, decimals = false) }
            Box(Modifier.weight(1f)) { NumberField("Volatility", volatility, suffix = "%") }
        }
        Button(
            onClick = { session.runMonteCarlo(simulations.value!!.toInt(), volatility.value!!) },
            enabled = !session.monteCarloRunning && simulations.error == null && volatility.error == null,
        ) { Text(if (session.monteCarloRunning) "Running…" else if (mc == null) "Run simulation" else "Run again") }

        if (mc != null) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile("Plan succeeds", percentOf(mc.successRate, 0), Modifier.weight(1f),
                         detail = "of ${mc.numSimulations} trials", warn = mc.successRate < 0.75)
                StatTile("Median ending", compactMoney(mc.medianEndingBalance), Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatTile("Worst trial", compactMoney(mc.worstCaseEndingBalance), Modifier.weight(1f))
                StatTile("Best trial", compactMoney(mc.bestCaseEndingBalance), Modifier.weight(1f))
            }
            SectionTitle("Portfolio range by year")
            BalanceChart(
                mc.percentileBands.map { it.year }, results.projection.annual.map { it.endingBalance },
                bands = mc.percentileBands.map { Band(it.p10, it.p25, it.p50, it.p75, it.p90) },
            )
            Text(
                "Shaded: middle 50% and 80% of trials. Dashed: median trial. Solid: the plan's own projection.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            mc.spending?.let { sp ->
                SectionTitle("Flexible spending")
                ValueRow("Trials with a cut", percentOf(sp.shareWithCuts, 0))
                ValueRow("Lowest level, median trial", percentOf(sp.medianLowestMultiplier, 0))
                ValueRow("Lowest level, bad sequence (10th pct.)", percentOf(sp.p10LowestMultiplier, 0))
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun TasksTab(session: PlanSession) {
    val tasks = session.results?.tasks
    if (tasks == null) {
        EmptyState("Tasks come from the projection; add your profile first.")
        return
    }
    if (tasks.isEmpty()) {
        EmptyState("Nothing to do this quarter.")
        return
    }
    val today = session.today
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding) {
        item {
            Text(
                "This quarter's and year's to-dos, from the plan as of ${today.entryText}. Checking one off is " +
                    "saved with the plan.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )
        }
        val groups = tasks.groupBy { it.period }
        for ((period, list) in groups) {
            item(key = "h:$period") { SectionTitle(period) }
            items(list, key = { it.key }) { task -> TaskRow(task) { session.edit { d -> d.withTaskCompleted(task.key, it) } } }
        }
    }
}

@Composable
private fun TaskRow(task: PlanTask, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!task.completed) }.padding(vertical = 4.dp)) {
        Checkbox(checked = task.completed, onCheckedChange = onChange)
        Column(Modifier.weight(1f).padding(top = 12.dp)) {
            Text(task.title, style = MaterialTheme.typography.bodyLarge,
                 color = if (task.completed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            Text(task.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
