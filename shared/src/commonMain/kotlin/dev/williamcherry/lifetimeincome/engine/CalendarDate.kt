package dev.williamcherry.lifetimeincome.engine

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlin.math.floor

/** A timezone-free calendar date, encoded as `YYYY-MM-DD`. */
@Serializable(with = CalendarDateSerializer::class)
data class CalendarDate(val year: Int, val month: Int, val day: Int) : Comparable<CalendarDate> {
    init {
        require(month in 1..12) { "month out of range: $month" }
        require(day in 1..daysInMonth(year, month)) { "day out of range: $year-$month-$day" }
    }

    override fun toString(): String =
        "${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"

    /** US-style `MM/DD/YYYY`, the format [parseUserInput] reads back. */
    val entryText: String
        get() = "${month.toString().padStart(2, '0')}/${day.toString().padStart(2, '0')}/${year.toString().padStart(4, '0')}"

    /** Shift by whole months; the day is clamped to the target month's length. */
    fun addingMonths(months: Int): CalendarDate {
        val zeroBased = year * 12 + (month - 1) + months
        val y = floor(zeroBased.toDouble() / 12).toInt()
        val m = zeroBased - y * 12 + 1
        return CalendarDate(y, m, minOf(day, daysInMonth(y, m)))
    }

    override fun compareTo(other: CalendarDate): Int =
        compareValuesBy(this, other, { it.year }, { it.month }, { it.day })

    companion object {
        fun isLeapYear(year: Int): Boolean = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

        fun daysInMonth(year: Int, month: Int): Int = when (month) {
            2 -> if (isLeapYear(year)) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }

        /** Parse `YYYY-MM-DD`; null for anything malformed or out of range. */
        fun parseIso(text: String): CalendarDate? {
            val parts = text.split("-")
            if (parts.size != 3) return null
            val y = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            val d = parts[2].toIntOrNull() ?: return null
            if (m !in 1..12 || d !in 1..daysInMonth(y, m)) return null
            return CalendarDate(y, m, d)
        }

        /**
         * Parse a date as a person types it: US month/day/year (`1/1/1969`, `01-01-1969`) or ISO.
         * Two-digit years, when allowed, mean the latest such year at most ten years after [referenceYear].
         */
        fun parseUserInput(input: String, allowTwoDigitYear: Boolean = false, referenceYear: Int = 2026): CalendarDate? {
            val text = input.trim()
            if (text.length == 10) parseIso(text)?.let { return it }
            val parts = text.split('/', '-', '.').filter { it.isNotEmpty() }
            if (parts.size != 3 || parts.any { p -> !p.all { it.isDigit() } }) return null
            val m = parts[0].toIntOrNull() ?: return null
            val d = parts[1].toIntOrNull() ?: return null
            var y = parts[2].toIntOrNull() ?: return null
            when {
                parts[2].length == 4 -> {}
                parts[2].length == 2 && allowTwoDigitYear -> {
                    y += (referenceYear + 10) / 100 * 100
                    if (y > referenceYear + 10) y -= 100
                }
                else -> return null
            }
            if (m !in 1..12 || d !in 1..daysInMonth(y, m)) return null
            return CalendarDate(y, m, d)
        }
    }
}

object CalendarDateSerializer : KSerializer<CalendarDate> {
    override val descriptor = PrimitiveSerialDescriptor("CalendarDate", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: CalendarDate) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): CalendarDate {
        val text = decoder.decodeString()
        return CalendarDate.parseIso(text) ?: throw SerializationException("Expected a YYYY-MM-DD date, got $text")
    }
}
