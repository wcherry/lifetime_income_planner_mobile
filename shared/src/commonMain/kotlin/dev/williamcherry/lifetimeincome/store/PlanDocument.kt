package dev.williamcherry.lifetimeincome.store

import dev.williamcherry.lifetimeincome.engine.Account
import dev.williamcherry.lifetimeincome.engine.AccountCategory
import dev.williamcherry.lifetimeincome.engine.AccountType
import dev.williamcherry.lifetimeincome.engine.CalendarDate
import dev.williamcherry.lifetimeincome.engine.CashFlowDirection
import dev.williamcherry.lifetimeincome.engine.CashPlan
import dev.williamcherry.lifetimeincome.engine.CashPlanSerializer
import dev.williamcherry.lifetimeincome.engine.EventRecurrence
import dev.williamcherry.lifetimeincome.engine.FilingStatus
import dev.williamcherry.lifetimeincome.engine.IncomeFrequency
import dev.williamcherry.lifetimeincome.engine.IncomeSource
import dev.williamcherry.lifetimeincome.engine.IncomeType
import dev.williamcherry.lifetimeincome.engine.LifeEvent
import dev.williamcherry.lifetimeincome.engine.LifeEventType
import dev.williamcherry.lifetimeincome.engine.MaritalStatus
import dev.williamcherry.lifetimeincome.engine.Owner
import dev.williamcherry.lifetimeincome.engine.PlanAssumptions
import dev.williamcherry.lifetimeincome.engine.PlanTask
import dev.williamcherry.lifetimeincome.engine.PlanTaskCategory
import dev.williamcherry.lifetimeincome.engine.Profile
import dev.williamcherry.lifetimeincome.engine.ProjectionEngine
import dev.williamcherry.lifetimeincome.engine.ProjectionInputs
import dev.williamcherry.lifetimeincome.engine.ProjectionResponse
import dev.williamcherry.lifetimeincome.engine.QuarterCashFunding
import dev.williamcherry.lifetimeincome.engine.Reconciliation
import dev.williamcherry.lifetimeincome.engine.ReferenceTableSet
import dev.williamcherry.lifetimeincome.engine.RothConversionMode
import dev.williamcherry.lifetimeincome.engine.SpendingCategory
import dev.williamcherry.lifetimeincome.engine.SpendingFrequency
import dev.williamcherry.lifetimeincome.engine.SpendingItem
import dev.williamcherry.lifetimeincome.engine.SpendingPolicy
import dev.williamcherry.lifetimeincome.engine.TaskContext
import dev.williamcherry.lifetimeincome.engine.TaskList
import dev.williamcherry.lifetimeincome.engine.Taxability
import dev.williamcherry.lifetimeincome.engine.WithdrawalStrategy
import dev.williamcherry.lifetimeincome.engine.applying
import dev.williamcherry.lifetimeincome.engine.newId
import dev.williamcherry.lifetimeincome.epochSeconds
import dev.williamcherry.lifetimeincome.todayParts
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * One household's plan as the Mac app's `PlanArchive` JSON, kept as a tree so that everything the phone
 * doesn't edit (scenarios, reviews, the spending tracker, holdings, tax documents, fields added by newer
 * versions) is saved back exactly as it was read. Typed views read from the tree; edits lay new values over
 * the matching records and return a new document. Immutable.
 */
class PlanDocument private constructor(val root: JsonObject) {

