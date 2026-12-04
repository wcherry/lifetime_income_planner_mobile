package dev.williamcherry.lifetimeincome.engine

// Tax engine, ported from Tax/TaxEngine.swift (originally Rust `tax.rs`):
// federal ordinary tax, state tax, preferential rates on gains and qualified
// dividends, and the Social Security provisional-income worksheet. Brackets
// and deductions index for inflation from the tables' base year; the Social
// Security thresholds don't.

data class TaxInput(
    val year: Int,
    val filingStatus: FilingStatus,
    val inflationRate: Double = 0.0,
    /** Taxpayers 65+ (0, 1 or 2) for the extra standard deduction. */
    val seniors65Plus: Int = 0,
    /** Ordinary taxable income excluding Social Security. */
    val ordinaryIncome: Double = 0.0,
    val qualifiedDividends: Double = 0.0,
    val longTermCapitalGains: Double = 0.0,
    /** Gross Social Security benefits. */
    val socialSecurityBenefits: Double = 0.0,
    val state: String,
    /** §72(t) additional tax, folded into federal and total tax. */
    val earlyWithdrawalPenalty: Double = 0.0,
)

data class TaxResult(
    val taxableSocialSecurity: Double = 0.0,
    val adjustedGrossIncome: Double = 0.0,
    val standardDeduction: Double = 0.0,
    val taxableIncome: Double = 0.0,
    val federalOrdinaryTax: Double = 0.0,
    val federalCapitalGainsTax: Double = 0.0,
    val earlyWithdrawalPenalty: Double = 0.0,
    val federalTax: Double = 0.0,
    val stateTaxableIncome: Double = 0.0,
    val stateStandardDeduction: Double = 0.0,
    val stateTax: Double = 0.0,
    val stateMarginalRate: Double = 0.0,
    val totalTax: Double = 0.0,
    val effectiveRate: Double = 0.0,
    val marginalRate: Double = 0.0,
)

object TaxEngine {
    fun compute(input: TaxInput, tables: TaxTables): TaxResult {
        val status = input.filingStatus
        val factor = inflationFactor(tables.baseYear, input.year, input.inflationRate)
        val params = tables.filingParams(status)

        val preferential = mx(input.qualifiedDividends, 0.0) + mx(input.longTermCapitalGains, 0.0)
        val otherAgi = mx(input.ordinaryIncome, 0.0) + preferential
        val taxableSS = taxableSocialSecurity(params.ssBaseThreshold, params.ssSecondThreshold,
                                              input.socialSecurityBenefits, otherAgi)
        val agi = otherAgi + taxableSS
        val deduction = (params.standardDeduction + params.additionalSeniorDeduction * input.seniors65Plus.toDouble()) * factor
        val taxableIncome = mx(agi - deduction, 0.0)

        // The deduction reduces ordinary income first, then the preferential stack.
        val preferentialTaxable = mn(preferential, taxableIncome)
        val ordinaryTaxable = taxableIncome - preferentialTaxable

        val ordinaryBrackets = tables.ordinaryBrackets(status)
        val federalOrdinary = bracketTaxOnSlice(ordinaryBrackets, factor, 0.0, ordinaryTaxable)
        val federalPref = bracketTaxOnSlice(tables.capitalGainsBrackets(status), factor,
                                            ordinaryTaxable, ordinaryTaxable + preferentialTaxable)
        val federalTax = federalOrdinary + federalPref + input.earlyWithdrawalPenalty

        val state = tables.stateTax(input.state, status, mx(input.ordinaryIncome, 0.0), preferential, taxableSS, factor)
        val totalTax = federalTax + state.tax
        val grossIncome = otherAgi + mx(input.socialSecurityBenefits, 0.0)

        return TaxResult(
            taxableSocialSecurity = taxableSS,
            adjustedGrossIncome = agi,
            standardDeduction = deduction,
            taxableIncome = taxableIncome,
            federalOrdinaryTax = federalOrdinary,
            federalCapitalGainsTax = federalPref,
            earlyWithdrawalPenalty = input.earlyWithdrawalPenalty,
            federalTax = federalTax,
            stateTaxableIncome = state.taxableIncome,
            stateStandardDeduction = state.standardDeduction,
            stateTax = state.tax,
            stateMarginalRate = state.marginalRate,
            totalTax = totalTax,
            effectiveRate = if (grossIncome > 0) totalTax / grossIncome else 0.0,
            marginalRate = marginalRate(ordinaryBrackets, ordinaryTaxable, factor),
        )
    }

    /** Taxable Social Security per the IRS worksheet; [otherAgi] excludes Social Security. */
    fun taxableSocialSecurity(base: Double, second: Double, benefits: Double, otherAgi: Double): Double {
        if (benefits <= 0) return 0.0
        val provisional = otherAgi + 0.5 * benefits
        return if (provisional <= base) {
            0.0
        } else if (provisional <= second) {
            mn(0.5 * (provisional - base), 0.5 * benefits)
        } else {
            val lowerTier = mn(0.5 * (second - base), 0.5 * benefits)
            mn(0.85 * (provisional - second) + lowerTier, 0.85 * benefits)
        }
    }

    /** Tax on the slice [lo, hi) of a schedule whose floors are scaled by [factor]. */
    fun bracketTaxOnSlice(brackets: List<TaxBracket>, factor: Double, lo: Double, hi: Double): Double {
        if (hi <= lo) return 0.0
        var tax = 0.0
        for (i in brackets.indices) {
            val floor = brackets[i].floor * factor
            val ceil = if (i + 1 < brackets.size) brackets[i + 1].floor * factor else Double.POSITIVE_INFINITY
            val a = mx(lo, floor)
            val b = mn(hi, ceil)
            if (b > a) tax += (b - a) * brackets[i].rate
        }
        return tax
    }

    /** Marginal rate at a taxable income for a schedule. */
    fun marginalRate(brackets: List<TaxBracket>, income: Double, factor: Double): Double {
        var rate = brackets.firstOrNull()?.rate ?: 0.0
        for (b in brackets) {
            if (income > b.floor * factor) rate = b.rate else break
        }
        return rate
    }
}
