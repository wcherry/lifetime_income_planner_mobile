package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Income at or above [floor] (to the next bracket's floor) is taxed at [rate], a fraction. */
@Serializable
data class TaxBracket(val floor: Double, val rate: Double)

@Serializable
data class FilingParams(
    val standardDeduction: Double,
    val additionalSeniorDeduction: Double,
    val ssBaseThreshold: Double,
    val ssSecondThreshold: Double,
) {
    companion object {
        val Zero = FilingParams(0.0, 0.0, 0.0, 0.0)
    }
}

@Serializable
data class StateParams(
    val standardDeduction: Double,
    val taxesSocialSecurity: Boolean,
    val taxesCapitalGainsAsOrdinary: Boolean,
) {
    companion object {
        /** The no-income-tax fallback for an unknown state. */
        val None = StateParams(0.0, taxesSocialSecurity = false, taxesCapitalGainsAsOrdinary = true)
    }
}

@Serializable
enum class BracketKind { @SerialName("ordinary") Ordinary, @SerialName("capital_gains") CapitalGains }

@Serializable
data class BracketRow(val kind: BracketKind, val filingStatus: FilingStatus, val floor: Double, val rate: Double)

@Serializable
data class FilingParamRow(val filingStatus: FilingStatus, val params: FilingParams)

@Serializable
data class StateBracketRow(val state: String, val filingStatus: FilingStatus, val floor: Double, val rate: Double)

@Serializable
data class StateParamRow(val state: String, val filingStatus: FilingStatus, val params: StateParams)

/** The tax parameters the engine reads, built from plain rows. */
class TaxTables(
    /** Year the schedules were published for; later years index forward by inflation. */
    val baseYear: Int,
    brackets: List<BracketRow>,
    params: List<FilingParamRow>,
    stateBrackets: List<StateBracketRow>,
    stateParams: List<StateParamRow>,
) {
    private data class StateKey(val state: String, val filingStatus: FilingStatus)

    private val ordinary: Map<FilingStatus, List<TaxBracket>>
    private val capitalGains: Map<FilingStatus, List<TaxBracket>>
    private val params: Map<FilingStatus, FilingParams>
    private val stateBracketsByKey: Map<StateKey, List<TaxBracket>>
    private val stateParamsByKey: Map<StateKey, StateParams>

    init {
        val byFloor = { a: TaxBracket, b: TaxBracket -> compareDoubles(a.floor, b.floor) }
        val ord = mutableMapOf<FilingStatus, MutableList<TaxBracket>>()
        val cg = mutableMapOf<FilingStatus, MutableList<TaxBracket>>()
        for (b in brackets) {
            val target = if (b.kind == BracketKind.Ordinary) ord else cg
            target.getOrPut(b.filingStatus) { mutableListOf() }.add(TaxBracket(b.floor, b.rate))
        }
        val sb = mutableMapOf<StateKey, MutableList<TaxBracket>>()
        for (b in stateBrackets) {
            sb.getOrPut(StateKey(b.state.uppercase(), b.filingStatus)) { mutableListOf() }.add(TaxBracket(b.floor, b.rate))
        }
        ordinary = ord.mapValues { it.value.stableSorted(byFloor) }
        capitalGains = cg.mapValues { it.value.stableSorted(byFloor) }
        this.params = params.associate { it.filingStatus to it.params }
        stateBracketsByKey = sb.mapValues { it.value.stableSorted(byFloor) }
        stateParamsByKey = stateParams.associate { StateKey(it.state.uppercase(), it.filingStatus) to it.params }
    }

    fun ordinaryBrackets(fs: FilingStatus): List<TaxBracket> = ordinary[fs] ?: ordinary[FilingStatus.Single] ?: emptyList()

    fun capitalGainsBrackets(fs: FilingStatus): List<TaxBracket> =
        capitalGains[fs] ?: capitalGains[FilingStatus.Single] ?: emptyList()

    fun filingParams(fs: FilingStatus): FilingParams = params[fs] ?: params[FilingStatus.Single] ?: FilingParams.Zero

    /** Marginal rate the next dollar of long-term gain would face, stacked on ordinary taxable income. */
    fun capitalGainsMarginalRate(fs: FilingStatus, year: Int, inflationRate: Double, ordinaryTaxableIncome: Double): Double {
        val factor = inflationFactor(baseYear, year, inflationRate)
        return TaxEngine.marginalRate(capitalGainsBrackets(fs), ordinaryTaxableIncome, factor)
    }

    data class RateRange(val rate: Double, val from: Double, val to: Double?)

    fun capitalGainsRanges(fs: FilingStatus, year: Int, inflationRate: Double): List<RateRange> {
        val factor = inflationFactor(baseYear, year, inflationRate)
        val b = capitalGainsBrackets(fs)
        return b.indices.map { i -> RateRange(b[i].rate, b[i].floor * factor, if (i + 1 < b.size) b[i + 1].floor * factor else null) }
    }

    /** Top of the [bracketIndex]-th ordinary bracket, inflation-adjusted; null for the top bracket. */
    fun ordinaryBracketTop(fs: FilingStatus, year: Int, inflationRate: Double, bracketIndex: Int): Double? {
        val factor = inflationFactor(baseYear, year, inflationRate)
        val b = ordinaryBrackets(fs)
        val next = bracketIndex + 1
        return if (next < b.size) b[next].floor * factor else null
    }

    fun stateBrackets(state: String, fs: FilingStatus): List<TaxBracket> {
        val st = state.uppercase()
        return stateBracketsByKey[StateKey(st, fs)] ?: stateBracketsByKey[StateKey(st, FilingStatus.Single)] ?: emptyList()
    }

    fun stateParams(state: String, fs: FilingStatus): StateParams {
        val st = state.uppercase()
        return stateParamsByKey[StateKey(st, fs)] ?: stateParamsByKey[StateKey(st, FilingStatus.Single)] ?: StateParams.None
    }

    data class StateTaxResult(
        val tax: Double = 0.0,
        val taxableIncome: Double = 0.0,
        val standardDeduction: Double = 0.0,
        val marginalRate: Double = 0.0,
    )

    /** State income tax on the state's own base; all zero for states without brackets. */
    fun stateTax(
        state: String, filingStatus: FilingStatus, ordinaryIncomeExSS: Double, preferential: Double,
        taxableSS: Double, factor: Double,
    ): StateTaxResult {
        val brackets = stateBrackets(state, filingStatus)
        if (brackets.isEmpty()) return StateTaxResult()
        val p = stateParams(state, filingStatus)
        var income = mx(ordinaryIncomeExSS, 0.0)
        if (p.taxesCapitalGainsAsOrdinary) income += mx(preferential, 0.0)
        if (p.taxesSocialSecurity) income += mx(taxableSS, 0.0)
        val deduction = p.standardDeduction * factor
        val taxable = mx(income - deduction, 0.0)
        return StateTaxResult(
            tax = TaxEngine.bracketTaxOnSlice(brackets, factor, 0.0, taxable),
            taxableIncome = taxable,
            standardDeduction = deduction,
            marginalRate = TaxEngine.marginalRate(brackets, taxable, factor),
        )
    }

    override fun equals(other: Any?): Boolean = other is TaxTables && baseYear == other.baseYear &&
        ordinary == other.ordinary && capitalGains == other.capitalGains && params == other.params &&
        stateBracketsByKey == other.stateBracketsByKey && stateParamsByKey == other.stateParamsByKey

    override fun hashCode(): Int = baseYear * 31 + ordinary.hashCode()

    data class Rows(
        val baseYear: Int,
        val brackets: List<BracketRow>,
        val params: List<FilingParamRow>,
        val stateBrackets: List<StateBracketRow>,
        val stateParams: List<StateParamRow>,
    )

    companion object {
        val Default2025: TaxTables by lazy {
            val r = default2025Rows()
            TaxTables(r.baseYear, r.brackets, r.params, r.stateBrackets, r.stateParams)
        }

        /** The built-in 2025 parameters, transcribed from the Rust `tax::default_2025_inputs`. */
        fun default2025Rows(): Rows {
            val brackets = mutableListOf<BracketRow>()
            fun add(kind: BracketKind, fs: FilingStatus, rows: List<Pair<Double, Double>>) {
                rows.mapTo(brackets) { BracketRow(kind, fs, it.first, it.second) }
            }
            val ord = BracketKind.Ordinary
            val cg = BracketKind.CapitalGains
            val jointOrdinary = listOf(
                0.0 to 0.10, 23_850.0 to 0.12, 96_950.0 to 0.22, 206_700.0 to 0.24,
                394_600.0 to 0.32, 501_050.0 to 0.35, 751_600.0 to 0.37,
            )
            add(ord, FilingStatus.Single, listOf(
                0.0 to 0.10, 11_925.0 to 0.12, 48_475.0 to 0.22, 103_350.0 to 0.24,
                197_300.0 to 0.32, 250_525.0 to 0.35, 626_350.0 to 0.37,
            ))
            add(ord, FilingStatus.MarriedFilingJointly, jointOrdinary)
            add(ord, FilingStatus.QualifyingWidow, jointOrdinary)
            add(ord, FilingStatus.MarriedFilingSeparately, listOf(
                0.0 to 0.10, 11_925.0 to 0.12, 48_475.0 to 0.22, 103_350.0 to 0.24,
                197_300.0 to 0.32, 250_525.0 to 0.35, 375_800.0 to 0.37,
            ))
            add(ord, FilingStatus.HeadOfHousehold, listOf(
                0.0 to 0.10, 17_000.0 to 0.12, 64_850.0 to 0.22, 103_350.0 to 0.24,
                197_300.0 to 0.32, 250_500.0 to 0.35, 626_350.0 to 0.37,
            ))
            add(cg, FilingStatus.Single, listOf(0.0 to 0.0, 48_350.0 to 0.15, 533_400.0 to 0.20))
            add(cg, FilingStatus.MarriedFilingJointly, listOf(0.0 to 0.0, 96_700.0 to 0.15, 600_050.0 to 0.20))
            add(cg, FilingStatus.QualifyingWidow, listOf(0.0 to 0.0, 96_700.0 to 0.15, 600_050.0 to 0.20))
            add(cg, FilingStatus.MarriedFilingSeparately, listOf(0.0 to 0.0, 48_350.0 to 0.15, 300_000.0 to 0.20))
            add(cg, FilingStatus.HeadOfHousehold, listOf(0.0 to 0.0, 64_750.0 to 0.15, 566_700.0 to 0.20))

            val params = listOf(
                FilingParamRow(FilingStatus.Single, FilingParams(15_000.0, 2_000.0, 25_000.0, 34_000.0)),
                FilingParamRow(FilingStatus.MarriedFilingJointly, FilingParams(30_000.0, 1_600.0, 32_000.0, 44_000.0)),
                FilingParamRow(FilingStatus.QualifyingWidow, FilingParams(30_000.0, 1_600.0, 32_000.0, 44_000.0)),
                FilingParamRow(FilingStatus.MarriedFilingSeparately, FilingParams(15_000.0, 1_600.0, 0.0, 0.0)),
                FilingParamRow(FilingStatus.HeadOfHousehold, FilingParams(22_500.0, 2_000.0, 25_000.0, 34_000.0)),
            )

            val stateBrackets = mutableListOf<StateBracketRow>()
            val stateParams = mutableListOf<StateParamRow>()
            fun addState(state: String, fs: FilingStatus, deduction: Double, rows: List<Pair<Double, Double>>) {
                rows.mapTo(stateBrackets) { StateBracketRow(state, fs, it.first, it.second) }
                stateParams.add(StateParamRow(state, fs, StateParams(deduction, false, true)))
            }
            addState("CA", FilingStatus.Single, 5_540.0, listOf(
                0.0 to 0.01, 10_756.0 to 0.02, 25_499.0 to 0.04, 40_245.0 to 0.06, 55_866.0 to 0.08,
                70_606.0 to 0.093, 360_659.0 to 0.103, 432_787.0 to 0.113, 721_314.0 to 0.123,
            ))
            val caJoint = listOf(
                0.0 to 0.01, 21_512.0 to 0.02, 50_998.0 to 0.04, 80_490.0 to 0.06, 111_732.0 to 0.08,
                141_212.0 to 0.093, 721_318.0 to 0.103, 865_574.0 to 0.113, 1_442_628.0 to 0.123,
            )
            addState("CA", FilingStatus.MarriedFilingJointly, 11_080.0, caJoint)
            addState("CA", FilingStatus.QualifyingWidow, 11_080.0, caJoint)
            addState("CA", FilingStatus.HeadOfHousehold, 11_080.0, listOf(
                0.0 to 0.01, 21_527.0 to 0.02, 51_000.0 to 0.04, 65_744.0 to 0.06, 81_364.0 to 0.08,
                96_107.0 to 0.093, 490_493.0 to 0.103, 588_593.0 to 0.113, 980_987.0 to 0.123,
            ))
            val flatStates = listOf(
                "AL" to 0.05, "AK" to 0.0, "AZ" to 0.025, "AR" to 0.039, "CO" to 0.044,
                "CT" to 0.05, "DE" to 0.0555, "DC" to 0.065, "FL" to 0.0, "GA" to 0.0539,
                "HI" to 0.076, "ID" to 0.058, "IL" to 0.0495, "IN" to 0.03, "IA" to 0.038,
                "KS" to 0.0525, "KY" to 0.04, "LA" to 0.03, "ME" to 0.0675, "MD" to 0.0475,
                "MA" to 0.05, "MI" to 0.0425, "MN" to 0.068, "MS" to 0.044, "MO" to 0.047,
                "MT" to 0.059, "NE" to 0.0501, "NV" to 0.0, "NH" to 0.0, "NJ" to 0.05525,
                "NM" to 0.047, "NY" to 0.0585, "NC" to 0.0425, "ND" to 0.0195, "OH" to 0.035,
                "OK" to 0.0475, "OR" to 0.0875, "PA" to 0.0307, "RI" to 0.0475, "SC" to 0.062,
                "SD" to 0.0, "TN" to 0.0, "TX" to 0.0, "UT" to 0.0455, "VT" to 0.066,
                "VA" to 0.0575, "WA" to 0.0, "WV" to 0.045, "WI" to 0.053, "WY" to 0.0,
            )
            for ((state, rate) in flatStates) addState(state, FilingStatus.Single, 0.0, listOf(0.0 to rate))
            return Rows(2025, brackets, params, stateBrackets, stateParams)
        }
    }
}
