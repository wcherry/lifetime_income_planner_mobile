package dev.williamcherry.lifetimeincome

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import platform.zlib.MAX_WBITS
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_DEFAULT_COMPRESSION
import platform.zlib.Z_DEFAULT_STRATEGY
import platform.zlib.Z_DEFLATED
import platform.zlib.Z_FINISH
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.ZLIB_VERSION
import platform.zlib.deflate
import platform.zlib.deflateEnd
import platform.zlib.deflateInit2_
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.z_stream

@OptIn(ExperimentalForeignApi::class)
actual object Deflate {
    private const val CHUNK = 64 * 1024

    actual fun compress(data: ByteArray): ByteArray = memScoped {
        val stream = alloc<z_stream>()
        // Negative window bits: raw DEFLATE, no zlib header.
        check(deflateInit2_(stream.ptr, Z_DEFAULT_COMPRESSION, Z_DEFLATED, -MAX_WBITS, 8, Z_DEFAULT_STRATEGY,
                            ZLIB_VERSION, sizeOf<z_stream>().convert()) == Z_OK)
        try {
            run(stream, data, finishing = true) { deflate(stream.ptr, it) }
        } finally {
            deflateEnd(stream.ptr)
        }
    }

    actual fun decompress(data: ByteArray): ByteArray = memScoped {
        val stream = alloc<z_stream>()
        check(inflateInit2_(stream.ptr, -MAX_WBITS, ZLIB_VERSION, sizeOf<z_stream>().convert()) == Z_OK)
        try {
            run(stream, data, finishing = false) { inflate(stream.ptr, it) }
        } finally {
            inflateEnd(stream.ptr)
        }
    }

    private inline fun run(stream: z_stream, input: ByteArray, finishing: Boolean, step: (Int) -> Int): ByteArray {
        val out = ArrayList<ByteArray>()
        var total = 0
        val buffer = ByteArray(CHUNK)
        val source = if (input.isEmpty()) ByteArray(1) else input
        source.usePinned { inPin ->
            buffer.usePinned { outPin ->
                stream.next_in = inPin.addressOf(0).reinterpret<UByteVar>()
                stream.avail_in = input.size.convert()
                while (true) {
                    stream.next_out = outPin.addressOf(0).reinterpret<UByteVar>()
                    stream.avail_out = CHUNK.convert()
                    val status = step(if (finishing) Z_FINISH else Z_NO_FLUSH)
                    val produced = CHUNK - stream.avail_out.toInt()
                    if (produced > 0) {
                        out.add(buffer.copyOf(produced))
                        total += produced
                    }
                    if (status == Z_STREAM_END) break
                    require(status == Z_OK || (status == Z_BUF_ERROR && produced > 0)) { "damaged deflate stream" }
                    require(produced > 0 || stream.avail_in.toInt() > 0) { "truncated deflate stream" }
                }
            }
        }
        val result = ByteArray(total)
        var at = 0
        for (chunk in out) {
            chunk.copyInto(result, at)
            at += chunk.size
        }
        return result
    }
}
