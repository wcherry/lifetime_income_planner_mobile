package dev.williamcherry.lifetimeincome.app

import dev.williamcherry.lifetimeincome.engine.AccountCategory
import dev.williamcherry.lifetimeincome.engine.AccountType
import dev.williamcherry.lifetimeincome.engine.CashDesignation
import dev.williamcherry.lifetimeincome.engine.CashFlowDirection
import dev.williamcherry.lifetimeincome.engine.CashFundingTiming
import dev.williamcherry.lifetimeincome.engine.EventRecurrence
import dev.williamcherry.lifetimeincome.engine.FilingStatus
import dev.williamcherry.lifetimeincome.engine.IncomeFrequency
import dev.williamcherry.lifetimeincome.engine.IncomeType
import dev.williamcherry.lifetimeincome.engine.LifeEventType
import dev.williamcherry.lifetimeincome.engine.MaritalStatus
import dev.williamcherry.lifetimeincome.engine.Owner
import dev.williamcherry.lifetimeincome.engine.RothConversionMode
import dev.williamcherry.lifetimeincome.engine.SpendingAction
import dev.williamcherry.lifetimeincome.engine.SpendingCategory
import dev.williamcherry.lifetimeincome.engine.SpendingFrequency
import dev.williamcherry.lifetimeincome.engine.SpendingStrategy
import dev.williamcherry.lifetimeincome.engine.Taxability
import dev.williamcherry.lifetimeincome.engine.WithdrawalStrategy
import kotlin.math.abs
import kotlin.math.roundToLong

// User-facing names, matching the Mac app's DisplayNames.swift.

val MaritalStatus.label get() = when (this) {
    MaritalStatus.Single -> "Single"
    MaritalStatus.Married -> "Married"
    MaritalStatus.Widowed -> "Widowed"
}

val FilingStatus.label get() = when (this) {
    FilingStatus.Single -> "Single"
    FilingStatus.MarriedFilingJointly -> "Married filing jointly"
    FilingStatus.MarriedFilingSeparately -> "Married filing separately"
    FilingStatus.HeadOfHousehold -> "Head of household"
    FilingStatus.QualifyingWidow -> "Qualifying widow(er)"
}

val AccountCategory.label get() = when (this) {
    AccountCategory.Taxable -> "Taxable"
    AccountCategory.TaxDeferred -> "Tax-deferred"
    AccountCategory.TaxFree -> "Tax-free"
    AccountCategory.Other -> "Other"
}

/** The account types that naturally belong to a tax category. */
val AccountCategory.accountTypes: List<AccountType> get() = when (this) {
    AccountCategory.Taxable -> listOf(AccountType.Brokerage, AccountType.Savings, AccountType.Checking, AccountType.MoneyMarket, AccountType.Cd)
    AccountCategory.TaxDeferred -> listOf(AccountType.Ira, AccountType.Traditional401k, AccountType.Traditional403b, AccountType.Plan457, AccountType.SepIra)
    AccountCategory.TaxFree -> listOf(AccountType.RothIra, AccountType.Roth401k, AccountType.Hsa)
    AccountCategory.Other -> listOf(AccountType.Pension, AccountType.CashValueLifeInsurance)
}

val AccountType.naturalCategory: AccountCategory
    get() = AccountCategory.entries.firstOrNull { this in it.accountTypes } ?: AccountCategory.Other

val AccountType.label get() = when (this) {
    AccountType.Brokerage -> "Brokerage"
    AccountType.Savings -> "Savings"
    AccountType.Checking -> "Checking"
    AccountType.MoneyMarket -> "Money market"
    AccountType.Cd -> "CD"
    AccountType.Ira -> "Traditional IRA"
    AccountType.Traditional401k -> "401(k)"
    AccountType.Traditional403b -> "403(b)"
    AccountType.Plan457 -> "457"
    AccountType.SepIra -> "SEP IRA"
    AccountType.RothIra -> "Roth IRA"
    AccountType.Roth401k -> "Roth 401(k)"
    AccountType.Hsa -> "HSA"
    AccountType.Pension -> "Pension"
    AccountType.CashValueLifeInsurance -> "Cash value life insurance"
}

val Owner.label get() = when (this) {
    Owner.Primary -> "Self"
    Owner.Spouse -> "Spouse"
    Owner.Joint -> "Joint"
}

