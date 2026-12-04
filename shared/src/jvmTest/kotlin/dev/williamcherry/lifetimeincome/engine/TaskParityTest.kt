package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class TaskParityTest {
    @Test fun derivedTasksMatchRust() {
        val failures = mutableListOf<String>()
        for (name in Fixtures.names("projection")) {
            val text = Fixtures.text("projection/$name.json")
            val fixture = Fixtures.snake.decodeFromString(ProjectionFixture.serializer(), text)
            val projection = fixture.inputs.run()
            val tasks = TaskList.derive(TaskContext(fixture.inputs.currentYear, projection.annual.firstOrNull(),
                                                    projection.quarterly.firstOrNull()))
            val diff = JsonDiff()
            diff.compare(Fixtures.tree(text).jsonObject["expected_tasks"],
                         Fixtures.tree(ListSerializer(PlanTask.serializer()), tasks))
            if (diff.mismatches.isNotEmpty()) failures += "$name:\n${diff.summary}"
        }
        check(failures.isEmpty()) { failures.joinToString("\n\n") }
    }

    @Test fun dollarsRoundLikePrintf() {
        assertEquals("2", TaskList.dollars(2.5))
        assertEquals("4", TaskList.dollars(3.5))
        assertEquals("16055", TaskList.dollars(16054.6))
    }
}
