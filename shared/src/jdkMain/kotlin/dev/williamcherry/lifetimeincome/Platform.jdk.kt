package dev.williamcherry.lifetimeincome

import java.text.Normalizer
import java.time.LocalDate

actual fun nfc(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

actual fun epochSeconds(): Double = System.currentTimeMillis() / 1000.0

actual fun todayParts(): Triple<Int, Int, Int> = LocalDate.now().let { Triple(it.year, it.monthValue, it.dayOfMonth) }