    companion object {
        /** The archive shape this version understands (PlanArchive.currentFormat). */
        const val CURRENT_FORMAT = 1

        /** Seconds between 1970 and 2001, the reference date of Swift's `Date`. */
        private const val SWIFT_EPOCH_OFFSET = 978_307_200.0

        internal val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

        fun parse(archiveJson: ByteArray): PlanDocument {
            val root = try {
                json.parseToJsonElement(archiveJson.decodeToString()).jsonObject
            } catch (e: Exception) {
                throw PlanFileError.Corrupt
            }
            val format = (root["format"] as? JsonPrimitive)?.intOrNull ?: CURRENT_FORMAT
            if (format > CURRENT_FORMAT) throw PlanFileError.NewerFormat
            return PlanDocument(root).migratingCashPlan()
        }

        /** A new, empty plan. */
        fun empty(): PlanDocument = PlanDocument(JsonObject(mapOf("format" to JsonPrimitive(CURRENT_FORMAT))))

        /** Now, as Swift's `Date` encodes it: seconds since 2001-01-01. */
        fun now(): Double = epochSeconds() - SWIFT_EPOCH_OFFSET

        fun today(): CalendarDate = todayParts().let { (y, m, d) -> CalendarDate(y, m, d) }
    }

    /** The archive JSON, stamped with the save time. */
    fun encode(): ByteArray = JsonObject(root + ("savedAt" to JsonPrimitive(now()))).toString().encodeToByteArray()

    // MARK: Reading

