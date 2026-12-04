package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs

// Dynamic spending (Spending/SpendingPolicy.swift): flexible spending follows
// Guyton-Klinger guardrails or a variable percentage withdrawal, within a
// floor and ceiling. Essentials never change.

@Serializable
enum class SpendingStrategy {
    @SerialName("fixed") Fixed,
    @SerialName("guardrails") Guardrails,
    @SerialName("variable_percentage") VariablePercentage,
}

@Serializable(with = SpendingPolicySerializer::class)
data class SpendingPolicy(
    val strategy: SpendingStrategy = SpendingStrategy.Fixed,
    val flexibleCategories: List<SpendingCategory> = DEFAULT_FLEXIBLE_CATEGORIES,
    val floorPercent: Double = 75.0,
    val ceilingPercent: Double = 150.0,
    val upperGuardrailPercent: Double = 20.0,
    val lowerGuardrailPercent: Double = 20.0,
    val adjustmentPercent: Double = 10.0,
    val skipInflationAfterLoss: Boolean = true,
    val noCutsInFinalYears: Int = 15,
    val expectedRealReturn: Double = 3.0,
) {
    val isActive: Boolean get() = strategy != SpendingStrategy.Fixed && flexibleCategories.isNotEmpty()

    fun isFlexible(category: SpendingCategory): Boolean = category in flexibleCategories

    val issues: List<String>
        get() = buildList {
            if (floorPercent < 0 || floorPercent > 100) add("The floor must be between 0% and 100% of planned spending.")
            if (ceilingPercent < 100 || ceilingPercent > 500) add("The ceiling must be between 100% and 500% of planned spending.")
            if (upperGuardrailPercent <= 0 || upperGuardrailPercent > 100) add("The upper guardrail must be above 0% and at most 100%.")
            if (lowerGuardrailPercent <= 0 || lowerGuardrailPercent >= 100) add("The lower guardrail must be above 0% and below 100%.")
            if (adjustmentPercent <= 0 || adjustmentPercent >= 100) add("Each adjustment must be above 0% and below 100%.")
            if (noCutsInFinalYears < 0 || noCutsInFinalYears > 50) add("Years without cuts must be between 0 and 50.")
            if (expectedRealReturn < -5 || expectedRealReturn > 15) add("The expected real return must be between -5% and 15%.")
        }

    companion object {
        val DEFAULT_FLEXIBLE_CATEGORIES = listOf(SpendingCategory.Discretionary, SpendingCategory.Travel, SpendingCategory.Charity)
        val Fixed = SpendingPolicy()
    }
}

/** Tolerant decoding: settings from other versions keep opening. */
object SpendingPolicySerializer : KSerializer<SpendingPolicy> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("SpendingPolicy")

    override fun serialize(encoder: Encoder, value: SpendingPolicy) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("JSON only")
        val j = json.json
        json.encodeJsonElement(buildJsonObject {
            put("adjustmentPercent", value.adjustmentPercent)
            put("ceilingPercent", value.ceilingPercent)
            put("expectedRealReturn", value.expectedRealReturn)
            put("flexibleCategories", j.encodeToJsonElement(ListSerializer(SpendingCategory.serializer()), value.flexibleCategories))
            put("floorPercent", value.floorPercent)
            put("lowerGuardrailPercent", value.lowerGuardrailPercent)
            put("noCutsInFinalYears", value.noCutsInFinalYears)
            put("skipInflationAfterLoss", value.skipInflationAfterLoss)
            put("strategy", j.encodeToJsonElement(SpendingStrategy.serializer(), value.strategy))
            put("upperGuardrailPercent", value.upperGuardrailPercent)
        })
    }

    override fun deserialize(decoder: Decoder): SpendingPolicy {
        val json = decoder as? JsonDecoder ?: throw SerializationException("JSON only")
        val o = json.decodeJsonElement() as? JsonObject ?: throw SerializationException("Expected an object")
        val j = json.json
        val d = SpendingPolicy()
        fun num(key: String) = (o[key] as? JsonPrimitive)?.doubleOrNull
        return SpendingPolicy(
            strategy = o["strategy"]?.let { runCatching { j.decodeFromJsonElement(SpendingStrategy.serializer(), it) }.getOrNull() }
                ?: d.strategy,
            flexibleCategories = o["flexibleCategories"]?.let {
                runCatching { j.decodeFromJsonElement(ListSerializer(SpendingCategory.serializer()), it) }.getOrNull()
            } ?: d.flexibleCategories,
            floorPercent = num("floorPercent") ?: d.floorPercent,
            ceilingPercent = num("ceilingPercent") ?: d.ceilingPercent,
            upperGuardrailPercent = num("upperGuardrailPercent") ?: d.upperGuardrailPercent,
            lowerGuardrailPercent = num("lowerGuardrailPercent") ?: d.lowerGuardrailPercent,
            adjustmentPercent = num("adjustmentPercent") ?: d.adjustmentPercent,
            skipInflationAfterLoss = (o["skipInflationAfterLoss"] as? JsonPrimitive)?.booleanOrNull ?: d.skipInflationAfterLoss,
            noCutsInFinalYears = (o["noCutsInFinalYears"] as? JsonPrimitive)?.intOrNull ?: d.noCutsInFinalYears,
            expectedRealReturn = num("expectedRealReturn") ?: d.expectedRealReturn,
        )
    }
}