val IncomeType.label get() = when (this) {
    IncomeType.SocialSecurity -> "Social Security"
    IncomeType.Pension -> "Pension"
    IncomeType.Rental -> "Rental income"
    IncomeType.Royalties -> "Royalties"
    IncomeType.Annuity -> "Annuity"
    IncomeType.Employment -> "Employment"
    IncomeType.Consulting -> "Consulting"
    IncomeType.PartTime -> "Part-time work"
}

val IncomeFrequency.label get() = when (this) {
    IncomeFrequency.Monthly -> "Monthly"
    IncomeFrequency.Annual -> "Annual"
}

val Taxability.label get() = when (this) {
    Taxability.Taxable -> "Fully taxable"
    Taxability.PartiallyTaxable -> "Partially taxable"
    Taxability.TaxFree -> "Tax-free"
}

val SpendingCategory.label get() = when (this) {
    SpendingCategory.Essential -> "Essential"
    SpendingCategory.Discretionary -> "Discretionary"
    SpendingCategory.Healthcare -> "Healthcare"
    SpendingCategory.Travel -> "Travel"
    SpendingCategory.OneTime -> "One-time expense"
    SpendingCategory.Charity -> "Charity"
    SpendingCategory.Taxes -> "Taxes"
    SpendingCategory.HomeMaintenance -> "Home maintenance"
    SpendingCategory.VehicleReplacement -> "Vehicle replacement"
    SpendingCategory.LargePurchase -> "Large purchase"
}

val SpendingFrequency.label get() = when (this) {
    SpendingFrequency.Monthly -> "Monthly"
    SpendingFrequency.Annual -> "Annual"
    SpendingFrequency.OneTime -> "One-time"
}

val LifeEventType.label get() = when (this) {
    LifeEventType.SellHouse -> "Sell house"
    LifeEventType.BuyHome -> "Buy home / property"
    LifeEventType.Inheritance -> "Inheritance"
    LifeEventType.Downsize -> "Downsize"
    LifeEventType.StartMedicare -> "Start Medicare"
    LifeEventType.ClaimSocialSecurity -> "Claim Social Security"
    LifeEventType.PayOffMortgage -> "Pay off mortgage"
    LifeEventType.Relocate -> "Move to another state"
    LifeEventType.LargePurchase -> "Large purchase / vacation"
    LifeEventType.Gift -> "Gift"
    LifeEventType.DeathOfSpouse -> "Death of spouse"
    LifeEventType.Other -> "Other"
}

val CashFlowDirection.label get() = when (this) {
    CashFlowDirection.Inflow -> "Money in"
    CashFlowDirection.Outflow -> "Money out"
}

val CashDesignation.label get() = when (this) {
    CashDesignation.Operating -> "Operating (pays the bills)"
    CashDesignation.Reserve -> "Reserve (the floor)"
}

val CashFundingTiming.label get() = when (this) {
    CashFundingTiming.FullQuarter -> "Always fund the next quarter and top up the reserve"
    CashFundingTiming.SkipReserveAfterDownMarket -> "After a down market, fund the next quarter only and leave the reserve gap"
}

fun reserveRebuildLabel(quarters: Int) = if (quarters == 1) "At the next funding" else "Over $quarters quarters"

val EventRecurrence.label get() = when (this) {
    EventRecurrence.OneTime -> "One-time"
    EventRecurrence.Monthly -> "Monthly"
    EventRecurrence.Annual -> "Annual"
}

val WithdrawalStrategy.label get() = when (this) {
    WithdrawalStrategy.Conventional -> "Conventional (taxable → tax-deferred → tax-free)"
    WithdrawalStrategy.TaxOptimized -> "Tax-optimized (minimize tax at the margin each year)"
    WithdrawalStrategy.MaximizeIncome -> "Maximize income (fill brackets now to reduce future RMD tax)"
}

val RothConversionMode.label get() = when (this) {
    RothConversionMode.FixedCeiling -> "Fixed ceiling (a flat taxable-income target)"
    RothConversionMode.IrmaaAware -> "IRMAA & RMD aware (the next Medicare IRMAA tier)"
    RothConversionMode.AcaAware -> "ACA aware (stay under the ACA subsidy cutoff)"
}

val SpendingStrategy.label get() = when (this) {
    SpendingStrategy.Fixed -> "Fixed: spend the plan as entered"
    SpendingStrategy.Guardrails -> "Guardrails: cut or raise flexible spending as the withdrawal rate moves"
    SpendingStrategy.VariablePercentage -> "Variable percentage: spend a share of the portfolio each year"
}

val SpendingStrategy.shortLabel get() = when (this) {
    SpendingStrategy.Fixed -> "Fixed"
    SpendingStrategy.Guardrails -> "Guardrails"
    SpendingStrategy.VariablePercentage -> "Variable percentage"
}

