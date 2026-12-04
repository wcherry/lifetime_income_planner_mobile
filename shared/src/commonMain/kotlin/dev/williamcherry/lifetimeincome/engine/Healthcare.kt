package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// ACA premium tax credit and Medicare IRMAA engines, ported from
// Healthcare/ACAEngine.swift and IRMAAEngine.swift.

/** How the ACA credit changes over time. [Legacy] applies one curve to every year. */
@Serializable
data class AcaRules(
    /** Last year the table's own (enhanced) curve applies; null means every year. */
    val enhancedThroughYear: Int? = null,
    /** The original curve, for years after [enhancedThroughYear]. Empty falls back to the enhanced curve. */
    val standardPercentages: List<ApplicablePercentageRow> = emptyList(),
    /** On the standard schedule, no credit above this percent of the poverty line. */
    val cliffFplPercent: Double? = null,
    /** Years the poverty guidelines lag the tax year (the Marketplace uses the prior year's). */
    val guidelineLagYears: Int = 0,
) {
    companion object {
        val Legacy = AcaRules()

        /** Enhanced credits through 2025, then the 2026 original schedule (Rev. Proc. 2025-25). */
        val Current = AcaRules(
            enhancedThroughYear = 2025,
            standardPercentages = listOf(
                133.0 to 0.0210, 133.0 to 0.0314, 150.0 to 0.0419, 200.0 to 0.0660,
                250.0 to 0.0844, 300.0 to 0.0996, 400.0 to 0.0996,
            ).map { ApplicablePercentageRow(it.first, it.second) },
            cliffFplPercent = 400.0,
            guidelineLagYears = 1,
        )
    }
}

class AcaTables(
    /** Year the poverty guidelines were published for. */
    val baseYear: Int,
    private val fpl: Map<Int, Double>,
    applicablePercentages: List<Pair<Double, Double>>,
    val rules: AcaRules = AcaRules.Legacy,
) {
    private val applicable = applicablePercentages.stableSorted { a, b -> compareDoubles(a.first, b.first) }
    private val standard = rules.standardPercentages.map { it.fplPercent to it.applicablePercentage }
        .stableSorted { a, b -> compareDoubles(a.first, b.first) }

    val fplByHouseholdSize: Map<Int, Double> get() = fpl
    val applicablePoints: List<Pair<Double, Double>> get() = applicable

    fun baseFpl(householdSize: Int): Double {
        fpl[householdSize]?.let { return it }
        fpl.keys.filter { it <= householdSize }.maxOrNull()?.let { return fpl.getValue(it) }
        fpl.keys.minOrNull()?.let { return fpl.getValue(it) }
        return 0.0
    }

    fun applicablePercentage(fplPercent: Double): Double = interpolate(applicable, fplPercent)

    /** The poverty line for a tax year: base guidelines, indexed, lagged by the rules. */
    fun povertyLine(year: Int, inflationRate: Double, householdSize: Int): Double {
        val factor = inflationFactor(baseYear, year - rules.guidelineLagYears, inflationRate)
        return baseFpl(maxOf(householdSize, 1)) * factor
    }

    /** Highest MAGI that still gets a credit in [year], or null without a cutoff. */
    fun cutoffMagi(year: Int, inflationRate: Double, householdSize: Int): Double? {
        val cliff = rules.cliffFplPercent
        if (isEnhanced(year) || cliff == null) return null
        return povertyLine(year, inflationRate, householdSize) * cliff / 100
    }

    fun isEnhanced(year: Int): Boolean = rules.enhancedThroughYear?.let { year <= it } ?: true

    fun applicablePercentage(fplPercent: Double, year: Int): Double =
        if (isEnhanced(year) || standard.isEmpty()) applicablePercentage(fplPercent) else interpolate(standard, fplPercent)

    override fun equals(other: Any?): Boolean = other is AcaTables && baseYear == other.baseYear &&
        fpl == other.fpl && applicable == other.applicable && rules == other.rules

    override fun hashCode(): Int = baseYear * 31 + fpl.hashCode()

    companion object {
        fun interpolate(points: List<Pair<Double, Double>>, fplPercent: Double): Double {
            val first = points.firstOrNull() ?: return 0.0
            if (fplPercent <= first.first) return first.second
            for (i in 0 until points.size - 1) {
                val (x0, y0) = points[i]
                val (x1, y1) = points[i + 1]
                if (fplPercent <= x1) {
                    val t = if (x1 > x0) (fplPercent - x0) / (x1 - x0) else 0.0
                    return y0 + t * (y1 - y0)
                }
            }
            return points.last().second
        }

        /** 2025 HHS guidelines: $15,650 for one person plus $5,500 per additional person. */
        val Default2025 = AcaTables(
            baseYear = 2025,
            fpl = (1..8).associateWith { 15_650 + 5_500 * (it - 1).toDouble() },
            applicablePercentages = listOf(150.0 to 0.0, 200.0 to 0.02, 250.0 to 0.04, 300.0 to 0.06, 400.0 to 0.085),
        )

        /** The app's built-in parameters: 2025 guidelines and curve, then the original schedule from 2026. */
        val BuiltIn = AcaTables(2025, Default2025.fpl, Default2025.applicable, AcaRules.Current)
    }
}

