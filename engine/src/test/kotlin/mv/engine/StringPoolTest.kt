package mv.engine

import mv.engine.res.StringPool
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class StringPoolTest {
    private val sample = listOf("com.v2ray.ang", "", "سلام", "a".repeat(200), "emoji 😀")

    @Test fun utf8RoundTripIsExact() = roundTrip(true)
    @Test fun utf16RoundTripIsExact() = roundTrip(false)

    private fun roundTrip(utf8: Boolean) {
        val bytes = StringPool.create(sample, utf8).toByteArray()
        val parsed = StringPool.parse(bytes, 0)
        assertEquals(sample, (0 until parsed.size).map { parsed[it] })
        assertArrayEquals(bytes, parsed.toByteArray())
    }

    @Test fun editAndAppend() {
        for (utf8 in listOf(true, false)) {
            val p = StringPool.parse(StringPool.create(sample, utf8).toByteArray(), 0)
            p[0] = "com.example.clone.mv1"
            val idx = p.add("نسخه ۲")
            assertEquals(5, idx)
            val again = StringPool.parse(p.toByteArray(), 0)
            assertEquals("com.example.clone.mv1", again[0])
            assertEquals("سلام", again[2])
            assertEquals("نسخه ۲", again[5])
            assertEquals(6, again.size)
        }
    }

    @Test fun stylesSurviveEdits() {
        // Build a UTF-16 pool with one style by hand: strings ["<b>x</b>", "b"], span name=1 first=0 last=0.
        val plain = StringPool.create(listOf("bold", "b"), false).toByteArray()
        val parsedPlain = StringPool.parse(plain, 0)
        val stringsData = plain.copyOfRange(28 + 8, plain.size)
        val style = intArrayOf(1, 0, 3, -1, -1, -1)
        val headerSize = 28
        val stringsStart = headerSize + 4 * 2 + 4 * 1
        val stylesStart = stringsStart + stringsData.size
        val total = stylesStart + style.size * 4
        val b = java.io.ByteArrayOutputStream()
        fun w16(v: Int) { b.write(v and 0xFF); b.write((v shr 8) and 0xFF) }
        fun w32(v: Int) { w16(v and 0xFFFF); w16(v ushr 16) }
        w16(1); w16(headerSize); w32(total); w32(2); w32(1); w32(0); w32(stringsStart); w32(stylesStart)
        w32(plain.copyOfRange(28, 32).let { it[0].toInt() and 0xFF or ((it[1].toInt() and 0xFF) shl 8) })
        w32(plain.copyOfRange(32, 36).let { it[0].toInt() and 0xFF or ((it[1].toInt() and 0xFF) shl 8) })
        w32(0)
        b.write(stringsData)
        style.forEach { w32(it) }
        val withStyle = b.toByteArray()
        val p = StringPool.parse(withStyle, 0)
        assertEquals("bold", p[0]); assertEquals(parsedPlain[1], p[1])
        p[1] = "i"
        val out = p.toByteArray()
        val again = StringPool.parse(out, 0)
        assertEquals("i", again[1])
        // styles block copied verbatim at the end
        val tail = out.copyOfRange(out.size - style.size * 4, out.size)
        assertArrayEquals(withStyle.copyOfRange(withStyle.size - style.size * 4, withStyle.size), tail)
    }
}