val SpendingAction.label get() = when (this) {
    SpendingAction.None -> "As planned"
    SpendingAction.Cut -> "Cut at the upper guardrail"
    SpendingAction.Raise -> "Raised at the lower guardrail"
    SpendingAction.InflationSkipped -> "Inflation increase skipped after a losing year"
    SpendingAction.Percentage -> "Set from the portfolio"
}

val usStates: List<Pair<String, String>> = listOf(
    "AL" to "Alabama", "AK" to "Alaska", "AZ" to "Arizona", "AR" to "Arkansas", "CA" to "California",
    "CO" to "Colorado", "CT" to "Connecticut", "DE" to "Delaware", "DC" to "District of Columbia",
    "FL" to "Florida", "GA" to "Georgia", "HI" to "Hawaii", "ID" to "Idaho", "IL" to "Illinois",
    "IN" to "Indiana", "IA" to "Iowa", "KS" to "Kansas", "KY" to "Kentucky", "LA" to "Louisiana",
    "ME" to "Maine", "MD" to "Maryland", "MA" to "Massachusetts", "MI" to "Michigan", "MN" to "Minnesota",
    "MS" to "Mississippi", "MO" to "Missouri", "MT" to "Montana", "NE" to "Nebraska", "NV" to "Nevada",
    "NH" to "New Hampshire", "NJ" to "New Jersey", "NM" to "New Mexico", "NY" to "New York",
    "NC" to "North Carolina", "ND" to "North Dakota", "OH" to "Ohio", "OK" to "Oklahoma", "OR" to "Oregon",
    "PA" to "Pennsylvania", "RI" to "Rhode Island", "SC" to "South Carolina", "SD" to "South Dakota",
    "TN" to "Tennessee", "TX" to "Texas", "UT" to "Utah", "VT" to "Vermont", "VA" to "Virginia",
    "WA" to "Washington", "WV" to "West Virginia", "WI" to "Wisconsin", "WY" to "Wyoming",
)

// MARK: Numbers

private fun grouped(whole: Long): String {
    val digits = whole.toString()
    val out = StringBuilder()
    for ((i, c) in digits.withIndex()) {
        if (i > 0 && (digits.length - i) % 3 == 0) out.append(',')
        out.append(c)
    }
    return out.toString()
}

/** Whole dollars: `$1,234,567`, `−$1,200`. */
fun money(value: Double): String {
    val whole = abs(value).roundToLong()
    return (if (value < 0 && whole != 0L) "−$" else "$") + grouped(whole)
}

/** Short dollars for chart axes and tiles: `$1.2M`, `$850K`. */
fun compactMoney(value: Double): String {
    val a = abs(value)
    val sign = if (value < 0) "−" else ""
    return when {
        a >= 999_500_000 -> "$sign$${decimal(a / 1e9, 1)}B"
        a >= 999_500 -> "$sign$${decimal(a / 1e6, if (a >= 9.995e6) 1 else 2)}M"
        a >= 1_000 -> "$sign$${(a / 1e3).roundToLong()}K"
        else -> "$sign$${a.roundToLong()}"
    }
}

/** [value] with [places] decimals, trailing zeros dropped. */
fun decimal(value: Double, places: Int): String {
    var factor = 1L
    repeat(places) { factor *= 10 }
    val scaled = (abs(value) * factor).roundToLong()
    val whole = scaled / factor
    var frac = (scaled % factor).toString().padStart(places, '0').trimEnd('0')
    if (places == 0) frac = ""
    val sign = if (value < 0 && scaled != 0L) "−" else ""
    return sign + grouped(whole) + if (frac.isEmpty()) "" else ".$frac"
}

/** A rate held as a fraction (0.042) shown as a percentage: `4.2%`. */
fun percentOf(fraction: Double, places: Int = 1) = decimal(fraction * 100, places) + "%"

/** A plain number for an editable field: no grouping, no trailing zeros. */
fun fieldText(value: Double): String {
    if (value == value.roundToLong().toDouble() && abs(value) < 1e15) return value.roundToLong().toString()
    return decimal(value, 4).replace(",", "").replace("−", "-")
}

/** Parse a typed number, allowing `$`, `,` and `%`. */
fun parseNumber(text: String): Double? =
    text.trim().replace(",", "").replace("$", "").replace("%", "").replace("−", "-").takeIf { it.isNotEmpty() }?.toDoubleOrNull()
