package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.Serializable
import kotlin.math.abs

// The cash buffer inside the projection (Cash/CashBuffer.swift): cash pays the
// bills and is refilled once a quarter by selling other assets.

/** One projection year of the cash buffer. */
@Serializable
data class YearCashFunding(
    val operatingTarget: Double,
    val reserveTarget: Double,
    /** Sales into cash each quarter (Q4 includes next year's first quarter). */
    val quarterSales: List<Double>,
    val sales: Double,
    val interest: Double,
    /** Reserve spent because the portfolio couldn't fund the bills. */
    val reserveDrawn: Double,
    /** Surplus moved out of cash into the portfolio at year end. */
    val reinvested: Double,
    val operatingBalance: Double,
    val reserveBalance: Double,
    val reserveDeferred: Boolean,
    val quarterReserveGaps: List<Double> = listOf(0.0, 0.0, 0.0, 0.0),
    val incomeToReserve: Double = 0.0,
    val incomeToInvestments: Double = 0.0,
) {
    val incomeOutsideOperating: Double get() = incomeToReserve + incomeToInvestments
}

/** Income and ACA subsidy landing in operating cash. */
val YearProjection.incomeToOperating: Double
    get() = income + aca.subsidy - (cashFunding?.incomeOutsideOperating ?: 0.0)

/** Income and subsidy landing in cash, operating or reserve. */
val YearProjection.incomeToCash: Double
    get() = income + aca.subsidy - (cashFunding?.incomeToInvestments ?: 0.0)

internal data class CashBufferResult(
    var funding: YearCashFunding,
    val sales: Double,
    val quarterSales: List<Double>,
    val interest: Double,
    val shortfall: Double,
    val reinvested: Double,
    val end: CashBalances,
)

@Serializable
data class CashTransferLine(
    val accountId: String,
    val accountName: String,
    val designation: CashDesignation,
    val amount: Double,
    /** The cash account the money comes from; null for sale proceeds. */
    val fromAccountId: String? = null,
    val fromAccountName: String? = null,
) {
    val id: String get() = accountId + (fromAccountId?.let { "<$it" } ?: "")
}

/** Which accounts make up the buffer, and their roles. */
data class CashBuffer(val operating: List<Int>, val reserve: List<Int>) {
    val all: Set<Int> get() = (operating + reserve).toSet()
    /** With no reserve account, the reserve is held in operating. */
    val reserveInOperating: Boolean get() = reserve.isEmpty()

    sealed interface IncomeRoute {
        data object Operating : IncomeRoute
        data object Reserve : IncomeRoute
        data class ToAccount(val index: Int) : IncomeRoute
    }

    fun incomeRoute(target: String?, accounts: List<Account>): IncomeRoute {
        if (target == null) return IncomeRoute.Operating
        for (id in listOf(cashFundId(target), target)) {
            val i = accounts.indexOfFirst { it.id == id }
            if (i < 0) continue
            if (i in operating) return IncomeRoute.Operating
            if (i in reserve) return IncomeRoute.Reserve
            if (id == target && canReceiveIncomeDeposit(accounts[i])) return IncomeRoute.ToAccount(i)
        }
        return IncomeRoute.Operating
    }

    fun balances(balances: List<Double>): CashBalances =
        CashBalances(operating.map { balances[it] }.sumLeft(), reserve.map { balances[it] }.sumLeft())