data class AcaInput(
    val year: Int,
    val inflationRate: Double,
    val magi: Double,
    val householdSize: Int,
    val benchmarkAnnualPremium: Double,
)

data class AcaResult(
    val magi: Double = 0.0,
    val federalPovertyLine: Double = 0.0,
    val fplPercent: Double = 0.0,
    val applicablePercentage: Double = 0.0,
    val expectedContribution: Double = 0.0,
    val benchmarkPremium: Double = 0.0,
    val subsidy: Double = 0.0,
    val eligible: Boolean = false,
)

object ACAEngine {
    fun computeSubsidy(input: AcaInput, tables: AcaTables): AcaResult {
        val fpl = tables.povertyLine(input.year, input.inflationRate, input.householdSize)
        val magi = mx(input.magi, 0.0)
        val fplPercent = if (fpl > 0) magi / fpl * 100 else 0.0
        var eligible = input.benchmarkAnnualPremium > 0 && fpl > 0 && fplPercent >= 100
        val cliff = tables.rules.cliffFplPercent
        if (!tables.isEnhanced(input.year) && cliff != null && fplPercent > cliff) eligible = false
        val applicable = tables.applicablePercentage(fplPercent, input.year)
        val expected = applicable * magi
        return AcaResult(
            magi = magi,
            federalPovertyLine = fpl,
            fplPercent = fplPercent,
            applicablePercentage = applicable,
            expectedContribution = expected,
            benchmarkPremium = input.benchmarkAnnualPremium,
            subsidy = if (eligible) mx(input.benchmarkAnnualPremium - expected, 0.0) else 0.0,
            eligible = eligible,
        )
    }
}

/** Which CMS bracket schedule a filing status maps to. */
@Serializable
enum class IrmaaFilingGroup {
    @SerialName("single") Single,
    @SerialName("married_filing_jointly") MarriedFilingJointly,
    @SerialName("married_filing_separately") MarriedFilingSeparately;

    companion object {
        fun of(fs: FilingStatus): IrmaaFilingGroup = when (fs) {
            FilingStatus.MarriedFilingJointly, FilingStatus.QualifyingWidow -> MarriedFilingJointly
            FilingStatus.MarriedFilingSeparately -> MarriedFilingSeparately
            FilingStatus.Single, FilingStatus.HeadOfHousehold -> Single
        }
    }
}

@Serializable
data class IrmaaBracketRow(
    val filingGroup: IrmaaFilingGroup,
    val magiThreshold: Double,
    val partBSurchargeMonthly: Double,
    val partDSurchargeMonthly: Double,
)

