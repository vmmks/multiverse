package mv.engine

import mv.engine.AxmlBuilder.Companion.find
import mv.engine.AxmlBuilder.Companion.int
import mv.engine.AxmlBuilder.Companion.ref
import mv.engine.AxmlBuilder.Companion.str
import mv.engine.AxmlBuilder.Companion.value
import mv.engine.dex.DexStringPatcher
import mv.engine.res.AxmlDocument
import mv.engine.res.StringPool
import mv.engine.res.u16
import mv.engine.sign.SigningKey
import mv.engine.zip.ZipReader
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CloneEngineTest {
    private class FakeDex : DexStringPatcher {
        val maps = ArrayList<Map<String, String>>()
        override fun patch(dex: ByteArray, map: Map<String, String>): ByteArray { maps.add(map); return dex + byteArrayOf(9) }
    }

    private fun manifest() = AxmlBuilder()
        .start("manifest", "package" to str("com.v2ray.ang"))
        .start("uses-sdk", "minSdkVersion" to int(21)).end("uses-sdk")
        .start("application", "label" to ref(0x7f0e0001), "icon" to ref(0x7f0c0001))
        .start("activity", "name" to str(".ui.Main")).end("activity")
        .end("application").end("manifest").build()

    private fun apk(dir: File, name: String, entries: List<Pair<String, ByteArray>>, stored: Set<String> = emptySet()): File {
        val f = File(dir, name)
        ZipOutputStream(f.outputStream()).use { z ->
            for ((n, b) in entries) {
                val e = ZipEntry(n)
                if (n in stored) {
                    e.method = ZipEntry.STORED; e.size = b.size.toLong(); e.compressedSize = b.size.toLong()
                    e.crc = java.util.zip.CRC32().apply { update(b) }.value
                }
                z.putNextEntry(e); z.write(b); z.closeEntry()
            }
        }
        return f
    }

    @Test fun clonesBaseAndSplit() {
        val dir = createTempDir("mvclone")
        val dex = DexScannerTest().dex(listOf("Lcom/v2ray/ang/ui/Main;", "com.v2ray.ang", "com.v2ray.ang.action.service", "com.v2ray.ang.ui.Main"), listOf(0))
        val resXml = AxmlBuilder().start("paths").start("x", "name" to str("com.v2ray.ang.action.service")).end("x").end("paths").build()
        val base = apk(
            dir, "base.apk",
            listOf(
                "AndroidManifest.xml" to manifest(),
                "classes.dex" to dex,
                "resources.arsc" to ArscPatcherTest().build("dense"),
                "res/xml/paths.xml" to resXml,
                "res/raw/plain.xml" to "<a>com.v2ray.ang</a>".toByteArray(),
                "META-INF/OLD.RSA" to byteArrayOf(1),
                "META-INF/services/x.y" to "z".toByteArray(),
                "lib/arm64-v8a/libgo.so" to ByteArray(3000) { 7 },
            ),
            stored = setOf("resources.arsc", "lib/arm64-v8a/libgo.so"),
        )
        val split = apk(
            dir, "split_config.xxhdpi.apk",
            listOf(
                "AndroidManifest.xml" to AxmlBuilder().start("manifest", "package" to str("com.v2ray.ang"), "split" to str("config.xxhdpi")).end("manifest").build(),
                "resources.arsc" to ArscPatcherTest().build("sparse"),
            ),
            stored = setOf("resources.arsc"),
        )
        val fake = FakeDex()
        val png = byteArrayOf(-119, 80, 78, 71, 1, 2, 3)
        val out = File(dir, "out")
        val res = CloneEngine(fake).clone(CloneRequest(listOf(base, split), "com.v2ray.ang.mv2", "نسخه ۲", png, out), SigningKey.generate())
        assertEquals("com.v2ray.ang", res.oldPackage)
        assertEquals(listOf("base.apk", "split_config.xxhdpi.apk"), res.outputApks.map { it.name })
        assertEquals(listOf(mapOf("com.v2ray.ang" to "com.v2ray.ang.mv2", "com.v2ray.ang.action.service" to "com.v2ray.ang.mv2.action.service")), fake.maps)
        assertFalse(out.listFiles()!!.any { it.name.endsWith(".unsigned") })

        ZipReader(res.outputApks[0]).use { r ->
            val doc = AxmlDocument.parse(r.read(r.find("AndroidManifest.xml")!!))
            assertEquals("com.v2ray.ang.mv2", value(doc, find(doc, "manifest"), "package"))
            assertEquals("نسخه ۲", value(doc, find(doc, "application"), "label"))
            assertEquals("com.v2ray.ang.ui.Main", value(doc, find(doc, "activity"), "name"))
            assertArrayEquals(png, r.read(r.find("res/mv/ic0.png")!!))
            assertArrayEquals(png, r.read(r.find("res/mv/ic1.png")!!))
            val arsc = r.read(r.find("resources.arsc")!!)
            assertEquals("res/mv/ic0.png", StringPool.parse(arsc, arsc.u16(2))[0])
            val xml = AxmlDocument.parse(r.read(r.find("res/xml/paths.xml")!!))
            assertTrue((0 until xml.pool.size).any { xml.pool[it] == "com.v2ray.ang.mv2.action.service" })
            assertEquals("<a>com.v2ray.ang</a>", String(r.read(r.find("res/raw/plain.xml")!!)))
            assertNull(r.find("META-INF/OLD.RSA"))
            assertNotNull(r.find("META-INF/services/x.y"))
            assertNotNull(r.find("META-INF/CERT.RSA"))
            assertEquals(dex.size + 1, r.find("classes.dex")!!.size.toInt())
            assertEquals(0L, r.dataOffset(r.find("lib/arm64-v8a/libgo.so")!!) % 16384)
        }
        ZipReader(res.outputApks[1]).use { r ->
            val doc = AxmlDocument.parse(r.read(r.find("AndroidManifest.xml")!!))
            assertEquals("com.v2ray.ang.mv2", value(doc, find(doc, "manifest"), "package"))
            assertNotNull(r.find("res/mv/ic0.png"))
        }
        for (f in res.outputApks) {
            val p = ProcessBuilder("jarsigner", "-verify", "-strict", f.absolutePath).redirectErrorStream(true).start()
            val t = p.inputStream.bufferedReader().readText(); p.waitFor()
            assertTrue(t, t.contains("jar verified"))
        }
    }

    @Test(expected = CloneException::class) fun rejectsSamePackage() {
        val dir = createTempDir("mvclone")
        val base = apk(dir, "b.apk", listOf("AndroidManifest.xml" to manifest()))
        CloneEngine(FakeDex()).clone(CloneRequest(listOf(base), "com.v2ray.ang", null, null, File(dir, "o")), SignTest.key)
    }
}