@Serializable
enum class SpendingAction {
    @SerialName("none") None,
    @SerialName("cut") Cut,
    @SerialName("raise") Raise,
    @SerialName("inflation_skipped") InflationSkipped,
    @SerialName("percentage") Percentage,
}

@Serializable
data class YearSpendingAdjustment(
    val plannedFlexible: Double,
    val flexible: Double,
    val multiplier: Double,
    val withdrawalRate: Double,
    val initialWithdrawalRate: Double,
    val action: SpendingAction,
    val limited: Boolean,
)

internal class SpendingRuleState {
    var multiplier = 1.0
    var initialRate: Double? = null
}

internal object SpendingRule {
    fun step(
        policy: SpendingPolicy, state: SpendingRuleState,
        fixed: Double, plannedFlexible: Double, income: Double, portfolio: Double,
        priorReturn: Double?, inflation: Double, yearsLeft: Int,
    ): YearSpendingAdjustment {
        val floor = mx(policy.floorPercent, 0.0) / 100
        val ceiling = mx(policy.ceilingPercent / 100, floor)
        fun rate(m: Double): Double = if (portfolio > 0) mx(fixed + m * plannedFlexible - income, 0.0) / portfolio else 0.0
        var m = state.multiplier
        var action = SpendingAction.None

        when (policy.strategy) {
            SpendingStrategy.Fixed -> m = 1.0
            SpendingStrategy.Guardrails -> {
                val initial = state.initialRate
                if (policy.skipInflationAfterLoss && priorReturn != null && priorReturn < 0 && initial != null && rate(m) > initial) {
                    m /= 1 + inflation / 100
                    action = SpendingAction.InflationSkipped
                }
                if (initial != null) {
                    if (initial > 0) {
                        val now = rate(m)
                        if (now > initial * (1 + policy.upperGuardrailPercent / 100) && yearsLeft > policy.noCutsInFinalYears) {
                            m *= 1 - policy.adjustmentPercent / 100
                            action = SpendingAction.Cut
                        } else if (now < initial * (1 - policy.lowerGuardrailPercent / 100)) {
                            m *= 1 + policy.adjustmentPercent / 100
                            action = SpendingAction.Raise
                        }
                    }
                } else {
                    state.initialRate = rate(1.0)
                }
            }
            SpendingStrategy.VariablePercentage -> {
                val n = maxOf(yearsLeft, 1)
                val r = policy.expectedRealReturn / 100
                val payout = if (abs(r) < 1e-12) portfolio / n.toDouble() else portfolio * r / (1 - 1 / powi(1 + r, n))
                val flexible = mx(payout, 0.0) + income - fixed
                m = if (plannedFlexible > 0) flexible / plannedFlexible else 1.0
                action = SpendingAction.Percentage
            }
        }

        val clamped = mn(mx(m, floor), ceiling)
        val limited = plannedFlexible > 0 && abs(clamped - m) > 1e-12
        m = if (plannedFlexible > 0) clamped else 1.0
        state.multiplier = m
        return YearSpendingAdjustment(
            plannedFlexible = round2(plannedFlexible), flexible = round2(m * plannedFlexible),
            multiplier = m, withdrawalRate = rate(m), initialWithdrawalRate = state.initialRate ?: rate(m),
            action = action, limited = limited,
        )
    }
}
