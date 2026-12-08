package mv.engine

import mv.engine.sign.KeyBackup
import mv.engine.sign.SigningKey
import mv.engine.sign.V1Signer
import mv.engine.sign.V2Signer
import mv.engine.zip.ZipReader
import mv.engine.zip.ZipWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.Signature
import java.util.zip.ZipFile

class SignTest {
    companion object {
        val key: SigningKey by lazy { SigningKey.generate() }
    }

    private fun tmp(name: String) = File.createTempFile("mvtest", name).apply { deleteOnExit() }

    @Test fun certificateIsSelfSignedSha256() {
        val c = key.certificate
        c.verify(c.publicKey)
        c.checkValidity()
        assertEquals("SHA256withRSA", c.sigAlgName)
        assertTrue(c.subjectX500Principal.name.contains("Multiverse"))
    }

    @Test fun backupRoundTripAndWrongPassword() {
        val data = KeyBackup.export(key, "pass۱۲".toCharArray())
        val back = KeyBackup.import(data, "pass۱۲".toCharArray())
        assertArrayEquals(key.pkcs8, back.pkcs8)
        assertArrayEquals(key.certificateDer, back.certificateDer)
        try {
            KeyBackup.import(data, "nope".toCharArray()); fail()
        } catch (e: KeyBackup.WrongPasswordException) { /* expected */ }
    }

    private val longName = "assets/" + "پوشه/".repeat(12) + "file.txt"

    private fun buildSigned(): File {
        // source zip with a deflated entry to copy raw
        val src = tmp(".zip")
        java.util.zip.ZipOutputStream(src.outputStream()).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("assets/copied.txt")); z.write("copied ".repeat(100).toByteArray()); z.closeEntry()
        }
        val unsigned = tmp(".apk")
        val digests = ArrayList<Pair<String, ByteArray>>()
        fun d(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
        val w = ZipWriter(unsigned)
        val dex = ByteArray(5000) { (it % 7).toByte() }
        w.addDeflated("classes.dex", dex); digests.add("classes.dex" to d(dex))
        val arsc = ByteArray(301) { 1 }
        w.addStored("resources.arsc", arsc); digests.add("resources.arsc" to d(arsc))
        val so = ByteArray(1000) { 2 }
        w.addStored("lib/arm64-v8a/libx.so", so); digests.add("lib/arm64-v8a/libx.so" to d(so))
        val txt = "سلام".toByteArray()
        w.addDeflated(longName, txt); digests.add(longName to d(txt))
        ZipReader(src).use { r ->
            val e = r.entries.single()
            w.addRaw(r, e); digests.add(e.name to d(r.read(e)))
        }
        for ((n, b) in V1Signer.sign(digests, key, alsoV2 = true)) w.addDeflated(n, b)
        val written = w.finish()
        w.close()
        val out = tmp(".apk")
        V2Signer.sign(unsigned, written.cdOffset, written.cdSize, out, key)
        return out
    }

    @Test fun zipContentsAndAlignment() {
        val apk = buildSigned()
        ZipFile(apk).use { z ->
            assertEquals(1000, z.getInputStream(z.getEntry("lib/arm64-v8a/libx.so")).readBytes().size)
            assertEquals("copied ".repeat(100), String(z.getInputStream(z.getEntry("assets/copied.txt")).readBytes()))
            assertEquals("سلام", String(z.getInputStream(z.getEntry(longName)).readBytes()))
        }
        ZipReader(apk).use { r ->
            assertEquals(0L, r.dataOffset(r.find("resources.arsc")!!) % 4)
            assertEquals(0L, r.dataOffset(r.find("lib/arm64-v8a/libx.so")!!) % 16384)
        }
    }

    @Test fun jarsignerAcceptsV1() {
        val apk = buildSigned()
        val p = ProcessBuilder("jarsigner", "-verify", "-strict", apk.absolutePath).redirectErrorStream(true).start()
        val outText = p.inputStream.bufferedReader().readText()
        p.waitFor()
        assertTrue(outText, outText.contains("jar verified"))
    }

    @Test fun v2BlockVerifies() {
        val apk = buildSigned()
        val all = apk.readBytes()
        val bb = ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN)
        val eocd = all.size - 22
        val cdOffset = bb.getInt(eocd + 16)
        val cdSize = bb.getInt(eocd + 12)
        assertEquals("APK Sig Block 42", String(all, cdOffset - 16, 16))
        val blockSize = bb.getLong(cdOffset - 24)
        val blockStart = (cdOffset - blockSize - 8).toInt()
        assertEquals(blockSize, bb.getLong(blockStart))
        var p = blockStart + 8
        val pairLen = bb.getLong(p).toInt(); p += 8
        assertEquals(0x7109871a, bb.getInt(p)); p += 4
        // value: lp(lp(signer))
        p += 4; p += 4
        val sdLen = bb.getInt(p); p += 4
        val signedData = all.copyOfRange(p, p + sdLen); p += sdLen
        val sigsLen = bb.getInt(p); p += 4
        val sigBlock = ByteBuffer.wrap(all, p, sigsLen).order(ByteOrder.LITTLE_ENDIAN)
        sigBlock.getInt(); assertEquals(0x0103, sigBlock.getInt())
        val sig = ByteArray(sigBlock.getInt()).also { sigBlock.get(it) }
        assertTrue(Signature.getInstance("SHA256withRSA").run { initVerify(key.certificate.publicKey); update(signedData); verify(sig) })
        assertTrue(pairLen > 0)
        // recompute digest
        val sd = ByteBuffer.wrap(signedData).order(ByteOrder.LITTLE_ENDIAN)
        sd.getInt(); sd.getInt(); assertEquals(0x0103, sd.getInt())
        val digest = ByteArray(sd.getInt()).also { sd.get(it) }
        val sections = listOf(
            all.copyOfRange(0, blockStart),
            all.copyOfRange(cdOffset, cdOffset + cdSize),
            all.copyOfRange(cdOffset + cdSize, all.size).also { e ->
                e[16] = blockStart.toByte(); e[17] = (blockStart shr 8).toByte(); e[18] = (blockStart shr 16).toByte(); e[19] = (blockStart shr 24).toByte()
            },
        )
        val chunks = java.io.ByteArrayOutputStream(); var count = 0
        for (s in sections) {
            var q = 0
            while (q < s.size) {
                val n = minOf(1 shl 20, s.size - q)
                val md = MessageDigest.getInstance("SHA-256")
                md.update(0xa5.toByte()); md.update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()); md.update(s, q, n)
                chunks.write(md.digest()); count++; q += n
            }
        }
        val md = MessageDigest.getInstance("SHA-256")
        md.update(0x5a.toByte()); md.update(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(count).array()); md.update(chunks.toByteArray())
        assertArrayEquals(md.digest(), digest)
        RandomAccessFile(apk, "r").close()
    }
}
