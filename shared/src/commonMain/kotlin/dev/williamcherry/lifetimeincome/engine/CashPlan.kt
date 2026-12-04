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
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

// Cash management settings (Cash/CashPlan.swift and CashFunds.swift).

@Serializable
enum class CashFundingTiming {
    /** Fund the next quarter and top the reserve back up every quarter. */
    @SerialName("full_quarter") FullQuarter,
    /** After a down market, fund only the next quarter and leave the reserve gap. */
    @SerialName("skip_reserve_after_down_market") SkipReserveAfterDownMarket,
}

@Serializable
enum class CashDesignation {
    @SerialName("operating") Operating,
    @SerialName("reserve") Reserve;

    companion object {
        /** Checking pays the bills; savings, money market and CDs hold the reserve. */
        fun defaultFor(type: AccountType): CashDesignation? = when (type) {
            AccountType.Checking -> Operating
            AccountType.Savings, AccountType.MoneyMarket, AccountType.Cd -> Reserve
            else -> null
        }
    }
}

fun isCashAccountType(type: AccountType): Boolean = when (type) {
    AccountType.Savings, AccountType.Checking, AccountType.MoneyMarket, AccountType.Cd, AccountType.Hsa -> true
    else -> false
}

/** Savings, checking, money market, CD and HSA accounts. */
val Account.isCash: Boolean get() = isCashAccountType(accountType)

/** A taxable cash account. */
val Account.isSpendableCash: Boolean get() = isCash && category == AccountCategory.Taxable

/** Share of the balance held in cash, 0...1. */
val Account.cashFraction: Double
    get() {
        if (isCash) return 1.0
        val holdings = cashHoldings
        if (holdings != null && currentBalance > 0) return mn(mx(holdings / currentBalance, 0.0), 1.0)
        return mn(mx((allocationCashPct ?: 0).toDouble(), 0.0), 100.0) / 100
    }

/** A taxable investment account holding some cash, usable as operating or reserve cash. */
val Account.holdsCashFund: Boolean get() = category == AccountCategory.Taxable && !isCash && cashFraction > 0

fun cashFundId(accountId: String): String = "$accountId#cash"

fun Account.cdPenaltyFraction(policy: CashPolicy): Double {
    if (accountType != AccountType.Cd) return 0.0
    return mn(mx(expectedRoi, 0.0) / 100 * mx(policy.cdPenaltyMonths, 0.0) / 12, 1.0)
}

fun Account.hasMatured(year: Int, today: CalendarDate? = null): Boolean {
    val maturity = maturityDate ?: return false
    return if (today != null) maturity <= today else maturity.year <= year
}

/** Cash this account provides at [balance], less a CD's early-withdrawal haircut. */
fun Account.usableCash(balance: Double, year: Int, policy: CashPolicy, today: CalendarDate? = null): Double {
    val held = balance * cashFraction
    if (accountType != AccountType.Cd || hasMatured(year, today)) return held
    return held * (1 - cdPenaltyFraction(policy))
}

/** Accounts with CD maturity dates and cash fund yields from the cash plan. */
fun List<Account>.applying(details: List<CashAccountDetail>): List<Account> {
    if (details.isEmpty()) return this
    return map { a ->
        val d = details.firstOrNull { it.accountId == a.id }
        a.copy(maturityDate = d?.maturityDate, cashYield = d?.cashRate)
    }
}

