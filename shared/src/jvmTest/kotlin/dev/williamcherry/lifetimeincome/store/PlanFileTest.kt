package dev.williamcherry.lifetimeincome.store

import dev.williamcherry.lifetimeincome.engine.CalendarDate
import dev.williamcherry.lifetimeincome.engine.CashDesignation
import dev.williamcherry.lifetimeincome.engine.CashFlowDirection
import dev.williamcherry.lifetimeincome.engine.CashFundingTiming
import dev.williamcherry.lifetimeincome.engine.CashGoal
import dev.williamcherry.lifetimeincome.engine.GoalProgress
import dev.williamcherry.lifetimeincome.engine.GoalStatus
import dev.williamcherry.lifetimeincome.engine.holdsCashFund
import dev.williamcherry.lifetimeincome.engine.issues
import dev.williamcherry.lifetimeincome.engine.EventRecurrence
import dev.williamcherry.lifetimeincome.engine.IncomeFrequency
import dev.williamcherry.lifetimeincome.engine.IncomeSource
import dev.williamcherry.lifetimeincome.engine.IncomeType
import dev.williamcherry.lifetimeincome.engine.JsonDiff
import dev.williamcherry.lifetimeincome.engine.LifeEvent
import dev.williamcherry.lifetimeincome.engine.LifeEventType
import dev.williamcherry.lifetimeincome.engine.ProjectionEngine
import dev.williamcherry.lifetimeincome.engine.SpendingPolicy
import dev.williamcherry.lifetimeincome.engine.SpendingStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Plans written by the Mac app (PhonePlanFileTests.swift) open here, and the plans saved here are written
 * for the Mac to check. Run with UPDATE_PHONE_FIXTURES=1 to rewrite the phone's files.
 */
class PlanFileTest {
    private val dir = File(System.getProperty("planfiles.dir"))
    private val pin = "246810"
    private fun bytes(name: String) = File(dir, name).readBytes()
    private fun tree(bytes: ByteArray) = Json.parseToJsonElement(bytes.decodeToString()).jsonObject
    private val macArchive: JsonObject get() = tree(bytes("mac_archive.json"))
    private val updating = System.getenv("UPDATE_PHONE_FIXTURES") == "1"

    private fun open(name: String, pin: String? = this.pin): Pair<PlanDocument, PlanKey?> {
        val (json, key) = PlanFile.decode(bytes(name), pin)
        return PlanDocument.parse(json) to key
    }

    @Test fun opensPlansTheMacWrote() {
        for (name in listOf("mac_plain.lipplan", "mac_pin.lipplan")) {
            val (doc, key) = open(name)
            assertEquals(name == "mac_pin.lipplan", key != null)
            assertEquals(name == "mac_pin.lipplan", PlanFile.needsPin(bytes(name)))
            val diff = JsonDiff()
            diff.compare(macArchive, doc.root)
            check(diff.mismatches.isEmpty()) { "$name:\n${diff.summary}" }
        }
    }

    @Test fun readsTheMacRecords() {
        val (doc, _) = open("mac_plain.lipplan")
        assertEquals("Pat", doc.profile?.firstName)
        assertTrue(doc.accounts.isNotEmpty())
        assertEquals(setOf("rmd:2026"), doc.completedTaskKeys)
        assertEquals(SpendingStrategy.Guardrails, doc.spendingPolicy.strategy)
        assertEquals(80.0, doc.spendingPolicy.floorPercent)
        assertTrue(doc.tablesCustomized)
        assertEquals(2026, doc.referenceTables.irmaaBaseYear)
        assertTrue(doc.cashPlan.policy.isActive)
        assertEquals(1, doc.cashPlan.goals.size)
        val inputs = assertNotNull(doc.projectionInputs(2026))
        val projection = ProjectionEngine.run(inputs)
        assertTrue(projection.annual.isNotEmpty())
        doc.tasks(CalendarDate(2026, 5, 1), inputs, projection)
    }

    @Test fun theWrongPinIsRefused() {
        assertFailsWith<PlanFileError.WrongPin> { open("mac_pin.lipplan", "246811") }
        assertFailsWith<PlanFileError.PinRequired> { open("mac_pin.lipplan", null) }
        assertFailsWith<PlanFileError.NotAPlanFile> { PlanFile.decode("hello".encodeToByteArray(), null) }
    }

    @Test fun macOnlyAndNewerFormatsAreReported() {
        val data = bytes("mac_plain.lipplan").copyOf()
        data[8] = 2
        assertFailsWith<PlanFileError.MacOnlyFormat> { PlanFile.decode(data, null) }
        data[8] = 9
        assertFailsWith<PlanFileError.NewerFormat> { PlanFile.decode(data, null) }
        val newer = """{"format":2}""".encodeToByteArray()
        assertFailsWith<PlanFileError.NewerFormat> { PlanDocument.parse(newer) }
    }