    private fun obj(key: String): JsonObject? = root[key] as? JsonObject
    private fun list(key: String): List<JsonObject> = (root[key] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

    val isEmpty: Boolean get() = obj("profile") == null && list("accounts").isEmpty() && list("income").isEmpty()

    val profile: Profile? get() = obj("profile")?.let(Records::profile)

    /** The saved assumptions; null means the built-in defaults. */
    val savedAssumptions: PlanAssumptions? get() = obj("assumptions")?.let(Records::assumptions)

    val assumptions: PlanAssumptions get() = savedAssumptions ?: PlanAssumptions.Default

    /** The accounts as stored (no cash holdings or cash-plan details), in display order. */
    val accounts: List<Account> get() = sorted("accounts").map(Records::account)
    val income: List<IncomeSource> get() = sorted("income").map(Records::income)
    val spending: List<SpendingItem> get() = sorted("spending").map(Records::spending)
    val lifeEvents: List<LifeEvent> get() = sorted("lifeEvents").map(Records::lifeEvent)

    private fun sorted(key: String) = list(key).sortedBy { it.int("sortIndex") ?: 0 }

    val cashPlan: CashPlan get() = blob("cash", CashPlanSerializer) ?: CashPlan.Empty

    /** Whether the plan has cash settings saved at all. */
    val hasCashPlan: Boolean get() = obj("cash") != null

    val spendingPolicy: SpendingPolicy get() = blob("spendingPolicy", SpendingPolicy.serializer()) ?: SpendingPolicy.Fixed

    /** The user's edited reference tables, or the built-in ones. */
    val referenceTables: ReferenceTableSet
        get() = obj("referenceTables")?.let { decodeData(it["tables"], ReferenceTableSet.serializer()) } ?: ReferenceTableSet.BuiltIn

    val tablesCustomized: Boolean get() = obj("referenceTables") != null

    val completedTaskKeys: Set<String> get() = list("taskCompletions").mapNotNull { it.string("taskKey") }.toSet()

    /** The funding the latest quarterly review proposed from actual balances. */
    val latestReviewProposal: QuarterCashFunding?
        get() = list("cashFundingReviews")
            .sortedWith(compareByDescending<JsonObject> { it.int("year") ?: 0 }.thenByDescending { it.int("quarter") ?: 0 })
            .firstNotNullOfOrNull { review ->
                val data = decodeData(review["data"], JsonObject.serializer()) ?: return@firstNotNullOfOrNull null
                data["proposal"]?.takeIf { it != JsonNull }?.let {
                    runCatching { json.decodeFromJsonElement(QuarterCashFunding.serializer(), it) }.getOrNull()
                }
            }

    /** Dollars each account holds in CASH funds, from its holdings. */
    private val cashHoldingsByAccount: Map<String, Double>
        get() {
            val out = LinkedHashMap<String, Double>()
            for (h in list("holdings")) {
                if (h.string("fundType") != "cash") continue
                val account = h.string("accountUid") ?: continue
                out[account] = (out[account] ?: 0.0) + (h.double("shares") ?: 0.0) * (h.double("price") ?: 0.0)
            }
            return out
        }

    /** The accounts with the cash their holdings hold, which decides whether an account has a cash fund. */
    val accountsWithCashHoldings: List<Account>
        get() {
            val holdings = cashHoldingsByAccount
            return accounts.map { a -> holdings[a.id]?.let { a.copy(cashHoldings = it) } ?: a }
        }

    /** The value-weighted yield of an account's CASH holdings, percent; null without any. */
    fun cashFundYield(accountId: String): Double? {
        val funds = list("holdings").filter { it.string("accountUid") == accountId && it.string("fundType") == "cash" }
        val values = funds.map { (it.double("shares") ?: 0.0) * (it.double("price") ?: 0.0) }
        val total = values.sum()
        if (total <= 0) return null
        return funds.zip(values).sumOf { (h, v) -> v * (h.double("dividendYield") ?: 0.0) } / total
    }

    /** The engine's inputs, as the Mac app's `Household.projectionInputs`; null without a profile. */
    fun projectionInputs(currentYear: Int): ProjectionInputs? {
        val profile = profile ?: return null
        val cash = cashPlan
        val accounts = accountsWithCashHoldings.applying(cash.accountDetails)
        val saved = savedAssumptions
        return ProjectionInputs(
            currentYear = currentYear, profile = profile, accounts = accounts, income = income, spending = spending,
            lifeEvents = lifeEvents, assumptions = saved ?: PlanAssumptions.Default, assumptionsAreDefault = saved == null,
            cash = cash.policy, cashDesignations = cash.designations, cashIncomeDeposits = cash.depositTargets,
            spendingPolicy = spendingPolicy,
        ).using(referenceTables)
    }

    /** This quarter's and year's tasks with their completion state (the Mac app's `TaskTracker.tasks`). */
    fun tasks(today: CalendarDate, inputs: ProjectionInputs, projection: ProjectionResponse): List<PlanTask> {
        val completed = completedTaskKeys
        val quarter = Reconciliation.quarterOfMonth(today.month)
        val funding = if (projection.startYear == today.year) QuarterCashFunding.build(inputs, projection, quarter) else null
        val tasks = TaskList.derive(TaskContext(
            currentYear = today.year,
            currentYearProjection = projection.annual.firstOrNull { it.year == today.year },
            currentQuarterProjection = projection.quarterly.firstOrNull { it.year == today.year && it.quarter == quarter },
            cashFunding = funding,
        )).map { it.copy(completed = it.key in completed) }.toMutableList()
        val proposal = latestReviewProposal
        if (proposal != null && inputs.cash.isActive) {
            val proposed = TaskList.cashFundingTasks(proposal).map { it.copy(completed = it.key in completed) }
            if (proposal.year == today.year && proposal.quarter == quarter) {
                tasks.removeAll { isProjectedCashTask(it) && !it.completed }
                tasks.addAll(0, proposed)
            } else if (proposed.any { !it.completed }) {
                tasks.addAll(0, proposed)
            }
        }
        return tasks
    }

    private fun isProjectedCashTask(task: PlanTask): Boolean {
        val cash = task.category == PlanTaskCategory.CashSale || task.category == PlanTaskCategory.CashTransfer ||
            task.key.startsWith("cash_sale_tax:")
        return cash && !task.key.contains(":review")
    }

    // MARK: Editing

    private fun with(key: String, value: JsonElement?): PlanDocument =
        PlanDocument(JsonObject(if (value == null) root - key else root + (key to value)))

    fun withProfile(profile: Profile): PlanDocument {
        val existing = obj("profile")
        if (existing != null && Records.profile(existing) == profile) return this
        return with("profile", Records.overlay(existing, Records.profileFields(profile), created = true))
    }

    /** Save assumptions; null reverts to the built-in defaults. */
    fun withAssumptions(assumptions: PlanAssumptions?): PlanDocument {
        if (assumptions == null) return with("assumptions", null)
        val existing = obj("assumptions")
        if (existing != null && Records.assumptions(existing) == assumptions) return this
        return with("assumptions", Records.overlay(existing, Records.assumptionsFields(assumptions), created = false))
    }

    fun withAccounts(accounts: List<Account>): PlanDocument {
        var doc = withList("accounts", accounts, { it.id }, Records::account, Records::accountFields)
        val kept = accounts.map { it.id }.toSet()
        val removed = this.accounts.map { it.id }.filter { it !in kept }
        if (removed.isNotEmpty()) {
            // An account's holdings and cash details go with it.
            val holdings = doc.list("holdings").filter { it.string("accountUid") !in removed }
            if (doc.root["holdings"] != null) doc = doc.with("holdings", JsonArray(holdings))
            val cash = doc.cashPlan
            if (cash.accountDetails.any { it.accountId in removed }) {
                doc = doc.withCashPlan(cash.copy(accountDetails = cash.accountDetails.filter { it.accountId !in removed }))
            }
        }
        return doc
    }

    fun withIncome(income: List<IncomeSource>) = withList("income", income, { it.id }, Records::income, Records::incomeFields)
    fun withSpending(spending: List<SpendingItem>) = withList("spending", spending, { it.id }, Records::spending, Records::spendingFields)
    fun withLifeEvents(events: List<LifeEvent>) = withList("lifeEvents", events, { it.id }, Records::lifeEvent, Records::lifeEventFields)

    /** Save the cash plan; null removes it (the Mac's Turn Off: no reserve, goals or maturity dates). */
    fun withCashPlan(plan: CashPlan?): PlanDocument {
        val existing = obj("cash")
        if (plan == null) return if (existing == null) this else with("cash", null)
        if (existing != null && cashPlan == plan) return this
        return with("cash", JsonObject(mapOf("data" to encodeData(plan, CashPlanSerializer), "updatedAt" to JsonPrimitive(now()))))
    }

    /** Fixed spending with default settings clears the stored policy, as on the Mac. */
    fun withSpendingPolicy(policy: SpendingPolicy): PlanDocument {
        require(policy.issues.isEmpty()) { policy.issues.joinToString("\n") }
        if (policy == SpendingPolicy.Fixed) return with("spendingPolicy", null)
        if (obj("spendingPolicy") != null && spendingPolicy == policy) return this
        return with("spendingPolicy",
                    JsonObject(mapOf("data" to encodeData(policy, SpendingPolicy.serializer()), "updatedAt" to JsonPrimitive(now()))))
    }

    /** Check a task off, or clear it. Both are idempotent. */
    fun withTaskCompleted(key: String, completed: Boolean): PlanDocument {
        val existing = list("taskCompletions")
        val has = existing.any { it.string("taskKey") == key }
        return when {
            completed && !has -> with("taskCompletions", JsonArray(existing + JsonObject(mapOf(
                "taskKey" to JsonPrimitive(key), "completedAt" to JsonPrimitive(now())))))
            !completed && has -> with("taskCompletions", JsonArray(existing.filter { it.string("taskKey") != key }))
            else -> this
        }
    }

    /** A cash plan saved before cash became the spending buffer gets explicit account roles (as on restore). */
    private fun migratingCashPlan(): PlanDocument {
        val stored = obj("cash")?.let { decodeData(it["data"], JsonObject.serializer()) } ?: return this
        if (CashPlanSerializer.storedVersion(stored) >= CashPlan.CURRENT_VERSION) return this
        return PlanDocument(JsonObject(root - "cash")).withCashPlan(cashPlan.migrated(accounts))
    }

    /**
     * Lay [values] over the records in [key], matched by uid: changed records get the new fields and a new
     * updatedAt, new ones are added after the rest, and records not in [values] are removed. Display order
     * follows [values].
     */
    private fun <T> withList(
        key: String, values: List<T>, id: (T) -> String, read: (JsonObject) -> T, fields: (T) -> Map<String, JsonElement?>,
    ): PlanDocument {
        val byUid = list(key).associateBy { it.string("uid") }
        val records = values.mapIndexed { index, value ->
            val existing = byUid[id(value)]
            val base = if (existing != null && read(existing) == value) existing else Records.overlay(existing, fields(value), created = true)
            JsonObject(base + ("sortIndex" to JsonPrimitive(index)))
        }
        val unchanged = records.size == byUid.size && records.zip(sorted(key)).all { (a, b) -> a == b }
        return if (unchanged) this else with(key, JsonArray(records))
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun <T> decodeData(element: JsonElement?, serializer: KSerializer<T>): T? {
        val text = (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        return runCatching { json.decodeFromString(serializer, Base64.decode(text).decodeToString()) }.getOrNull()
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun <T> encodeData(value: T, serializer: KSerializer<T>): JsonPrimitive =
        JsonPrimitive(Base64.encode(json.encodeToString(serializer, value).encodeToByteArray()))

    private fun <T> blob(key: String, serializer: KSerializer<T>): T? = obj(key)?.let { decodeData(it["data"], serializer) }
}

internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
internal fun JsonObject.double(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

/** Archive records to engine values and back (the Mac app's Records+Engine.swift). */
internal object Records {
    private inline fun <reified E : Enum<E>> enum(raw: String?, fallback: E): E =
        raw?.let { runCatching { PlanDocument.json.decodeFromJsonElement(kotlinx.serialization.serializer<E>(), JsonPrimitive(it)) }.getOrNull() }
            ?: fallback

    private inline fun <reified E : Enum<E>> raw(value: E): JsonPrimitive =
        PlanDocument.json.encodeToJsonElement(kotlinx.serialization.serializer<E>(), value).jsonPrimitive

    private fun date(raw: String?): CalendarDate = raw?.let { CalendarDate.parseIso(it) } ?: CalendarDate(1970, 1, 1)

    private fun s(v: String?) = v?.let { JsonPrimitive(it) }
    private fun d(v: Double?) = v?.let { JsonPrimitive(it) }
    private fun i(v: Int?) = v?.let { JsonPrimitive(it) }
    private fun b(v: Boolean) = JsonPrimitive(v)

    /** [existing] with [fields] laid over it (null removes a key) and a fresh updatedAt. */
    fun overlay(existing: JsonObject?, fields: Map<String, JsonElement?>, created: Boolean): JsonObject {
        val out = LinkedHashMap<String, JsonElement>(existing ?: emptyMap())
        for ((k, v) in fields) if (v == null) out.remove(k) else out[k] = v
        val now = JsonPrimitive(PlanDocument.now())
        if (created && existing == null) out["createdAt"] = now
        out["updatedAt"] = now
        return JsonObject(out)
    }

    fun profile(o: JsonObject) = Profile(
        firstName = o.string("firstName") ?: "", lastName = o.string("lastName") ?: "",
        dateOfBirth = date(o.string("dateOfBirth")),
        maritalStatus = enum(o.string("maritalStatus"), MaritalStatus.Single),
        filingStatus = enum(o.string("filingStatus"), FilingStatus.Single),
        state = o.string("state") ?: "", retirementDate = date(o.string("retirementDate")),
        lifeExpectancy = o.int("lifeExpectancy") ?: 90,
        spouseFirstName = o.string("spouseFirstName"), spouseLastName = o.string("spouseLastName"),
        spouseDateOfBirth = o.string("spouseDateOfBirth")?.let(::date), spouseLifeExpectancy = o.int("spouseLifeExpectancy"),
    )

    fun profileFields(p: Profile) = mapOf(
        "firstName" to s(p.firstName), "lastName" to s(p.lastName), "dateOfBirth" to s(p.dateOfBirth.toString()),
        "maritalStatus" to raw(p.maritalStatus), "filingStatus" to raw(p.filingStatus), "state" to s(p.state),
        "retirementDate" to s(p.retirementDate.toString()), "lifeExpectancy" to i(p.lifeExpectancy),
        "spouseFirstName" to s(p.spouseFirstName), "spouseLastName" to s(p.spouseLastName),
        "spouseDateOfBirth" to s(p.spouseDateOfBirth?.toString()), "spouseLifeExpectancy" to i(p.spouseLifeExpectancy),
    )

    fun assumptions(o: JsonObject): PlanAssumptions {
        val d = PlanAssumptions.Default
        return PlanAssumptions(
            inflationRate = o.double("inflationRate") ?: d.inflationRate,
            investmentReturnRate = o.double("investmentReturnRate") ?: d.investmentReturnRate,
            healthcareInflationRate = o.double("healthcareInflationRate") ?: d.healthcareInflationRate,
            socialSecurityColaRate = o.double("socialSecurityColaRate") ?: d.socialSecurityColaRate,
            rothConversionCeiling = o.double("rothConversionCeiling") ?: d.rothConversionCeiling,
            rothConversionStartYear = o.int("rothConversionStartYear"),
            rothConversionEndYear = o.int("rothConversionEndYear"),
            withdrawalStrategy = enum(o.string("withdrawalStrategy"), WithdrawalStrategy.Conventional),
            acaBenchmarkAnnualPremium = o.double("acaBenchmarkAnnualPremium") ?: d.acaBenchmarkAnnualPremium,
            medicarePartBAnnualPremium = o.double("medicarePartBAnnualPremium") ?: d.medicarePartBAnnualPremium,
            avoidEarlyWithdrawalPenalty = o.bool("avoidEarlyWithdrawalPenalty") ?: d.avoidEarlyWithdrawalPenalty,
            medicareEnrollmentAge = o.int("medicareEnrollmentAge") ?: d.medicareEnrollmentAge,
            rothConversionMode = enum(o.string("rothConversionMode"), RothConversionMode.FixedCeiling),
        )
    }

    fun assumptionsFields(a: PlanAssumptions) = mapOf(
        "inflationRate" to d(a.inflationRate), "investmentReturnRate" to d(a.investmentReturnRate),
        "healthcareInflationRate" to d(a.healthcareInflationRate), "socialSecurityColaRate" to d(a.socialSecurityColaRate),
        "rothConversionCeiling" to d(a.rothConversionCeiling), "rothConversionStartYear" to i(a.rothConversionStartYear),
        "rothConversionEndYear" to i(a.rothConversionEndYear), "withdrawalStrategy" to raw(a.withdrawalStrategy),
        "acaBenchmarkAnnualPremium" to d(a.acaBenchmarkAnnualPremium),
        "medicarePartBAnnualPremium" to d(a.medicarePartBAnnualPremium),
        "avoidEarlyWithdrawalPenalty" to b(a.avoidEarlyWithdrawalPenalty),
        "medicareEnrollmentAge" to i(a.medicareEnrollmentAge), "rothConversionMode" to raw(a.rothConversionMode),
    )

    fun account(o: JsonObject) = Account(
        id = o.string("uid") ?: newId(), name = o.string("name") ?: "",
        category = enum(o.string("category"), AccountCategory.Taxable),
        accountType = enum(o.string("accountType"), AccountType.Brokerage),
        owner = enum(o.string("owner"), Owner.Primary),
        currentBalance = o.double("currentBalance") ?: 0.0, expectedRoi = o.double("expectedRoi") ?: 0.0,
        dividendYield = o.double("dividendYield") ?: 0.0, costBasis = o.double("costBasis"),
        allocationStockPct = o.int("allocationStockPct"), allocationBondPct = o.int("allocationBondPct"),
        allocationCashPct = o.int("allocationCashPct"), withdrawalRestrictions = o.string("withdrawalRestrictions"),
    )

    fun accountFields(a: Account) = mapOf(
        "uid" to s(a.id), "name" to s(a.name), "category" to raw(a.category), "accountType" to raw(a.accountType),
        "owner" to raw(a.owner), "currentBalance" to d(a.currentBalance), "expectedRoi" to d(a.expectedRoi),
        "dividendYield" to d(a.dividendYield), "costBasis" to d(a.costBasis),
        "allocationStockPct" to i(a.allocationStockPct), "allocationBondPct" to i(a.allocationBondPct),
        "allocationCashPct" to i(a.allocationCashPct), "withdrawalRestrictions" to s(a.withdrawalRestrictions),
    )

    fun income(o: JsonObject) = IncomeSource(
        id = o.string("uid") ?: newId(), name = o.string("name") ?: "",
        incomeType = enum(o.string("incomeType"), IncomeType.Pension), owner = enum(o.string("owner"), Owner.Primary),
        amount = o.double("amount") ?: 0.0, frequency = enum(o.string("frequency"), IncomeFrequency.Annual),
        startDate = date(o.string("startDate")), endDate = o.string("endDate")?.let(::date),
        growthRate = o.double("growthRate") ?: 0.0, cola = o.bool("cola") ?: false,
        taxability = enum(o.string("taxability"), Taxability.Taxable), notes = o.string("notes"),
    )

    fun incomeFields(v: IncomeSource) = mapOf(
        "uid" to s(v.id), "name" to s(v.name), "incomeType" to raw(v.incomeType), "owner" to raw(v.owner),
        "amount" to d(v.amount), "frequency" to raw(v.frequency), "startDate" to s(v.startDate.toString()),
        "endDate" to s(v.endDate?.toString()), "growthRate" to d(v.growthRate), "cola" to b(v.cola),
        "taxability" to raw(v.taxability), "notes" to s(v.notes),
    )

    fun spending(o: JsonObject) = SpendingItem(
        id = o.string("uid") ?: newId(), name = o.string("name") ?: "",
        category = enum(o.string("category"), SpendingCategory.Essential), amount = o.double("amount") ?: 0.0,
        frequency = enum(o.string("frequency"), SpendingFrequency.Annual),
        inflationAdjusted = o.bool("inflationAdjusted") ?: true,
        startYear = o.int("startYear"), endYear = o.int("endYear"), notes = o.string("notes"),
    )

    fun spendingFields(v: SpendingItem) = mapOf(
        "uid" to s(v.id), "name" to s(v.name), "category" to raw(v.category), "amount" to d(v.amount),
        "frequency" to raw(v.frequency), "inflationAdjusted" to b(v.inflationAdjusted),
        "startYear" to i(v.startYear), "endYear" to i(v.endYear), "notes" to s(v.notes),
    )

    fun lifeEvent(o: JsonObject) = LifeEvent(
        id = o.string("uid") ?: newId(), name = o.string("name") ?: "",
        eventType = enum(o.string("eventType"), LifeEventType.Other), eventDate = date(o.string("eventDate")),
        direction = enum(o.string("direction"), CashFlowDirection.Inflow), amount = o.double("amount") ?: 0.0,
        taxable = o.bool("taxable") ?: false, inflationAdjusted = o.bool("inflationAdjusted") ?: false,
        recurrence = enum(o.string("recurrence"), EventRecurrence.OneTime), endDate = o.string("endDate")?.let(::date),
        notes = o.string("notes"),
    )

    fun lifeEventFields(v: LifeEvent) = mapOf(
        "uid" to s(v.id), "name" to s(v.name), "eventType" to raw(v.eventType), "eventDate" to s(v.eventDate.toString()),
        "direction" to raw(v.direction), "amount" to d(v.amount), "taxable" to b(v.taxable),
        "inflationAdjusted" to b(v.inflationAdjusted), "recurrence" to raw(v.recurrence),
        "endDate" to s(v.endDate?.toString()), "notes" to s(v.notes),
    )
}
