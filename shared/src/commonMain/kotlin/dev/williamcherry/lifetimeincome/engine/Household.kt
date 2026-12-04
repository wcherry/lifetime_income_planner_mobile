package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

// Engine-facing household data, ported from Models/Household.swift. Enum
// serial names are the Rust/Swift raw values, so JSON from either app decodes.

@OptIn(ExperimentalUuidApi::class)
fun newId(): String = Uuid.random().toString().uppercase()

@Serializable
enum class MaritalStatus { @SerialName("single") Single, @SerialName("married") Married, @SerialName("widowed") Widowed }

@Serializable
enum class FilingStatus {
    @SerialName("single") Single,
    @SerialName("married_filing_jointly") MarriedFilingJointly,
    @SerialName("married_filing_separately") MarriedFilingSeparately,
    @SerialName("head_of_household") HeadOfHousehold,
    /** Qualifying widow(er): the married-filing-jointly schedules. */
    @SerialName("qualifying_widow") QualifyingWidow;

    /** Joint-return statuses: a two-person tax household. */
    val isJoint: Boolean get() = this == MarriedFilingJointly || this == QualifyingWidow
}

@Serializable
data class Profile(
    val firstName: String,
    val lastName: String,
    val dateOfBirth: CalendarDate,
    val maritalStatus: MaritalStatus,
    val filingStatus: FilingStatus,
    /** Two-letter state code, e.g. "CA". */
    val state: String,
    val retirementDate: CalendarDate,
    /** Age the plan runs to; the horizon ends at birth year + lifeExpectancy. */
    val lifeExpectancy: Int,
    val spouseFirstName: String? = null,
    val spouseLastName: String? = null,
    val spouseDateOfBirth: CalendarDate? = null,
    val spouseLifeExpectancy: Int? = null,
)

@Serializable
enum class AccountCategory {
    @SerialName("taxable") Taxable,
    @SerialName("tax_deferred") TaxDeferred,
    @SerialName("tax_free") TaxFree,
    /** Pensions, cash-value life insurance: tracked but never drawn down. */
    @SerialName("other") Other,
}

@Serializable
enum class AccountType {
    @SerialName("brokerage") Brokerage,
    @SerialName("savings") Savings,
    @SerialName("checking") Checking,
    @SerialName("money_market") MoneyMarket,
    @SerialName("cd") Cd,
    @SerialName("ira") Ira,
    @SerialName("401k") Traditional401k,
    @SerialName("403b") Traditional403b,
    @SerialName("457") Plan457,
    @SerialName("sep_ira") SepIra,
    @SerialName("roth_ira") RothIra,
    @SerialName("roth_401k") Roth401k,
    @SerialName("hsa") Hsa,
    @SerialName("pension") Pension,
    @SerialName("cash_value_life_insurance") CashValueLifeInsurance,
}

/** Who an account or income source belongs to. */
@Serializable
enum class Owner { @SerialName("self") Primary, @SerialName("spouse") Spouse, @SerialName("joint") Joint }

@Serializable
data class Account(
    val id: String = newId(),
    val name: String,
    val category: AccountCategory,
    val accountType: AccountType,
    val owner: Owner = Owner.Primary,
    val currentBalance: Double,
    /** Expected annual return, percent. */
    val expectedRoi: Double,
    /** Annual dividend yield, percent. */
    val dividendYield: Double = 0.0,
    /** Taxable accounts only; null means basis equals balance. */
    val costBasis: Double? = null,
    val allocationStockPct: Int? = null,
    val allocationBondPct: Int? = null,
    val allocationCashPct: Int? = null,
    val withdrawalRestrictions: String? = null,
    /** Dollars in CASH funds, from holdings (not stored on the account). */
    val cashHoldings: Double? = null,
    /** CDs: when the term ends, from the cash plan. */
    val maturityDate: CalendarDate? = null,
    /** Yield of an investment account's cash fund, percent, from the cash plan. */
    val cashYield: Double? = null,
)