    @Test fun savesWithAndWithoutAPin() {
        val doc = PlanDocument.empty().withTaskCompleted("x", true)
        val key = PlanFile.newKey(pin, iterations = 1_000)
        val sealed = PlanFile.encode(doc.encode(), key)
        assertTrue(PlanFile.needsPin(sealed))
        assertFalse(sealed.decodeToString().contains("\"x\""))
        val (json, reopened) = PlanFile.decode(sealed, pin)
        assertEquals(setOf("x"), PlanDocument.parse(json).completedTaskKeys)
        assertTrue(PlanFile.matches(pin, assertNotNull(reopened)))
        assertFalse(PlanFile.matches("246811", reopened))
        assertFailsWith<PlanFileError.PinTooShort> { PlanFile.newKey("12345") }
        val plain = PlanFile.encode(doc.encode(), null)
        assertFalse(PlanFile.needsPin(plain))
        assertNull(PlanFile.decode(plain, null).second)
    }

    @Test fun editsKeepEverythingElse() {
        val (doc, _) = open("mac_plain.lipplan")
        assertSame(doc, doc.withAccounts(doc.accounts).withProfile(doc.profile!!).withSpendingPolicy(doc.spendingPolicy))
        val first = doc.accounts.first()
        val edited = doc.withAccounts(listOf(first.copy(currentBalance = 123_456.78)) + doc.accounts.drop(1))
        assertEquals(123_456.78, edited.accounts.first().currentBalance)
        val changed = macArchive.keys.filter { macArchive[it] != edited.root[it] }
        assertEquals(listOf("accounts"), changed)
    }

    @Test fun editsLifeEvents() {
        val (doc, _) = open("mac_plain.lipplan")
        assertSame(doc, doc.withLifeEvents(doc.lifeEvents))
        val (sale, care) = doc.lifeEvents
        assertEquals(EventRecurrence.Monthly, care.recurrence)
        assertEquals(CalendarDate(2040, 1, 1), care.endDate)

        // Make the care costs one-off, drop the sale, and add a gift.
        val gift = LifeEvent(name = "Gift to Sam", eventType = LifeEventType.Gift, eventDate = CalendarDate(2030, 3, 1),
                             direction = CashFlowDirection.Outflow, amount = 20_000.0)
        val edited = doc.withLifeEvents(listOf(care.copy(recurrence = EventRecurrence.OneTime, endDate = null, notes = null), gift))
        assertEquals(listOf("lifeEvents"), macArchive.keys.filter { macArchive[it] != edited.root[it] })
        assertEquals(listOf(care.copy(recurrence = EventRecurrence.OneTime, endDate = null, notes = null), gift), edited.lifeEvents)

        val records = edited.root.getValue("lifeEvents").jsonArray.map { it.jsonObject }
        val careRecord = records.first { it.string("uid") == care.id }
        val macCare = macArchive.getValue("lifeEvents").jsonArray.map { it.jsonObject }.first { it.string("uid") == care.id }
        assertEquals("one_time", careRecord.string("recurrence"))
        assertFalse("endDate" in careRecord)    // cleared fields leave the record, as the Mac writes them
        assertFalse("notes" in careRecord)
        assertEquals(macCare["createdAt"], careRecord["createdAt"])
        assertEquals(0, careRecord.int("sortIndex"))
        val giftRecord = records.first { it.string("uid") == gift.id }
        assertEquals("gift", giftRecord.string("eventType"))
        assertEquals("2030-03-01", giftRecord.string("eventDate"))
        assertEquals(1, giftRecord.int("sortIndex"))
        assertNotNull(giftRecord["createdAt"])

        // The projection sees the gift in 2030.
        val year = ProjectionEngine.run(assertNotNull(edited.projectionInputs(2026))).annual.first { it.year == 2030 }
        assertTrue(year.lifeEvents.any { it.name == "Gift to Sam" && it.amount == -20_000.0 })
    }

    @Test fun editsTheCashPlan() {
        val (doc, _) = open("mac_plain.lipplan")
        assertSame(doc, doc.withCashPlan(doc.cashPlan))
        val cash = doc.cashPlan
        val brokerage = doc.accountsWithCashHoldings.first { it.id == "a1" }
        assertTrue(brokerage.holdsCashFund)
        assertNull(cash.designation(brokerage))

        // Fund the brokerage's cash as the reserve, pay the annuity into it, and add a goal.
        val car = CashGoal(name = "Car", targetAmount = 30_000.0, targetDate = CalendarDate(2029, 6, 1), savedAmount = 5_000.0)
        val plan = cash.copy(policy = cash.policy.copy(reserveMonths = 9.0, fundingTiming = CashFundingTiming.SkipReserveAfterDownMarket),
                             goals = cash.goals + car)
            .updatingDetail("a1") { it.copy(designation = CashDesignation.Reserve, cashRate = 4.25) }
            .settingDeposit("i2", "a1")
        val edited = doc.withCashPlan(plan)
        assertEquals(listOf("cash"), macArchive.keys.filter { macArchive[it] != edited.root[it] })
        assertEquals(plan, edited.cashPlan)
        assertEquals(CashDesignation.Reserve, edited.cashPlan.designation(brokerage))
        assertEquals(mapOf("i2" to "a1"), edited.cashPlan.depositTargets)
        val inputs = assertNotNull(edited.projectionInputs(2026))
        assertEquals(9.0, inputs.cash.reserveMonths)
        assertEquals(4.25, inputs.accounts.first { it.id == "a1" }.cashYield)
        ProjectionEngine.run(inputs)

        // Turning it off removes the record; a plan without one is left alone.
        val off = edited.withCashPlan(null)
        assertFalse(off.hasCashPlan)
        assertFalse(off.cashPlan.policy.isActive)
        assertSame(off, off.withCashPlan(null))
        assertNull(doc.cashFundYield("a1"))
    }

