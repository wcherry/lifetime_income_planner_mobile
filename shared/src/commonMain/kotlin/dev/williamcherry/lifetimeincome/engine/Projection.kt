package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Projection output (Models/Projection.swift). Property names are the
// camelCase form of the Rust snake_case names, so snake_case encoding
// reproduces the Rust JSON the parity tests compare against.

@Serializable
data class ProjectionAssumptions(
    val inflationRate: Double,
    val investmentReturnRate: Double,
    val healthcareInflationRate: Double,
    val socialSecurityColaRate: Double,
    val rothConversionCeiling: Double,
    val rothConversionStartYear: Int? = null,
    val rothConversionEndYear: Int? = null,
    val withdrawalStrategy: WithdrawalStrategy,
    val acaBenchmarkAnnualPremium: Double,
    val medicarePartBAnnualPremium: Double,
    val avoidEarlyWithdrawalPenalty: Boolean,
    val medicareEnrollmentAge: Int,
    val rothConversionMode: RothConversionMode,
    val isDefault: Boolean,
) {
    companion object {
        fun of(a: PlanAssumptions, isDefault: Boolean) = ProjectionAssumptions(
            a.inflationRate, a.investmentReturnRate, a.healthcareInflationRate, a.socialSecurityColaRate,
            a.rothConversionCeiling, a.rothConversionStartYear, a.rothConversionEndYear, a.withdrawalStrategy,
            a.acaBenchmarkAnnualPremium, a.medicarePartBAnnualPremium, a.avoidEarlyWithdrawalPenalty,
            a.medicareEnrollmentAge, a.rothConversionMode, isDefault,
        )
    }
}

@Serializable
data class ProjectionSummary(
    val currentNetWorth: Double,
    val projectedEndingBalance: Double,
    val totalLifetimeIncome: Double,
    val totalLifetimeSpending: Double,
    val totalLifetimeWithdrawals: Double,
    val totalLifetimeTaxes: Double,
    val totalLifetimeFederalTaxes: Double,
    val totalLifetimeStateTaxes: Double,
    val totalLifetimeRothConversions: Double,
    val totalLifetimeAcaSubsidies: Double,
    val totalLifetimeMedicarePremiums: Double,
    val totalLifetimeIrmaaSurcharges: Double,
    val totalLifetimeRmd: Double,
    val totalLifetimeSocialSecurity: Double,
    /** First year spending couldn't be fully funded. */
    val depletionYear: Int? = null,
)

/** One year's tax detail; dollars rounded to cents, rates as fractions. */
@Serializable
data class YearTax(
    val ordinaryIncome: Double,
    val qualifiedDividends: Double,
    val capitalGains: Double,
    val socialSecurityBenefits: Double,
    val taxableSocialSecurity: Double,
    val adjustedGrossIncome: Double,
    val magi: Double,
    val standardDeduction: Double,
    val taxableIncome: Double,
    val federalOrdinaryTax: Double,
    val federalCapitalGainsTax: Double,
    val earlyWithdrawalPenalty: Double,
    val federalTax: Double,
    val stateTaxableIncome: Double,
    val stateStandardDeduction: Double,
    val stateTax: Double,
    val stateMarginalRate: Double,
    val propertyTax: Double,
    val totalTax: Double,
    val effectiveRate: Double,
    val marginalRate: Double,
)

@Serializable
data class YearAca(
    val eligible: Boolean = false,
    val magi: Double = 0.0,
    val federalPovertyLine: Double = 0.0,
    val fplPercent: Double = 0.0,
    val applicablePercentage: Double = 0.0,
    val expectedContribution: Double = 0.0,
    val benchmarkPremium: Double = 0.0,
    val subsidy: Double = 0.0,
)

@Serializable
data class YearIrmaa(
    val applies: Boolean = false,
    val hasLookbackData: Boolean = false,
    val lookbackYear: Int = 0,
    val lookbackMagi: Double = 0.0,
    val partBSurchargeMonthly: Double = 0.0,
    val partDSurchargeMonthly: Double = 0.0,
    val enrolledCount: Int = 0,
    val totalSurcharge: Double = 0.0,
)

@Serializable
data class LifeEventOccurrence(val name: String, /** Inflows positive. */ val amount: Double)

@Serializable
data class Milestone(val label: String, val detail: String, val age: Int, val isRegulatory: Boolean)

@Serializable
data class YearAccountBalance(
    val accountId: String,
    val accountName: String,
    val category: AccountCategory,
    val startingBalance: Double,
    val endingBalance: Double,
    val change: Double,
)

@Serializable
enum class WithdrawalOrder { @SerialName("taxable_first") TaxableFirst, @SerialName("tax_deferred_first") TaxDeferredFirst }

@Serializable
data class YearProjection(
    val year: Int,
    val primaryAge: Int,
    val spouseAge: Int? = null,
    val startingBalance: Double,
    val income: Double,
    val spending: Double,
    val lifeEventsNet: Double,
    val lifeEvents: List<LifeEventOccurrence>,
    val milestones: List<Milestone>,
    val growth: Double,
    val withdrawals: Double,
    val rmdAmount: Double,
    val medicarePremiums: Double,
    val irmaaSurcharge: Double,
    val contributions: Double,
    val rothConversion: Double,
    val taxes: Double,
    val tax: YearTax,
    val withdrawalOrder: WithdrawalOrder,
    val aca: YearAca,
    val irmaa: YearIrmaa,
    val endingBalance: Double,
    val accountBalances: List<YearAccountBalance>,
    val shortfall: Double,
    val withdrawalSources: List<QuarterWithdrawal>,
    /** The cash buffer's year, with cash management on. */
    val cashFunding: YearCashFunding? = null,
    /** What the dynamic spending rule did, with a strategy on. */
    val spendingAdjustment: YearSpendingAdjustment? = null,
)

@Serializable
data class QuarterWithdrawal(val accountId: String, val accountName: String, val category: AccountCategory, val amount: Double)

@Serializable
data class QuarterProjection(
    val label: String,
    val year: Int,
    val quarter: Int,
    val income: Double,
    val spending: Double,
    val estimatedTax: Double,
    val totalWithdrawal: Double,
    val withdrawals: List<QuarterWithdrawal>,
)

@Serializable
data class EstimatedTaxPayment(val label: String, val period: String, /** YYYY-MM-DD. */ val dueDate: String, val amount: Double)

@Serializable
data class EstimatedTaxes(val taxYear: Int, val total: Double, val note: String, val payments: List<EstimatedTaxPayment>)

@Serializable
data class ProjectionResponse(
    val currentYear: Int,
    val startYear: Int,
    val endYear: Int,
    val assumptions: ProjectionAssumptions,
    val summary: ProjectionSummary,
    val annual: List<YearProjection>,
    val quarterly: List<QuarterProjection>,
    val estimatedTaxes: EstimatedTaxes,
) {
    fun year(y: Int): YearProjection = annual.first { it.year == y }
}
