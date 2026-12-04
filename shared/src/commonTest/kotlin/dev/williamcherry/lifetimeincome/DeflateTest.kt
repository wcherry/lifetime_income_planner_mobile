package dev.williamcherry.lifetimeincome

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFails

class DeflateTest {
    @Test fun roundTrips() {
        val text = buildString { repeat(20_000) { append("year $it, balance ${it * 1_234.5}\n") } }.encodeToByteArray()
        val packed = Deflate.compress(text)
        check(packed.size < text.size / 3)
        assertContentEquals(text, Deflate.decompress(packed))
        assertContentEquals(ByteArray(0), Deflate.decompress(Deflate.compress(ByteArray(0))))
    }

    @Test fun reportsDamage() {
        val packed = Deflate.compress(ByteArray(100_000) { (it % 7).toByte() })
        assertFails { Deflate.decompress(packed.copyOf(packed.size / 2)) }
    }
}
