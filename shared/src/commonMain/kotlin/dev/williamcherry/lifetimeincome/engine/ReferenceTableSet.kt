package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

@Serializable
data class FplRow(val householdSize: Int, val amount: Double)

/** One breakpoint of the ACA applicable-percentage curve. */
@Serializable
data class ApplicablePercentageRow(
    /** MAGI as a percent of the poverty line, e.g. 400. */
    val fplPercent: Double,
    /** Expected contribution as a fraction of MAGI, e.g. 0.085. */
    val applicablePercentage: Double,
)

/** Every reference parameter the engines read, as plain rows (ported from ReferenceTableSet.swift). */
@Serializable(with = ReferenceTableSetSerializer::class)
data class ReferenceTableSet(
    val taxBaseYear: Int,
    val brackets: List<BracketRow>,
    val filingParams: List<FilingParamRow>,
    val stateBrackets: List<StateBracketRow>,
    val stateParams: List<StateParamRow>,
    val acaBaseYear: Int,
    val fpl: List<FplRow>,
    val applicablePercentages: List<ApplicablePercentageRow>,
    val acaRules: AcaRules = AcaRules.Legacy,
    val irmaaBaseYear: Int,
    val irmaa: List<IrmaaBracketRow>,
) {
    val taxTables: TaxTables by lazy { TaxTables(taxBaseYear, brackets, filingParams, stateBrackets, stateParams) }

    val acaTables: AcaTables by lazy {
        AcaTables(acaBaseYear, fpl.associate { it.householdSize to it.amount },
                  applicablePercentages.map { it.fplPercent to it.applicablePercentage }, acaRules)
    }

    val irmaaTables: IrmaaTables by lazy { IrmaaTables(irmaaBaseYear, irmaa) }

    /** State codes with any state tax rows, sorted. */
    val states: List<String> get() = (stateBrackets.map { it.state.uppercase() } + stateParams.map { it.state.uppercase() }).distinct().sorted()

    companion object {
        private val camelJson = Json { ignoreUnknownKeys = true }

        internal val builtInAcaFpl = (1..8).map { FplRow(it, 15_650 + 5_500 * (it - 1).toDouble()) }
        internal val builtInAcaCurve = listOf(150.0 to 0.0, 200.0 to 0.02, 250.0 to 0.04, 300.0 to 0.06, 400.0 to 0.085)
            .map { ApplicablePercentageRow(it.first, it.second) }

        /** The engine's original 2025 parameters. */
        val BuiltIn2025: ReferenceTableSet by lazy {
            val tax = TaxTables.default2025Rows()
            ReferenceTableSet(
                taxBaseYear = tax.baseYear, brackets = tax.brackets, filingParams = tax.params,
                stateBrackets = tax.stateBrackets, stateParams = tax.stateParams,
                acaBaseYear = 2025, fpl = builtInAcaFpl, applicablePercentages = builtInAcaCurve,
                acaRules = AcaRules.Current, irmaaBaseYear = 2025, irmaa = IrmaaTables.default2025Rows(),
            )
        }

        val BuiltIn2026: ReferenceTableSet by lazy { camelJson.decodeFromString(serializer(), builtIn2026Json) }

        /** The app's built-in tables: the newest year built in. */
        val BuiltIn: ReferenceTableSet get() = BuiltIn2026
    }
}

/** The stored shape; `acaRules` is absent in tables saved before ACA rules existed. */
@Serializable
private class ReferenceTableSetSurrogate(
    val taxBaseYear: Int,
    val brackets: List<BracketRow>,
    val filingParams: List<FilingParamRow>,
    val stateBrackets: List<StateBracketRow>,
    val stateParams: List<StateParamRow>,
    val acaBaseYear: Int,
    val fpl: List<FplRow>,
    val applicablePercentages: List<ApplicablePercentageRow>,
    val acaRules: AcaRules? = null,
    val irmaaBaseYear: Int,
    val irmaa: List<IrmaaBracketRow>,
)

object ReferenceTableSetSerializer : KSerializer<ReferenceTableSet> {
    private val surrogate = ReferenceTableSetSurrogate.serializer()
    override val descriptor = surrogate.descriptor

    override fun serialize(encoder: Encoder, value: ReferenceTableSet) = encoder.encodeSerializableValue(
        surrogate,
        ReferenceTableSetSurrogate(
            value.taxBaseYear, value.brackets, value.filingParams, value.stateBrackets, value.stateParams,
            value.acaBaseYear, value.fpl, value.applicablePercentages, value.acaRules, value.irmaaBaseYear, value.irmaa,
        ),
    )

    override fun deserialize(decoder: Decoder): ReferenceTableSet {
        val s = decoder.decodeSerializableValue(surrogate)
        // Tables saved before ACA rules: an untouched built-in curve moves to the current rules.
        val rules = s.acaRules ?: run {
            val untouched = s.acaBaseYear == 2025 && s.fpl == ReferenceTableSet.builtInAcaFpl &&
                s.applicablePercentages == ReferenceTableSet.builtInAcaCurve
            if (untouched) AcaRules.Current else AcaRules.Legacy
        }
        return ReferenceTableSet(
            s.taxBaseYear, s.brackets, s.filingParams, s.stateBrackets, s.stateParams,
            s.acaBaseYear, s.fpl, s.applicablePercentages, rules, s.irmaaBaseYear, s.irmaa,
        )
    }
}
