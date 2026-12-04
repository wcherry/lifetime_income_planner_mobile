package dev.williamcherry.lifetimeincome.engine

// Age-based regulatory facts and timeline milestones (Projection/Milestones.swift).

object Regulations {
    /** Social Security full retirement age in months, by birth year. */
    fun fullRetirementAgeMonths(birthYear: Int): Int = when {
        birthYear <= 1954 -> 66 * 12
        birthYear == 1955 -> 66 * 12 + 2
        birthYear == 1956 -> 66 * 12 + 4
        birthYear == 1957 -> 66 * 12 + 6
        birthYear == 1958 -> 66 * 12 + 8
        birthYear == 1959 -> 66 * 12 + 10
        else -> 67 * 12
    }

    /** Age RMDs must begin (SECURE 2.0). */
    fun rmdAge(birthYear: Int): Int = when {
        birthYear <= 1950 -> 72
        birthYear <= 1959 -> 73
        else -> 75
    }

    private val rmdTable = doubleArrayOf(
        27.4, 26.5, 25.5, 24.6, 23.7, 22.9, 22.0, 21.1, 20.2, 19.4,
        18.5, 17.7, 16.8, 16.0, 15.2, 14.4, 13.7, 12.9, 12.2, 11.5,
        10.8, 10.1, 9.5, 8.9, 8.4, 7.8, 7.3, 6.8, 6.4, 6.0,
        5.6, 5.2, 4.9, 4.6, 4.3, 4.1, 3.9, 3.7, 3.5, 3.4,
        3.3, 3.1, 3.0, 2.9, 2.8, 2.7, 2.5, 2.3, 2.0,
    )

    /** IRS Uniform Lifetime Table divisor; null below 72, the last divisor past the end. */
    fun rmdDivisor(age: Int): Double? = if (age < 72) null else rmdTable[minOf(age - 72, rmdTable.size - 1)]

    fun milestoneYear(dob: CalendarDate, months: Int): Int = dob.addingMonths(months).year

    /** Months to age 59½. */
    const val PENALTY_FREE_AGE_MONTHS = 59 * 12 + 6
}

object Milestones {
    fun person(dob: CalendarDate, who: String): List<Pair<Int, Milestone>> {
        val by = dob.year
        val out = mutableListOf<Pair<Int, Milestone>>()
        out += Regulations.milestoneYear(dob, Regulations.PENALTY_FREE_AGE_MONTHS) to Milestone(
            "Penalty-free withdrawals", "Penalty-free IRA and 401(k) withdrawals for $who (age 59½).", 59, false)
        out += (by + 62) to Milestone(
            "Social Security eligibility", "Earliest Social Security for $who (age 62, reduced benefit).", 62, false)
        out += Regulations.milestoneYear(dob, 64 * 12 + 9) to Milestone(
            "Medicare enrollment window opens",
            "The Medicare Initial Enrollment Period begins for $who — 3 months before turning 65.", 64, true)
        out += (by + 65) to Milestone(
            "Medicare eligibility", "Medicare eligibility begins for $who (age 65).", 65, false)
        out += Regulations.milestoneYear(dob, 65 * 12 + 3) to Milestone(
            "Medicare enrollment window closes",
            "The Medicare Initial Enrollment Period ends for $who — enrolling after this " +
                "without other creditable coverage risks a lifetime Part B late-enrollment penalty.",
            65, true)
        val fraMonths = Regulations.fullRetirementAgeMonths(by)
        val years = fraMonths / 12
        val remainder = fraMonths % 12
        val fra = if (remainder == 0) "$years" else "$years yrs $remainder mos"
        out += Regulations.milestoneYear(dob, fraMonths) to Milestone(
            "Full retirement age", "Full Social Security retirement age for $who ($fra).", years, false)
        out += (by + 70) to Milestone(
            "Maximum Social Security", "Delayed retirement credits stop growing for $who (age 70).", 70, false)
        val rmdAge = Regulations.rmdAge(by)
        out += (by + rmdAge) to Milestone(
            "RMDs begin", "Required minimum distributions must begin for $who (age $rmdAge).", rmdAge, true)
        return out
    }

    /** Per-year milestones within the horizon: the primary's, the spouse's, then retirement. */
    fun build(profile: Profile, startYear: Int, endYear: Int): MutableMap<Int, MutableList<Milestone>> {
        val all = person(profile.dateOfBirth, "you").toMutableList()
        profile.spouseDateOfBirth?.let { all += person(it, "your spouse") }
        all += profile.retirementDate.year to Milestone(
            "Planned retirement", "Your planned retirement date.",
            profile.retirementDate.year - profile.dateOfBirth.year, false)
        val map = mutableMapOf<Int, MutableList<Milestone>>()
        for ((year, m) in all) if (year in startYear..endYear) map.getOrPut(year) { mutableListOf() }.add(m)
        return map
    }
}

object Schedules {
    /** The year's tax as four 1040-ES installments; the last absorbs rounding. */
    fun estimatedTaxes(taxYear: Int, totalTax: Double): EstimatedTaxes {
        val total = round2(mx(totalTax, 0.0))
        val quarterly = round2(total / 4)
        val schedule = listOf(
            Triple("Q1", "Jan – Mar", "$taxYear-04-15"),
            Triple("Q2", "Apr – May", "$taxYear-06-15"),
            Triple("Q3", "Jun – Aug", "$taxYear-09-15"),
            Triple("Q4", "Sep – Dec", "${taxYear + 1}-01-15"),
        )
        val payments = schedule.mapIndexed { i, e ->
            EstimatedTaxPayment("$taxYear ${e.first}", e.second, e.third,
                                if (i == 3) round2(total - quarterly * 3) else quarterly)
        }
        return EstimatedTaxes(
            taxYear, total,
            "Four equal installments of your projected $taxYear tax, due on the IRS estimated-tax dates.",
            payments,
        )
    }

    /** The first year's totals split across four quarters; withdrawals follow [saleShares] when given. */
    fun quarterly(
        year: Int, income: Double, spending: Double, tax: Double, withdrawals: List<QuarterWithdrawal>,
        saleShares: List<Double>? = null,
    ): List<QuarterProjection> {
        val shareTotal = saleShares?.sumLeft() ?: 0.0
        return (1..4).map { q ->
            val share = if (shareTotal > 0) saleShares!![q - 1] / shareTotal else 0.25
            val qw = withdrawals.map { it.copy(amount = round2(it.amount * share)) }
            QuarterProjection(
                label = "$year Q$q", year = year, quarter = q,
                income = round2(income / 4), spending = round2(spending / 4), estimatedTax = round2(tax / 4),
                totalWithdrawal = round2(qw.map { it.amount }.sumLeft()), withdrawals = qw,
            )
        }
    }
}
