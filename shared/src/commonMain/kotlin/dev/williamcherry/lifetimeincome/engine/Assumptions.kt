package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class WithdrawalStrategy {
    @SerialName("conventional") Conventional,
    @SerialName("tax_optimized") TaxOptimized,
    @SerialName("maximize_income") MaximizeIncome,
}

@Serializable
enum class RothConversionMode {
    @SerialName("fixed_ceiling") FixedCeiling,
    @SerialName("irmaa_aware") IrmaaAware,
    @SerialName("aca_aware") AcaAware,
}

/** Planning assumptions; rates are percentages. Defaults match the Rust constants. */
@Serializable
data class PlanAssumptions(
    val inflationRate: Double = 2.5,
    val investmentReturnRate: Double = 6.0,
    val healthcareInflationRate: Double = 4.5,
    val socialSecurityColaRate: Double = 2.0,
    /** Taxable-income ceiling Roth conversions fill to; 0 disables. */
    val rothConversionCeiling: Double = 0.0,
    val rothConversionStartYear: Int? = null,
    val rothConversionEndYear: Int? = null,
    val withdrawalStrategy: WithdrawalStrategy = WithdrawalStrategy.Conventional,
    /** ACA benchmark annual premium; 0 disables ACA modeling. */
    val acaBenchmarkAnnualPremium: Double = 0.0,
    /** Medicare Part B annual premium per person; 0 disables Medicare costs. */
    val medicarePartBAnnualPremium: Double = 2_220.0,
    /** Never draw a tax-deferred account before its owner turns 59½. */
    val avoidEarlyWithdrawalPenalty: Boolean = false,
    val medicareEnrollmentAge: Int = 65,
    val rothConversionMode: RothConversionMode = RothConversionMode.FixedCeiling,
) {
    companion object {
        val Default = PlanAssumptions()
    }
}
