package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test

/** The `inputs` block of a projection fixture (snake_case). */
@Serializable
data class FixtureInputs(
    val currentYear: Int,
    val profile: Profile,
    val accounts: List<Account>,
    val income: List<IncomeSource>,
    val spending: List<SpendingItem>,
    val lifeEvents: List<LifeEvent>,
    val assumptions: PlanAssumptions,
    val assumptionsAreDefault: Boolean,
    val returnShocks: List<Double>? = null,
) {
    fun inputs(acaTables: AcaTables = AcaTables.Default2025) = ProjectionInputs(
        currentYear = currentYear, profile = profile, accounts = accounts, income = income, spending = spending,
        lifeEvents = lifeEvents, assumptions = assumptions, assumptionsAreDefault = assumptionsAreDefault,
        acaTables = acaTables,
    )

    fun run(acaTables: AcaTables = AcaTables.Default2025): ProjectionResponse =
        returnShocks?.let { ProjectionEngine.run(inputs(acaTables), it) } ?: ProjectionEngine.run(inputs(acaTables))
}

@Serializable
data class ProjectionFixture(val name: String, val description: String, val inputs: FixtureInputs)

/** Replays the Rust golden fixtures; every field must match bit for bit (ParityTests.swift). */
class ProjectionParityTest {
    private fun load(dir: String, name: String): Pair<ProjectionFixture, kotlinx.serialization.json.JsonObject> {
        val text = Fixtures.text("$dir/$name.json")
        return Fixtures.snake.decodeFromString(ProjectionFixture.serializer(), text) to Fixtures.tree(text).jsonObject
    }

    @Test fun projectionsMatchRust() {
        val names = Fixtures.names("projection")
        check(names.size >= 30) { "found ${names.size} fixtures" }
        val failures = mutableListOf<String>()
        for (name in names) {
            val (fixture, raw) = load("projection", name)
            val diff = JsonDiff()
            diff.compare(raw["expected"], Fixtures.tree(ProjectionResponse.serializer(), fixture.inputs.run()))
            if (diff.mismatches.isNotEmpty()) failures += "$name: ${diff.mismatches.size} mismatches\n${diff.summary}"
        }
        check(failures.isEmpty()) { failures.joinToString("\n\n") }
    }

    /** The current ACA rules and ACA-aware conversions; generated elsewhere, so to 1e-9. */
    @Test fun currentAcaRulesMatchRust() {
        val names = Fixtures.names("projection_rules")
        check(names.isNotEmpty())
        val failures = mutableListOf<String>()
        for (name in names) {
            val (fixture, raw) = load("projection_rules", name)
            val diff = JsonDiff(tolerance = 1e-9)
            diff.compare(raw["expected"], Fixtures.tree(ProjectionResponse.serializer(),
                                                        ProjectionEngine.run(fixture.inputs.inputs(AcaTables.BuiltIn))))
            if (diff.mismatches.isNotEmpty()) failures += "$name: ${diff.mismatches.size} mismatches\n${diff.summary}"
        }
        check(failures.isEmpty()) { failures.joinToString("\n\n") }
    }
}

class JsonDiffTest {
    @Test fun catchesAOneCentChangeDeepInAProjection() {
        val text = Fixtures.text("projection/${Fixtures.names("projection").first()}.json")
        val fixture = Fixtures.snake.decodeFromString(ProjectionFixture.serializer(), text)
        val out = fixture.inputs.run()
        val last = out.annual.last()
        val changed = out.copy(annual = out.annual.dropLast(1) + last.copy(endingBalance = last.endingBalance + 0.01))
        val diff = JsonDiff()
        diff.compare(Fixtures.tree(text).jsonObject["expected"], Fixtures.tree(ProjectionResponse.serializer(), changed))
        check(diff.mismatches.size == 1 && diff.mismatches[0].contains("ending_balance")) { diff.summary }
    }
}