    /** Transfer tasks for money into cash and between the roles (see CashBuffer.swift). */
    fun transferLines(
        accounts: List<Account>, balances: List<Double>, toOperating: Double, toReserve: Double,
        operatingToReserve: Double, minimum: Double = WITHDRAWAL_TASK_THRESHOLD,
    ): List<CashTransferLine> {
        fun role(i: Int) = if (i in reserve) CashDesignation.Reserve else CashDesignation.Operating
        fun line(to: Int, amount: Double, from: Int? = null) = CashTransferLine(
            accounts[to].id, accounts[to].name, role(to), round2(amount),
            from?.let { accounts[it].id }, from?.let { accounts[it].name })

        val lines = mutableListOf<CashTransferLine>()
        val intoOperating = toOperating + if (reserveInOperating) toReserve else 0.0
        for ((i, amount) in deposits(intoOperating, operating, accounts, balances, minimum)) lines += line(i, amount)
        if (!reserveInOperating) {
            for ((i, amount) in deposits(toReserve, reserve, accounts, balances, minimum)) lines += line(i, amount)
        }
        if (reserveInOperating || abs(operatingToReserve) <= 0.005) return lines
        val (from, to) = if (operatingToReserve > 0) operating to reserve else reserve to operating
        val amount = abs(operatingToReserve)
        val after = balances.toMutableList()
        for (l in lines) {
            val i = accounts.indexOfFirst { it.id == l.accountId }
            if (i >= 0) after[i] += l.amount
        }
        val sources = withdrawals(amount, from, accounts, after, minimum).map { it.first to it.second }.toMutableList()
        val targets = deposits(amount, to, accounts, balances, minimum).toMutableList()
        while (sources.isNotEmpty() && targets.isNotEmpty()) {
            val s = sources[0]
            val t = targets[0]
            val move = mn(s.second, t.second)
            if (move > 0.005) lines += line(t.first, move, s.first)
            sources[0] = s.first to s.second - move
            targets[0] = t.first to t.second - move
            if (sources[0].second <= 0.005) sources.removeAt(0)
            if (targets[0].second <= 0.005) targets.removeAt(0)
        }
        return lines
    }

