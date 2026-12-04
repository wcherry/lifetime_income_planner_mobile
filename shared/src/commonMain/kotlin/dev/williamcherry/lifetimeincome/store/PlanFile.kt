package dev.williamcherry.lifetimeincome.store

import dev.whyoleg.cryptography.BinarySize.Companion.bytes
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.algorithms.PBKDF2
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.random.CryptographyRandom
import dev.williamcherry.lifetimeincome.Deflate
import dev.williamcherry.lifetimeincome.nfc

/** Why a plan file couldn't be opened or saved; [message] is shown to the user. */
sealed class PlanFileError(message: String) : Exception(message) {
    object NotAPlanFile : PlanFileError("That file isn't a Lifetime Income Planner plan.")
    object NewerFormat : PlanFileError("This plan was saved by a newer version of Lifetime Income Planner.")
    object WrongPin : PlanFileError("That PIN doesn't open this plan.")
    object PinRequired : PlanFileError("This plan is protected by a PIN.")
    class PinTooShort(val minimum: Int) : PlanFileError("Use a PIN of at least $minimum characters.")
    object Corrupt : PlanFileError("The plan file is damaged and can't be read.")

    /** Saved on a Mac by a version before plan files could be opened on a phone. */
    object MacOnlyFormat : PlanFileError(
        "This plan was saved by an older version of Lifetime Income Planner for Mac. " +
            "Open it on the Mac with the latest version and save it once, then open it here.")
}

/** The key derived from a plan's PIN, kept in memory while the plan is open. Never written anywhere. */
class PlanKey internal constructor(internal val key: ByteArray, internal val salt: ByteArray, internal val iterations: Int)

/**
 * A plan file (`.lipplan`), the Mac app's PlanFile.swift. An 8-byte magic and a format byte; without a PIN
 * (format 4) the rest is the raw-DEFLATE JSON archive. With a PIN (format 3): the PBKDF2 iteration count
 * (UInt32 big-endian), a 16-byte salt, then AES-256-GCM (nonce, ciphertext, tag) of the compressed archive,
 * with the header as associated data. Formats 1 and 2 (Apple-only LZFSE) aren't readable here.
 */
object PlanFile {
    const val FILE_EXTENSION = "lipplan"
    const val MINIMUM_PIN_LENGTH = 6
    const val DEFAULT_ITERATIONS = 600_000

    private val magic = "LIPPLAN\u0000".encodeToByteArray()
    private const val FORMAT_LZFSE_PIN: Byte = 1
    private const val FORMAT_LZFSE: Byte = 2
    private const val FORMAT_DEFLATE_PIN: Byte = 3
    private const val FORMAT_DEFLATE: Byte = 4
    private const val SALT_LENGTH = 16
    private val headerLength = magic.size + 1 + 4 + SALT_LENGTH

    private val provider get() = CryptographyProvider.Default

    // Keys

    fun validate(pin: String) {
        // Swift counts characters (grapheme clusters); code points is close enough for a length floor.
        if (pin.codePointCount() < MINIMUM_PIN_LENGTH) throw PlanFileError.PinTooShort(MINIMUM_PIN_LENGTH)
    }

    /** A new key with a fresh salt, for a new PIN. Slow by design: call off the main thread. */
    fun newKey(pin: String, iterations: Int = DEFAULT_ITERATIONS): PlanKey {
        validate(pin)
        val salt = CryptographyRandom.nextBytes(SALT_LENGTH)
        return PlanKey(derive(pin, salt, iterations), salt, iterations)
    }

    /** Whether [pin] is the one [key] was derived from. */
    fun matches(pin: String, key: PlanKey): Boolean = derive(pin, key.salt, key.iterations).contentEquals(key.key)

    internal fun derive(pin: String, salt: ByteArray, iterations: Int): ByteArray =
        provider.get(PBKDF2).secretDerivation(SHA256, iterations, 32.bytes, salt)
            .deriveSecretToByteArrayBlocking(nfc(pin).encodeToByteArray())

    private fun cipher(key: ByteArray) =
        provider.get(AES.GCM).keyDecoder().decodeFromByteArrayBlocking(AES.Key.Format.RAW, key).cipher()

    // Writing

    /** The file's bytes: encrypted under [key], or without a PIN when it's null. */
    fun encode(archiveJson: ByteArray, key: PlanKey?): ByteArray {
        val compressed = Deflate.compress(archiveJson)
        if (key == null) return magic + byteArrayOf(FORMAT_DEFLATE) + compressed
        val header = header(key)
        return header + cipher(key.key).encryptBlocking(compressed, header)
    }

    private fun header(key: PlanKey): ByteArray {
        val n = key.iterations
        return magic + byteArrayOf(FORMAT_DEFLATE_PIN) +
            byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()) + key.salt
    }

    // Reading

    fun isPlanFile(data: ByteArray): Boolean =
        data.size > magic.size && data.copyOfRange(0, magic.size).contentEquals(magic)

    /** Whether opening [data] needs a PIN. Unknown formats count as protected, so decoding reports them. */
    fun needsPin(data: ByteArray): Boolean {
        if (!isPlanFile(data)) return true
        return when (data[magic.size]) {
            FORMAT_DEFLATE, FORMAT_LZFSE -> false
            else -> true
        }
    }

    /** Opens [data], decrypting with [pin] if it has one: the archive JSON and the key for saving back. */
    fun decode(data: ByteArray, pin: String?): Pair<ByteArray, PlanKey?> {
        if (!isPlanFile(data)) throw PlanFileError.NotAPlanFile
        when (val format = data[magic.size]) {
            FORMAT_DEFLATE -> return inflate(data.copyOfRange(magic.size + 1, data.size)) to null
            FORMAT_DEFLATE_PIN -> {}
            FORMAT_LZFSE, FORMAT_LZFSE_PIN -> throw PlanFileError.MacOnlyFormat
            else -> throw if (format == 0.toByte()) PlanFileError.Corrupt else PlanFileError.NewerFormat
        }
        if (data.size <= headerLength) throw PlanFileError.Corrupt
        if (pin == null) throw PlanFileError.PinRequired
        var iterations = 0L
        for (i in magic.size + 1 until magic.size + 5) iterations = (iterations shl 8) or (data[i].toLong() and 0xFF)
        if (iterations !in 1_000L..50_000_000L) throw PlanFileError.Corrupt
        val salt = data.copyOfRange(magic.size + 5, headerLength)
        val key = PlanKey(derive(pin, salt, iterations.toInt()), salt, iterations.toInt())
        val compressed = try {
            cipher(key.key).decryptBlocking(data.copyOfRange(headerLength, data.size), data.copyOfRange(0, headerLength))
        } catch (e: Exception) {
            // Authentication failure: almost always the wrong PIN.
            throw PlanFileError.WrongPin
        }
        return inflate(compressed) to key
    }

    private fun inflate(compressed: ByteArray): ByteArray = try {
        Deflate.decompress(compressed)
    } catch (e: Exception) {
        throw PlanFileError.Corrupt
    }

    private fun String.codePointCount(): Int {
        var n = 0
        var i = 0
        while (i < length) {
            i += if (this[i].isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()) 2 else 1
            n++
        }
        return n
    }
}