/** Designated brokerage cash funds split out as cash accounts; idempotent. */
fun List<Account>.splittingCashFunds(
    designations: Map<String, CashDesignation>,
): Pair<List<Account>, Map<String, CashDesignation>> {
    val existing = map { it.id }.toSet()
    val accounts = mutableListOf<Account>()
    val roles = designations.toMutableMap()
    for (account in this) {
        val fundId = cashFundId(account.id)
        val role = designations[account.id]
        if (role == null || !account.holdsCashFund || fundId in existing) {
            accounts += account
            continue
        }
        val total = account.currentBalance
        val cash = total * account.cashFraction
        val rate = account.cashYield ?: 0.0
        var invested = account.copy(
            currentBalance = total - cash,
            costBasis = account.costBasis?.let { mx(it - cash, 0.0) },
            cashHoldings = 0.0,
            allocationCashPct = 0,
            cashYield = null,
        )
        if (total - cash > 0) invested = invested.copy(expectedRoi = (account.expectedRoi * total - rate * cash) / (total - cash))
        accounts += invested
        accounts += Account(
            id = fundId, name = "${account.name} cash fund", category = AccountCategory.Taxable,
            accountType = AccountType.MoneyMarket, owner = account.owner, currentBalance = cash, expectedRoi = rate,
            costBasis = cash,
        )
        roles.remove(account.id)
        roles[fundId] = role
    }
    return accounts to roles
}

/** Whether an account's cash can be used in [year] (retirement cash only from 59½; HSAs always). */
fun isCashAccessible(account: Account, year: Int, primaryFreeYear: Int, spouseFreeYear: Int?): Boolean {
    if (account.accountType == AccountType.Hsa) return true
    return when (account.category) {
        AccountCategory.Taxable -> true
        AccountCategory.TaxDeferred, AccountCategory.TaxFree -> {
            val freeYear = if (account.owner == Owner.Spouse) (spouseFreeYear ?: Int.MAX_VALUE) else primaryFreeYear
            year >= freeYear
        }
        AccountCategory.Other -> false
    }
}

/** The projection-affecting cash settings. [Off] changes nothing. */
@Serializable(with = CashPolicySerializer::class)
data class CashPolicy(
    /** Reserve target in months of that year's spending; 0 disables. */
    val reserveMonths: Double = 0.0,
    /** Reserve target in dollars; the larger target applies. */
    val reserveFixedAmount: Double = 0.0,
    val enabled: Boolean = reserveMonths > 0 || reserveFixedAmount > 0,
    /** Months of interest a CD forfeits when cashed in early. */
    val cdPenaltyMonths: Double = 3.0,
    /** Quarters of spending operating cash holds after each funding. */
    val operatingBufferQuarters: Double = 1.0,
    val fundingTiming: CashFundingTiming = CashFundingTiming.FullQuarter,
    /** Quarters over which sales rebuild a depleted reserve. */
    val reserveRebuildQuarters: Int = 1,
) {
    val isActive: Boolean get() = enabled
    val hasReserve: Boolean get() = reserveMonths > 0 || reserveFixedAmount > 0

    fun reserveTarget(annualSpending: Double): Double {
        if (!hasReserve) return 0.0
        return mx(mx(reserveMonths, 0.0) / 12 * mx(annualSpending, 0.0), reserveFixedAmount, 0.0)
    }

    /** The most one quarter's sales add to the reserve. */
    fun reserveRebuildStep(target: Double): Double =
        if (reserveRebuildQuarters > 1) mx(target, 0.0) / reserveRebuildQuarters.toDouble() else Double.POSITIVE_INFINITY

    companion object {
        val Off = CashPolicy()
        val ReserveRebuildRange = 1..8
    }
}