    @Test fun cashGoalProgressAndChecks() {
        val today = CalendarDate(2026, 1, 15)
        val roof = CashGoal(name = "Roof", targetAmount = 12_000.0, targetDate = CalendarDate(2027, 1, 15), savedAmount = 6_000.0)
        assertEquals(GoalStatus.Behind, GoalProgress.of(roof, today).status)
        assertEquals(500.0, GoalProgress.of(roof, today).requiredMonthly)
        val onTrack = GoalProgress.of(roof.copy(monthlyContribution = 500.0), today)
        assertEquals(GoalStatus.OnTrack, onTrack.status)
        assertEquals(CalendarDate(2027, 1, 15), onTrack.projectedFundedDate)
        assertEquals(GoalStatus.Funded, GoalProgress.of(roof.copy(savedAmount = 12_000.0), today).status)
        assertEquals(GoalStatus.Overdue, GoalProgress.of(roof.copy(targetDate = today), today).status)
        assertEquals(10, GoalProgress.monthsBetween(today, CalendarDate(2026, 12, 14)))

        val (doc, _) = open("mac_plain.lipplan")
        assertTrue(doc.cashPlan.issues.isEmpty())
        val bad = doc.cashPlan.copy(policy = doc.cashPlan.policy.copy(reserveMonths = 200.0),
                                    goals = listOf(roof.copy(name = " ", targetAmount = 0.0)))
        assertEquals(listOf("Reserve months must be between 0 and 120.", "Goal name is required.",
                            "A goal needs a target above zero."), bad.issues)
    }

    @Test fun removingAnAccountTakesItsHoldings() {
        val (doc, _) = open("mac_plain.lipplan")
        val withHoldings = doc.accounts.first { a -> doc.root["holdings"].toString().contains(a.id) }
        val edited = doc.withAccounts(doc.accounts.filter { it.id != withHoldings.id })
        assertFalse(edited.root["holdings"].toString().contains(withHoldings.id))
    }

    /** Files for the Mac to check: saved unchanged, and edited. */
    @Test fun writesPlansForTheMac() {
        if (!updating) return
        val (doc, _) = open("mac_plain.lipplan")
        File(dir, "phone_plain.lipplan").writeBytes(PlanFile.encode(doc.encode(), null))
        File(dir, "phone_pin.lipplan").writeBytes(PlanFile.encode(doc.encode(), PlanFile.newKey(pin, iterations = 1_000)))

        val first = doc.accounts.first()
        val edited = doc
            .withAccounts(listOf(first.copy(currentBalance = 123_456.78)) + doc.accounts.drop(1))
            .withIncome(doc.income + IncomeSource(name = "Phone pension", incomeType = IncomeType.Pension, amount = 1_250.0,
                                                  frequency = IncomeFrequency.Monthly, startDate = CalendarDate(2027, 1, 1)))
            .withSpendingPolicy(SpendingPolicy(strategy = SpendingStrategy.VariablePercentage))
            .withAssumptions(doc.assumptions.copy(inflationRate = 3.1))
            .withTaskCompleted("rmd:2026", false)
            .withTaskCompleted("phone:task", true)
            .withLifeEvents(doc.lifeEvents.drop(1) + LifeEvent(
                name = "Phone gift", eventType = LifeEventType.Gift, eventDate = CalendarDate(2030, 3, 1),
                direction = CashFlowDirection.Outflow, amount = 20_000.0, recurrence = EventRecurrence.Annual,
                endDate = CalendarDate(2032, 12, 31), notes = "From the phone"))
            .withCashPlan(doc.cashPlan.let { c ->
                c.copy(policy = c.policy.copy(reserveMonths = 9.0, reserveRebuildQuarters = 4),
                       goals = c.goals + CashGoal(id = "phone-goal", name = "Phone car", targetAmount = 30_000.0,
                                                  targetDate = CalendarDate(2029, 6, 1), monthlyContribution = 400.0))
                    .updatingDetail("a1") { it.copy(designation = CashDesignation.Reserve, cashRate = 4.25) }
                    .settingDeposit("i2", "a1")
            })
        File(dir, "phone_edited.lipplan").writeBytes(PlanFile.encode(edited.encode(), null))
    }
}
