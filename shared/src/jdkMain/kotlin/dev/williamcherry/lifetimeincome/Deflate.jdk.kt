package dev.williamcherry.lifetimeincome

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

actual object Deflate {
    actual fun compress(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArrayOutputStream(data.size / 4 + 64)
            val buffer = ByteArray(64 * 1024)
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    actual fun decompress(data: ByteArray): ByteArray {
        val inflater = Inflater(true)
        try {
            // Raw mode needs one dummy byte after the stream (see Inflater's docs).
            inflater.setInput(data + 0)
            val out = ByteArrayOutputStream(data.size * 4)
            val buffer = ByteArray(64 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
                    throw DataFormatException("truncated deflate stream")
                }
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        } catch (e: DataFormatException) {
            throw IllegalArgumentException("damaged deflate stream", e)
        } finally {
            inflater.end()
        }
    }
}