/** Tolerant decoding, including plans saved before cash became a spending buffer. */
object CashPolicySerializer : KSerializer<CashPolicy> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("CashPolicy")

    override fun serialize(encoder: Encoder, value: CashPolicy) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("JSON only")
        json.encodeJsonElement(buildJsonObject {
            put("cdPenaltyMonths", value.cdPenaltyMonths)
            put("enabled", value.enabled)
            put("fundingTiming", json.json.encodeToJsonElement(CashFundingTiming.serializer(), value.fundingTiming))
            put("operatingBufferQuarters", value.operatingBufferQuarters)
            put("reserveFixedAmount", value.reserveFixedAmount)
            put("reserveMonths", value.reserveMonths)
            put("reserveRebuildQuarters", value.reserveRebuildQuarters)
        })
    }

    override fun deserialize(decoder: Decoder): CashPolicy {
        val json = decoder as? JsonDecoder ?: throw SerializationException("JSON only")
        val o = json.decodeJsonElement() as? JsonObject ?: throw SerializationException("Expected an object")
        fun d(key: String) = (o[key] as? JsonPrimitive)?.doubleOrNull
        val drawdown = (o["drawdownPosition"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val refill = (o["refillRule"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val months = d("reserveMonths") ?: 0.0
        val fixed = d("reserveFixedAmount") ?: 0.0
        val timing = o["fundingTiming"]?.let { runCatching { json.json.decodeFromJsonElement(CashFundingTiming.serializer(), it) }.getOrNull() }
            ?: if (refill == "when_market_up") CashFundingTiming.SkipReserveAfterDownMarket else CashFundingTiming.FullQuarter
        val usedLegacy = (drawdown?.let { it != "by_tax_category" } ?: false) || (refill?.let { it != "surplus_only" } ?: false)
        return CashPolicy(
            reserveMonths = months,
            reserveFixedAmount = fixed,
            enabled = (o["enabled"] as? JsonPrimitive)?.booleanOrNull ?: (months > 0 || fixed > 0 || usedLegacy),
            cdPenaltyMonths = d("cdPenaltyMonths") ?: 3.0,
            operatingBufferQuarters = d("operatingBufferQuarters") ?: 1.0,
            fundingTiming = timing,
            reserveRebuildQuarters = maxOf((o["reserveRebuildQuarters"] as? JsonPrimitive)?.intOrNull ?: 1, 1),
        )
    }
}

/** An income source paid into an account other than operating cash. */
@Serializable
data class CashIncomeDeposit(val incomeId: String, val accountId: String)

/** Whether income can be deposited to [account]: spendable cash or a taxable investment account. */
fun canReceiveIncomeDeposit(account: Account): Boolean =
    account.isSpendableCash || (account.category == AccountCategory.Taxable && !account.isCash)

@Serializable
data class CashGoal(
    val id: String = newId(),
    val name: String,
    val targetAmount: Double,
    val targetDate: CalendarDate,
    val savedAmount: Double = 0.0,
    val monthlyContribution: Double = 0.0,
)

@Serializable
data class CashAccountDetail(
    val accountId: String,
    val maturityDate: CalendarDate? = null,
    val designation: CashDesignation? = null,
    val cashRate: Double? = null,
)

data class CashBalances(val operating: Double = 0.0, val reserve: Double = 0.0) {
    val total: Double get() = operating + reserve
}

/** Everything configured for cash management. Stored as JSON in the plan. */
@Serializable(with = CashPlanSerializer::class)
data class CashPlan(
    val policy: CashPolicy = CashPolicy.Off,
    val goals: List<CashGoal> = emptyList(),
    val accountDetails: List<CashAccountDetail> = emptyList(),
    val incomeDeposits: List<CashIncomeDeposit> = emptyList(),
) {
    fun maturityDate(accountId: String): CalendarDate? = accountDetails.firstOrNull { it.accountId == accountId }?.maturityDate

    /** The account's cash role: set on its details, else (cash accounts) its type's default. */
    fun designation(account: Account): CashDesignation? {
        val set = accountDetails.firstOrNull { it.accountId == account.id }?.designation
        if (account.isSpendableCash) return set ?: CashDesignation.defaultFor(account.accountType)
        return if (account.holdsCashFund) set else null
    }

    fun updatingDetail(accountId: String, change: (CashAccountDetail) -> CashAccountDetail): CashPlan {
        val index = accountDetails.indexOfFirst { it.accountId == accountId }
        val detail = change(if (index >= 0) accountDetails[index] else CashAccountDetail(accountId))
        val empty = detail.maturityDate == null && detail.designation == null && detail.cashRate == null
        val list = accountDetails.toMutableList()
        when {
            index >= 0 && empty -> list.removeAt(index)
            index >= 0 -> list[index] = detail
            !empty -> list += detail
        }
        return copy(accountDetails = list)
    }

    /** Income id to deposit account id; unlisted income lands in operating cash. */
    val depositTargets: Map<String, String>
        get() = buildMap { for (d in incomeDeposits) if (d.incomeId !in this) put(d.incomeId, d.accountId) }

    fun depositAccount(incomeId: String): String? = incomeDeposits.firstOrNull { it.incomeId == incomeId }?.accountId

    fun settingDeposit(incomeId: String, accountId: String?): CashPlan =
        copy(incomeDeposits = incomeDeposits.filter { it.incomeId != incomeId } +
            listOfNotNull(accountId?.let { CashIncomeDeposit(incomeId, it) }))

    val designations: Map<String, CashDesignation>
        get() = buildMap { for (d in accountDetails) d.designation?.let { if (d.accountId !in this) put(d.accountId, it) } }

    fun cashBalances(accounts: List<Account>, today: CalendarDate? = null): CashBalances {
        var op = 0.0
        var res = 0.0
        for (account in accounts.applying(accountDetails)) {
            val role = designation(account) ?: continue
            val cash = account.usableCash(account.currentBalance, today?.year ?: Int.MAX_VALUE, policy, today)
            if (role == CashDesignation.Operating) op += cash else res += cash
        }
        return CashBalances(round2(op), round2(res))
    }

    /** Every spendable cash account gets an explicit role (its type's default unless set). */
    fun migrated(accounts: List<Account>): CashPlan {
        var details = accountDetails
        for (account in accounts) {
            if (!account.isSpendableCash) continue
            val role = CashDesignation.defaultFor(account.accountType) ?: continue
            val i = details.indexOfFirst { it.accountId == account.id }
            details = if (i >= 0) {
                if (details[i].designation == null) details.toMutableList().also { it[i] = it[i].copy(designation = role) } else details
            } else {
                details + CashAccountDetail(account.id, designation = role)
            }
        }
        return copy(accountDetails = details)
    }

    companion object {
        val Empty = CashPlan()
        /** 1 (no `version` key): cash was a withdrawal source. 2: cash is the spending buffer. */
        const val CURRENT_VERSION = 2
    }
}

object CashPlanSerializer : KSerializer<CashPlan> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("CashPlan")

    override fun serialize(encoder: Encoder, value: CashPlan) {
        val json = encoder as? JsonEncoder ?: throw SerializationException("JSON only")
        val j = json.json
        json.encodeJsonElement(buildJsonObject {
            put("accountDetails", j.encodeToJsonElement(ListSerializer(CashAccountDetail.serializer()), value.accountDetails))
            put("goals", j.encodeToJsonElement(ListSerializer(CashGoal.serializer()), value.goals))
            if (value.incomeDeposits.isNotEmpty()) {
                put("incomeDeposits", j.encodeToJsonElement(ListSerializer(CashIncomeDeposit.serializer()), value.incomeDeposits))
            }
            put("policy", j.encodeToJsonElement(CashPolicySerializer, value.policy))
            put("version", CashPlan.CURRENT_VERSION)
        })
    }

    override fun deserialize(decoder: Decoder): CashPlan {
        val json = decoder as? JsonDecoder ?: throw SerializationException("JSON only")
        val o = json.decodeJsonElement() as? JsonObject ?: throw SerializationException("Expected an object")
        val j = json.json
        return CashPlan(
            policy = o["policy"]?.let { j.decodeFromJsonElement(CashPolicySerializer, it) } ?: CashPolicy.Off,
            goals = o["goals"]?.let { j.decodeFromJsonElement(ListSerializer(CashGoal.serializer()), it) } ?: emptyList(),
            accountDetails = o["accountDetails"]?.let { j.decodeFromJsonElement(ListSerializer(CashAccountDetail.serializer()), it) }
                ?: emptyList(),
            incomeDeposits = o["incomeDeposits"]?.let { j.decodeFromJsonElement(ListSerializer(CashIncomeDeposit.serializer()), it) }
                ?: emptyList(),
        )
    }

    /** The stored format version of an encoded plan: 1 without one. */
    fun storedVersion(o: JsonObject): Int = o["version"]?.jsonPrimitive?.intOrNull ?: 1
}