class IrmaaTables(val baseYear: Int, rows: List<IrmaaBracketRow>) {
    data class Bracket(val threshold: Double, val partBMonthly: Double, val partDMonthly: Double)

    private val groups: Map<IrmaaFilingGroup, List<Bracket>> = rows
        .groupBy { it.filingGroup }
        .mapValues { (_, r) ->
            r.map { Bracket(it.magiThreshold, it.partBSurchargeMonthly, it.partDSurchargeMonthly) }
                .stableSorted { a, b -> compareDoubles(a.threshold, b.threshold) }
        }

    fun brackets(group: IrmaaFilingGroup): List<Bracket> = groups[group] ?: emptyList()

    /** The smallest indexed threshold strictly above [magi]; null at or above the top tier. */
    fun nextThreshold(group: IrmaaFilingGroup, asOfYear: Int, inflationRate: Double, magi: Double): Double? {
        val factor = inflationFactor(baseYear, asOfYear, inflationRate)
        return brackets(group).asSequence().map { it.threshold * factor }.firstOrNull { it > magi }
    }

    override fun equals(other: Any?): Boolean = other is IrmaaTables && baseYear == other.baseYear && groups == other.groups
    override fun hashCode(): Int = baseYear * 31 + groups.hashCode()

    companion object {
        val Default2025: IrmaaTables by lazy { IrmaaTables(2025, default2025Rows()) }

        fun default2025Rows(): List<IrmaaBracketRow> {
            val rows = mutableListOf<IrmaaBracketRow>()
            fun add(group: IrmaaFilingGroup, tiers: List<Triple<Double, Double, Double>>) {
                tiers.mapTo(rows) { IrmaaBracketRow(group, it.first, it.second, it.third) }
            }
            add(IrmaaFilingGroup.Single, listOf(
                Triple(106_000.0, 74.00, 13.70), Triple(133_000.0, 185.00, 35.30), Triple(167_000.0, 295.90, 57.00),
                Triple(200_000.0, 406.90, 78.60), Triple(500_000.0, 443.90, 85.60),
            ))
            add(IrmaaFilingGroup.MarriedFilingJointly, listOf(
                Triple(212_000.0, 74.00, 13.70), Triple(266_000.0, 185.00, 35.30), Triple(334_000.0, 295.90, 57.00),
                Triple(400_000.0, 406.90, 78.60), Triple(750_000.0, 443.90, 85.60),
            ))
            add(IrmaaFilingGroup.MarriedFilingSeparately, listOf(
                Triple(106_000.0, 406.90, 78.60), Triple(394_000.0, 443.90, 85.60),
            ))
            return rows
        }
    }
}

data class IrmaaInput(
    val year: Int,
    val inflationRate: Double,
    /** MAGI from two years prior; null means no surcharge. */
    val lookbackMagi: Double?,
    val filingGroup: IrmaaFilingGroup,
)

data class IrmaaResult(
    val lookbackMagi: Double = 0.0,
    val hasLookbackData: Boolean = false,
    val partBSurchargeMonthly: Double = 0.0,
    val partDSurchargeMonthly: Double = 0.0,
    val applies: Boolean = false,
)

object IRMAAEngine {
    fun compute(input: IrmaaInput, tables: IrmaaTables): IrmaaResult {
        val magi = input.lookbackMagi ?: return IrmaaResult()
        val factor = inflationFactor(tables.baseYear, input.year, input.inflationRate)
        var tier: IrmaaTables.Bracket? = null
        for (b in tables.brackets(input.filingGroup)) {
            if (magi >= b.threshold * factor) tier = b else break
        }
        return IrmaaResult(
            lookbackMagi = magi,
            hasLookbackData = true,
            partBSurchargeMonthly = tier?.partBMonthly ?: 0.0,
            partDSurchargeMonthly = tier?.partDMonthly ?: 0.0,
            applies = tier != null,
        )
    }
}
