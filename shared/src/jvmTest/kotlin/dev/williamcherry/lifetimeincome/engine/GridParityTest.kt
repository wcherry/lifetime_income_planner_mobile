package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.test.Test
import kotlin.test.assertEquals

/** The tax, ACA and IRMAA engines against the Rust input grids (ParityTests.swift). */
class GridParityTest {
    @Serializable
    data class TaxCaseInput(
        val year: Int, val filingStatus: FilingStatus, val inflationRate: Double,
        @kotlinx.serialization.SerialName("seniors_65_plus") val seniors65Plus: Int,
        val ordinaryIncome: Double, val qualifiedDividends: Double, val longTermCapitalGains: Double,
        val socialSecurityBenefits: Double, val state: String, val earlyWithdrawalPenalty: Double,
    )

    @Serializable
    data class TaxResultDto(
        val taxableSocialSecurity: Double, val adjustedGrossIncome: Double, val standardDeduction: Double,
        val taxableIncome: Double, val federalOrdinaryTax: Double, val federalCapitalGainsTax: Double,
        val earlyWithdrawalPenalty: Double, val federalTax: Double, val stateTaxableIncome: Double,
        val stateStandardDeduction: Double, val stateTax: Double, val stateMarginalRate: Double,
        val totalTax: Double, val effectiveRate: Double, val marginalRate: Double,
    )

    @Test fun taxGrid() {
        val raw = Fixtures.tree(Fixtures.text("tax_grid.json")).jsonObject
        val cases = raw.getValue("cases").jsonArray
        check(cases.isNotEmpty())
        val diff = JsonDiff()
        cases.forEachIndexed { i, c ->
            val input = Fixtures.snake.decodeFromJsonElement(TaxCaseInput.serializer(), c.jsonObject.getValue("input"))
            val r = TaxEngine.compute(
                TaxInput(input.year, input.filingStatus, input.inflationRate, input.seniors65Plus, input.ordinaryIncome,
                         input.qualifiedDividends, input.longTermCapitalGains, input.socialSecurityBenefits, input.state,
                         input.earlyWithdrawalPenalty),
                TaxTables.Default2025)
            val dto = TaxResultDto(r.taxableSocialSecurity, r.adjustedGrossIncome, r.standardDeduction, r.taxableIncome,
                                   r.federalOrdinaryTax, r.federalCapitalGainsTax, r.earlyWithdrawalPenalty, r.federalTax,
                                   r.stateTaxableIncome, r.stateStandardDeduction, r.stateTax, r.stateMarginalRate,
                                   r.totalTax, r.effectiveRate, r.marginalRate)
            diff.compare(c.jsonObject["expected"], Fixtures.tree(TaxResultDto.serializer(), dto), "$.cases[$i]")
        }
        diff.assertNone("tax grid")

        val tables = TaxTables.Default2025
        for ((i, q) in raw.getValue("table_queries").jsonArray.withIndex()) {
            val o = q.jsonObject
            val fs = Fixtures.snake.decodeFromJsonElement(FilingStatus.serializer(), o.getValue("filing_status"))
            val year = o.getValue("year").jsonPrimitive.doubleOrNull!!.toInt()
            val inflation = o.getValue("inflation_rate").jsonPrimitive.doubleOrNull!!
            val income = o["ordinary_taxable_income"]?.jsonPrimitive?.doubleOrNull
            val index = o["bracket_index"]?.jsonPrimitive?.doubleOrNull
            if (income != null) {
                assertEquals(o["expected"]?.jsonPrimitive?.doubleOrNull,
                             tables.capitalGainsMarginalRate(fs, year, inflation, income), "cg marginal query $i")
            } else if (index != null) {
                assertEquals(o["expected_bracket_top"]?.jsonPrimitive?.doubleOrNull,
                             tables.ordinaryBracketTop(fs, year, inflation, index.toInt()), "bracket top query $i")
            }
        }
    }

