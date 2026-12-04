package dev.williamcherry.lifetimeincome

/** Raw DEFLATE (RFC 1951), the compression of portable plan files. */
expect object Deflate {
    fun compress(data: ByteArray): ByteArray
    fun decompress(data: ByteArray): ByteArray
}

/** Unicode canonical composition (NFC), as Swift's `precomposedStringWithCanonicalMapping`. */
expect fun nfc(text: String): String

/** Seconds since 1970-01-01 UTC. */
expect fun epochSeconds(): Double

/** Today's date in the device's time zone: (year, month, day). */
expect fun todayParts(): Triple<Int, Int, Int>
