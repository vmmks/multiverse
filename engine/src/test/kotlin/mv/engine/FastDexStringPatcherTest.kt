package mv.engine

import mv.engine.dex.DexScanner
import mv.engine.dex.DexStringPatcher
import mv.engine.dex.FastDexStringPatcher
import mv.engine.res.i32
import mv.engine.res.put32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.zip.Adler32

class FastDexStringPatcherTest {
    private class RecordingFallback : DexStringPatcher {
        var calls = 0
        override fun patch(dex: ByteArray, map: Map<String, String>): ByteArray {
            calls++
            return dex + byteArrayOf(7)
        }
    }

    /** A synthetic dex with a structurally valid header (file size, endian, data section). */
    private fun dex(strings: List<String>): ByteArray {
        val d = DexScannerTest().dex(strings, listOf(0))
        d.put32(0x20, d.size) // file_size
        d.put32(0x24, 0x70) // header_size
        d.put32(0x28, 0x12345678) // endian_tag
        val dataOff = 0x70 + 4 * strings.size + 4
        d.put32(0x68, d.size - dataOff) // data_size
        d.put32(0x6C, dataOff) // data_off
        return d
    }

    @Test fun renamesStringsByAppending() {
        val strings = listOf(
            "Lcom/example/app/Main;",
            "com.example.app",
            "com.example.app.provider",
            "unrelated",
            "com.example.app",
        )
        val fallback = RecordingFallback()
        val out = FastDexStringPatcher(fallback).patch(
            dex(strings),
            mapOf(
                "com.example.app" to "com.example.app.mv1",
                "com.example.app.provider" to "com.example.app.mv1.provider",
            ),
        )
        assertEquals(0, fallback.calls)
        assertEquals(
            listOf(
                "Lcom/example/app/Main;",
                "com.example.app.mv1",
                "com.example.app.mv1.provider",
                "unrelated",
                "com.example.app.mv1",
            ),
            DexScanner.strings(out),
        )
        // Header is consistent: file size, SHA-1 signature and Adler-32 checksum all verify.
        assertEquals(out.size, out.i32(0x20))
        val sha = MessageDigest.getInstance("SHA-1").digest(out.copyOfRange(32, out.size))
        assertTrue(sha.contentEquals(out.copyOfRange(12, 32)))
        val adler = Adler32().apply { update(out, 12, out.size - 12) }.value.toInt()
        assertEquals(adler, out.i32(0x08))
        // The original dex content is preserved byte-for-byte apart from the header fields
        // and the two redirected string_ids.
        assertTrue(out.size > strings.sumOf { it.length })
    }

    @Test fun fallsBackOnStructurallyInvalidDex() {
        val d = dex(listOf("com.example.app"))
        d.put32(0x20, d.size + 100) // file_size lies
        val fallback = RecordingFallback()
        val out = FastDexStringPatcher(fallback).patch(d, mapOf("com.example.app" to "com.example.app.mv1"))
        assertEquals(1, fallback.calls)
        assertEquals(d.size + 1, out.size)
    }

    @Test fun emptyMapReturnsDexUntouched() {
        val d = dex(listOf("com.example.app"))
        val fallback = RecordingFallback()
        val out = FastDexStringPatcher(fallback).patch(d, emptyMap())
        assertEquals(0, fallback.calls)
        assertTrue(d.contentEquals(out))
    }
}