@Serializable
enum class IncomeType {
    @SerialName("social_security") SocialSecurity,
    @SerialName("pension") Pension,
    @SerialName("rental") Rental,
    @SerialName("royalties") Royalties,
    @SerialName("annuity") Annuity,
    @SerialName("employment") Employment,
    @SerialName("consulting") Consulting,
    @SerialName("part_time") PartTime,
}

@Serializable
enum class IncomeFrequency { @SerialName("monthly") Monthly, @SerialName("annual") Annual }

@Serializable
enum class Taxability {
    @SerialName("taxable") Taxable,
    /** Counted at half its amount as ordinary income (e.g. annuities). */
    @SerialName("partially_taxable") PartiallyTaxable,
    @SerialName("tax_free") TaxFree,
}

@Serializable
data class IncomeSource(
    val id: String = newId(),
    val name: String,
    val incomeType: IncomeType,
    val owner: Owner = Owner.Primary,
    val amount: Double,
    val frequency: IncomeFrequency,
    val startDate: CalendarDate,
    val endDate: CalendarDate? = null,
    /** Explicit annual growth, percent. */
    val growthRate: Double = 0.0,
    /** Whether it also grows with the Social Security COLA. */
    val cola: Boolean = false,
    val taxability: Taxability = Taxability.Taxable,
    val notes: String? = null,
)

@Serializable
enum class SpendingCategory {
    @SerialName("essential") Essential,
    @SerialName("discretionary") Discretionary,
    /** Grows with healthcare inflation. */
    @SerialName("healthcare") Healthcare,
    @SerialName("travel") Travel,
    @SerialName("one_time") OneTime,
    @SerialName("charity") Charity,
    @SerialName("taxes") Taxes,
    @SerialName("home_maintenance") HomeMaintenance,
    @SerialName("vehicle_replacement") VehicleReplacement,
    @SerialName("large_purchase") LargePurchase,
}

@Serializable
enum class SpendingFrequency {
    @SerialName("monthly") Monthly,
    @SerialName("annual") Annual,
    /** Lands once, in startYear (default: the plan's current year). */
    @SerialName("one_time") OneTime,
}

@Serializable
data class SpendingItem(
    val id: String = newId(),
    val name: String,
    val category: SpendingCategory,
    val amount: Double,
    val frequency: SpendingFrequency,
    val inflationAdjusted: Boolean,
    val startYear: Int? = null,
    val endYear: Int? = null,
    val notes: String? = null,
)

@Serializable
enum class LifeEventType {
    @SerialName("sell_house") SellHouse,
    @SerialName("buy_home") BuyHome,
    @SerialName("inheritance") Inheritance,
    @SerialName("downsize") Downsize,
    @SerialName("start_medicare") StartMedicare,
    @SerialName("claim_social_security") ClaimSocialSecurity,
    @SerialName("pay_off_mortgage") PayOffMortgage,
    @SerialName("relocate") Relocate,
    @SerialName("large_purchase") LargePurchase,
    @SerialName("gift") Gift,
    @SerialName("death_of_spouse") DeathOfSpouse,
    @SerialName("other") Other,
}

@Serializable
enum class CashFlowDirection { @SerialName("inflow") Inflow, @SerialName("outflow") Outflow }

@Serializable
enum class EventRecurrence { @SerialName("one_time") OneTime, @SerialName("monthly") Monthly, @SerialName("annual") Annual }

@Serializable
data class LifeEvent(
    val id: String = newId(),
    val name: String,
    val eventType: LifeEventType,
    val eventDate: CalendarDate,
    val direction: CashFlowDirection,
    val amount: Double,
    /** A taxable inflow adds to ordinary income. */
    val taxable: Boolean = false,
    val inflationAdjusted: Boolean = false,
    val recurrence: EventRecurrence = EventRecurrence.OneTime,
    val endDate: CalendarDate? = null,
    val notes: String? = null,
)