    @Serializable
    data class AcaCaseInput(val year: Int, val inflationRate: Double, val magi: Double, val householdSize: Int,
                            val benchmarkAnnualPremium: Double)

    @Serializable
    data class AcaResultDto(val magi: Double, val federalPovertyLine: Double, val fplPercent: Double,
                            val applicablePercentage: Double, val expectedContribution: Double,
                            val benchmarkPremium: Double, val subsidy: Double, val eligible: Boolean)

    @Test fun acaGrid() {
        val cases = Fixtures.tree(Fixtures.text("aca_grid.json")).jsonObject.getValue("cases").jsonArray
        check(cases.isNotEmpty())
        val diff = JsonDiff()
        cases.forEachIndexed { i, c ->
            val input = Fixtures.snake.decodeFromJsonElement(AcaCaseInput.serializer(), c.jsonObject.getValue("input"))
            val r = ACAEngine.computeSubsidy(
                AcaInput(input.year, input.inflationRate, input.magi, input.householdSize, input.benchmarkAnnualPremium),
                AcaTables.Default2025)
            val dto = AcaResultDto(r.magi, r.federalPovertyLine, r.fplPercent, r.applicablePercentage,
                                   r.expectedContribution, r.benchmarkPremium, r.subsidy, r.eligible)
            diff.compare(c.jsonObject["expected"], Fixtures.tree(AcaResultDto.serializer(), dto), "$.cases[$i]")
        }
        diff.assertNone("ACA grid")
    }

    @Serializable
    data class IrmaaCaseInput(val year: Int, val inflationRate: Double, val lookbackMagi: Double? = null,
                              val filingGroup: IrmaaFilingGroup)

    @Serializable
    data class IrmaaResultDto(val lookbackMagi: Double, val hasLookbackData: Boolean, val partBSurchargeMonthly: Double,
                              val partDSurchargeMonthly: Double, val applies: Boolean)

    @Serializable
    data class Threshold(val filingGroup: IrmaaFilingGroup, val year: Int, val inflationRate: Double, val magi: Double,
                         val expected: Double? = null)

    @Test fun irmaaGrid() {
        val raw = Fixtures.tree(Fixtures.text("irmaa_grid.json")).jsonObject
        val diff = JsonDiff()
        raw.getValue("cases").jsonArray.forEachIndexed { i, c ->
            val input = Fixtures.snake.decodeFromJsonElement(IrmaaCaseInput.serializer(), c.jsonObject.getValue("input"))
            val r = IRMAAEngine.compute(IrmaaInput(input.year, input.inflationRate, input.lookbackMagi, input.filingGroup),
                                        IrmaaTables.Default2025)
            val dto = IrmaaResultDto(r.lookbackMagi, r.hasLookbackData, r.partBSurchargeMonthly, r.partDSurchargeMonthly,
                                     r.applies)
            diff.compare(c.jsonObject["expected"], Fixtures.tree(IrmaaResultDto.serializer(), dto), "$.cases[$i]")
        }
        diff.assertNone("IRMAA grid")
        val thresholds = raw.getValue("next_thresholds").jsonArray
        check(thresholds.isNotEmpty())
        for (t in thresholds) {
            val q = Fixtures.snake.decodeFromJsonElement(Threshold.serializer(), t)
            assertEquals(q.expected, IrmaaTables.Default2025.nextThreshold(q.filingGroup, q.year, q.inflationRate, q.magi),
                         "next threshold $q")
        }
    }

    @Test fun builtInTablesDecode() {
        val t = ReferenceTableSet.BuiltIn2026
        assertEquals(2026, t.taxBaseYear)
        assertEquals(AcaRules.Current.cliffFplPercent, t.acaRules.cliffFplPercent)
        check(t.states.size > 40)
        // 2026 single standard deduction under the One Big Beautiful Bill Act.
        assertEquals(16_100.0, t.taxTables.filingParams(FilingStatus.Single).standardDeduction)
    }
}
