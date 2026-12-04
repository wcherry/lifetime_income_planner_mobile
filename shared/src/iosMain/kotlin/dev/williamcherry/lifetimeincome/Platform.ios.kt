package dev.williamcherry.lifetimeincome

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitDay
import platform.Foundation.NSCalendarUnitMonth
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.NSString
import platform.Foundation.precomposedStringWithCanonicalMapping
import platform.Foundation.timeIntervalSince1970

@Suppress("CAST_NEVER_SUCCEEDS")
actual fun nfc(text: String): String = (text as NSString).precomposedStringWithCanonicalMapping

actual fun epochSeconds(): Double = NSDate().timeIntervalSince1970

actual fun todayParts(): Triple<Int, Int, Int> {
    val c = NSCalendar.currentCalendar.components(NSCalendarUnitYear or NSCalendarUnitMonth or NSCalendarUnitDay, NSDate())
    return Triple(c.year.toInt(), c.month.toInt(), c.day.toInt())
}