    companion object {
        /** Smallest withdrawal or transfer worth a task (TaskList.withdrawalTaskThreshold). */
        const val WITHDRAWAL_TASK_THRESHOLD = 100.0

        fun make(accounts: List<Account>, designations: Map<String, CashDesignation>): CashBuffer? {
            val operating = mutableListOf<Int>()
            val reserve = mutableListOf<Int>()
            accounts.forEachIndexed { i, a ->
                if (!a.isSpendableCash) return@forEachIndexed
                val role = designations[a.id] ?: CashDesignation.defaultFor(a.accountType) ?: CashDesignation.Reserve
                if (role == CashDesignation.Operating) operating += i else reserve += i
            }
            if (operating.isEmpty() && reserve.isEmpty()) return null
            if (operating.isEmpty()) {
                val largest = reserve.stableSorted { x, y ->
                    val byBalance = compareDoubles(accounts[y].currentBalance, accounts[x].currentBalance)
                    if (byBalance != 0) byBalance else compareInts(x, y)
                }[0]
                operating += largest
                reserve.remove(largest)
            }
            return CashBuffer(operating, reserve)
        }

        /** A pool's interest rate: balance-weighted, or the plain average when empty. */
        fun rate(pool: List<Int>, accounts: List<Account>, balances: List<Double>): Double {
            if (pool.isEmpty()) return 0.0
            val total = pool.map { mx(balances[it], 0.0) }.sumLeft()
            if (total > 0) return pool.map { mx(balances[it], 0.0) * accounts[it].expectedRoi }.sumLeft() / total
            return pool.map { accounts[it].expectedRoi }.sumLeft() / pool.size.toDouble()
        }

        /** Spread a pool's year-end value over its accounts by starting balance. */
        fun distribute(value: Double, pool: List<Int>, start: List<Double>, balances: MutableList<Double>) {
            val first = pool.firstOrNull() ?: return
            val total = pool.map { mx(start[it], 0.0) }.sumLeft()
            for (idx in pool) {
                balances[idx] = if (total > 0) value * mx(start[idx], 0.0) / total else if (idx == first) value else 0.0
            }
        }

        /** Cash needed to bring both pools to their targets. */
        fun need(operating: Double, reserve: Double, operatingTarget: Double, reserveTarget: Double): Double =
            mx(operatingTarget + reserveTarget - operating - reserve, 0.0)

        /** Cash to move between the pools: positive into the reserve, negative into operating. */
        fun rebalance(operating: Double, reserve: Double, operatingTarget: Double, reserveTarget: Double, deferReserve: Boolean): Double {
            val operatingSpare = operating - operatingTarget
            val reserveSpare = reserve - reserveTarget
            if (operatingSpare > 0.005 && reserveSpare < -0.005 && !deferReserve) return mn(operatingSpare, -reserveSpare)
            if (operatingSpare < -0.005 && reserveSpare > 0.005) return -mn(-operatingSpare, reserveSpare)
            return 0.0
        }

        /** Step the buffer through one year (see CashBuffer.swift for the parameters). */
        internal fun simulate(
            start: CashBalances, operatingRate: Double, reserveRate: Double, outflow: Double,
            nextOutflow: Double? = null, bufferQuarters: Double, reserveTarget: Double, reserveInOperating: Boolean,
            deferReserve: Boolean, capacity: Double, reserveRebuildStep: Double = Double.POSITIVE_INFINITY,
            reserveInflow: Double = 0.0,
        ): CashBufferResult {
            val perQuarter = outflow / 4
            val reserveIncome = if (reserveInOperating) 0.0 else mx(reserveInflow, 0.0) / 4
            val reserveWanted = if (deferReserve) 0.0 else mx(reserveTarget, 0.0)
            val resTarget = if (reserveInOperating) 0.0 else mx(reserveTarget, 0.0)
            fun operatingTarget(quarterOutflow: Double): Double {
                val spend = mx(quarterOutflow, 0.0) * mx(bufferQuarters, 0.0)
                return if (reserveInOperating) spend + reserveWanted else spend
            }
            var inflow = mx(-perQuarter, 0.0)
            var opTarget = operatingTarget(perQuarter)
            var op = start.operating
            var res = start.reserve
            val quarterSales = mutableListOf(0.0, 0.0, 0.0, 0.0)
            var sold = 0.0
            var interest = 0.0
            var reserveDrawn = 0.0
            var shortfall = 0.0
            val quarterGaps = arrayOfNulls<Double>(4)

            fun fund(quarter: Int) {
                if (quarterGaps[quarter] == null) {
                    quarterGaps[quarter] = mx(mx(reserveTarget, 0.0) - if (reserveInOperating) mx(op, 0.0) else res, 0.0)
                }
                val reserveGoal = if (deferReserve) mn(res, resTarget) else mn(resTarget, res + reserveRebuildStep)
                var need = need(op + inflow, res, opTarget, reserveGoal)
                if (reserveInOperating && !deferReserve && reserveRebuildStep.isFinite()) {
                    val onHand = mx(op + inflow, 0.0)
                    val held = mn(onHand, reserveWanted)
                    val bills = mx(opTarget - reserveWanted - (onHand - held), 0.0)
                    need = mn(need, bills + mn(reserveWanted - held, reserveRebuildStep))
                }
                val sale = mn(need, mx(capacity - sold, 0.0))
                if (sale > 0) {
                    sold += sale
                    quarterSales[quarter] += sale
                    op += sale
                }
                val move = rebalance(op + inflow, res, opTarget, resTarget, deferReserve)
                val moved = if (move > 0) mn(move, mx(op, 0.0)) else move
                op -= moved
                res += moved
            }

            fund(0)
            for (quarter in 0 until 4) {
                val earned = mx(op, 0.0) * operatingRate / 400 + mx(res, 0.0) * reserveRate / 400
                op += mx(op, 0.0) * operatingRate / 400
                res += mx(res, 0.0) * reserveRate / 400
                interest += earned
                op -= perQuarter
                res += reserveIncome
                if (op < 0) {
                    val draw = mn(mx(res, 0.0), -op)
                    res -= draw
                    op += draw
                    reserveDrawn += draw
                    if (op < 0) {
                        shortfall += -op
                        op = 0.0
                    }
                }
                if (quarter == 3) {
                    val next = (nextOutflow ?: outflow) / 4
                    inflow = mx(-next, 0.0)
                    opTarget = operatingTarget(next)
                }
                fund(quarter)
            }
            var reinvested = mn(mx(op - opTarget, 0.0), mx(-perQuarter, 0.0) * 4)
            op -= reinvested
            val reserveSurplus = mn(mx(res - resTarget, 0.0), reserveIncome * 4)
            res -= reserveSurplus
            reinvested += reserveSurplus

            val funding = YearCashFunding(
                operatingTarget = round2(opTarget), reserveTarget = round2(mx(reserveTarget, 0.0)),
                quarterSales = quarterSales.map(::round2), sales = round2(sold), interest = round2(interest),
                reserveDrawn = round2(reserveDrawn), reinvested = round2(reinvested),
                operatingBalance = round2(op), reserveBalance = round2(res), reserveDeferred = deferReserve,
                quarterReserveGaps = quarterGaps.map { round2(it ?: 0.0) },
            )
            return CashBufferResult(funding, sold, quarterSales, interest, shortfall, reinvested, CashBalances(op, res))
        }

        fun deposits(amount: Double, pool: List<Int>, accounts: List<Account>, balances: List<Double>, minimum: Double): List<Pair<Int, Double>> {
            if (amount <= 0.005 || pool.isEmpty()) return emptyList()
            val open = pool.filter { accounts[it].accountType != AccountType.Cd }
            val targets = open.ifEmpty { pool }
            val total = targets.map { mx(balances[it], 0.0) }.sumLeft()
            val shares = targets.map { i ->
                i to if (total > 0) amount * mx(balances[i], 0.0) / total else amount / targets.size.toDouble()
            }
            return consolidate(shares, amount, minimum)
        }

        fun withdrawals(amount: Double, pool: List<Int>, accounts: List<Account>, balances: List<Double>, minimum: Double): List<Pair<Int, Double>> {
            if (amount <= 0.005) return emptyList()
            val open = pool.filter { accounts[it].accountType != AccountType.Cd && balances[it] > 0 }
            val cds = pool.filter { accounts[it].accountType == AccountType.Cd && balances[it] > 0 }
                .stableSorted { a, b -> compareDoubles(balances[b], balances[a]) }
            val openTotal = open.map { balances[it] }.sumLeft()
            val shares = open.map { i -> i to if (openTotal > 0) mn(amount, openTotal) * balances[i] / openTotal else 0.0 }
                .toMutableList()
            var rest = amount - mn(amount, openTotal)
            for (i in cds) {
                if (rest <= 0.005) continue
                val take = mn(rest, balances[i])
                shares += i to take
                rest -= take
            }
            return consolidate(shares, amount - rest, minimum)
        }

        fun consolidate(shares: List<Pair<Int, Double>>, amount: Double, minimum: Double): List<Pair<Int, Double>> {
            val sorted = shares.filter { it.second > 0.005 }.stableSorted { a, b ->
                val byAmount = compareDoubles(b.second, a.second)
                if (byAmount != 0) byAmount else compareInts(a.first, b.first)
            }
            if (sorted.isEmpty()) return emptyList()
            val rest = sorted.drop(1)
            val small = rest.filter { it.second < minimum }
            val kept = (listOf(sorted[0]) + rest.filter { it.second >= minimum }).toMutableList()
            kept[0] = kept[0].first to kept[0].second + small.map { it.second }.sumLeft()
            for (i in kept.indices) kept[i] = kept[i].first to round2(kept[i].second)
            kept[0] = kept[0].first to round2(kept[0].second + round2(amount) - kept.map { it.second }.sumLeft())
            return kept
        }
    }
}
