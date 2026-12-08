package mv.engine

import mv.engine.dex.DexScanner
import mv.engine.res.ByteBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DexScannerTest {
    private fun mutf8(s: String): ByteArray {
        val b = ByteBuilder()
        var n = s.length
        do { var x = n and 0x7F; n = n ushr 7; if (n != 0) x = x or 0x80; b.u8(x) } while (n != 0)
        for (c in s) {
            val v = c.code
            when {
                v in 1..0x7F -> b.u8(v)
                v <= 0x7FF -> { b.u8(0xC0 or (v shr 6)); b.u8(0x80 or (v and 0x3F)) }
                else -> { b.u8(0xE0 or (v shr 12)); b.u8(0x80 or ((v shr 6) and 0x3F)); b.u8(0x80 or (v and 0x3F)) }
            }
        }
        b.u8(0)
        return b.toByteArray()
    }

    private fun dex(strings: List<String>, typeIdx: List<Int>): ByteArray {
        val header = 0x70
        val stringIdsOff = header
        val typeIdsOff = stringIdsOff + 4 * strings.size
        var dataOff = typeIdsOff + 4 * typeIdx.size
        val b = ByteBuilder()
        b.bytes("dex\n035\u0000".toByteArray())
        b.zeros(header - 8)
        b.set32(0x38, strings.size); b.set32(0x3C, stringIdsOff)
        b.set32(0x40, typeIdx.size); b.set32(0x44, typeIdsOff)
        val data = ByteBuilder()
        val offs = strings.map { s -> val o = dataOff + data.size; data.bytes(mutf8(s)); o }
        offs.forEach { b.u32(it) }
        typeIdx.forEach { b.u32(it) }
        b.bytes(data.toByteArray())
        return b.toByteArray()
    }

    @Test fun readsStringsAndClassNames() {
        val strings = listOf("Lcom/v2ray/ang/ui/Main\$Inner;", "Lcom/v2ray/ang/ui/Main;", "V", "com.v2ray.ang", "سلام ☃ \u0000x")
        val d = dex(strings, listOf(0, 1, 2))
        assertTrue(DexScanner.isDex(d))
        assertEquals(35, DexScanner.version(d))
        assertEquals(strings, DexScanner.strings(d))
        assertEquals(setOf("com.v2ray.ang.ui.Main\$Inner", "com.v2ray.ang.ui.Main"), DexScanner.classNames(d))
    }
}
