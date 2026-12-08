package mv.engine.sign

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.security.Signature

/** Standard Base64 (java.util.Base64 is missing before API 26). */
object B64 {
    private const val A = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    fun encode(b: ByteArray): String {
        val sb = StringBuilder((b.size + 2) / 3 * 4)
        var i = 0
        while (i + 2 < b.size) {
            val n = ((b[i].toInt() and 0xFF) shl 16) or ((b[i + 1].toInt() and 0xFF) shl 8) or (b[i + 2].toInt() and 0xFF)
            sb.append(A[n shr 18]).append(A[(n shr 12) and 63]).append(A[(n shr 6) and 63]).append(A[n and 63])
            i += 3
        }
        val rest = b.size - i
        if (rest == 1) {
            val n = (b[i].toInt() and 0xFF) shl 16
            sb.append(A[n shr 18]).append(A[(n shr 12) and 63]).append("==")
        } else if (rest == 2) {
            val n = ((b[i].toInt() and 0xFF) shl 16) or ((b[i + 1].toInt() and 0xFF) shl 8)
            sb.append(A[n shr 18]).append(A[(n shr 12) and 63]).append(A[(n shr 6) and 63]).append('=')
        }
        return sb.toString()
    }
}

internal fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

private fun rsaSign(key: SigningKey, data: ByteArray): ByteArray =
    Signature.getInstance("SHA256withRSA").run {
        initSign(key.privateKey)
        update(data)
        sign()
    }

/** JAR (v1) signature: MANIFEST.MF, CERT.SF and CERT.RSA (PKCS#7, SHA-256 with RSA). */
object V1Signer {
    const val MANIFEST = "META-INF/MANIFEST.MF"
    const val SF = "META-INF/CERT.SF"
    const val RSA = "META-INF/CERT.RSA"

    private val SIGNATURE_FILE = Regex("^META-INF/[^/]+\\.(SF|RSA|DSA|EC)$", RegexOption.IGNORE_CASE)

    /** Files a re-signed APK must not carry over from the original. */
    fun isSignatureFile(name: String): Boolean =
        name.equals(MANIFEST, ignoreCase = true) || SIGNATURE_FILE.matches(name) || name == "stamp-cert-sha256"

    /** @param digests entry name → SHA-256 of its uncompressed data, in zip order. */
    fun sign(digests: List<Pair<String, ByteArray>>, key: SigningKey, alsoV2: Boolean): List<Pair<String, ByteArray>> {
        val mf = ByteArrayOutputStream()
        mf.write(ascii("Manifest-Version: 1.0\r\nCreated-By: 1.0 (Multiverse)\r\n\r\n"))
        val sections = ArrayList<Pair<String, ByteArray>>()
        for ((name, digest) in digests) {
            val s = ByteArrayOutputStream()
            s.write(wrap("Name: $name"))
            s.write(ascii("SHA-256-Digest: ${B64.encode(digest)}\r\n\r\n"))
            val sb = s.toByteArray()
            sections.add(name to sb)
            mf.write(sb)
        }
        val mfBytes = mf.toByteArray()
        val sf = ByteArrayOutputStream()
        sf.write(ascii("Signature-Version: 1.0\r\nCreated-By: 1.0 (Multiverse)\r\n"))
        sf.write(ascii("SHA-256-Digest-Manifest: ${B64.encode(sha256(mfBytes))}\r\n"))
        if (alsoV2) sf.write(ascii("X-Android-APK-Signed: 2\r\n"))
        sf.write(ascii("\r\n"))
        for ((name, s) in sections) {
            sf.write(wrap("Name: $name"))
            sf.write(ascii("SHA-256-Digest: ${B64.encode(sha256(s))}\r\n\r\n"))
        }
        val sfBytes = sf.toByteArray()
        return listOf(MANIFEST to mfBytes, SF to sfBytes, RSA to pkcs7(key, sfBytes))
    }

    private fun ascii(s: String) = s.toByteArray(Charsets.UTF_8)

    /** Manifest lines are at most 72 bytes; continuation lines start with a space. */
    private fun wrap(line: String): ByteArray {
        val b = line.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        val crlf = byteArrayOf(13, 10)
        if (b.size <= 72) {
            out.write(b); out.write(crlf)
            return out.toByteArray()
        }
        out.write(b, 0, 72)
        out.write(crlf)
        var p = 72
        while (p < b.size) {
            val n = minOf(71, b.size - p)
            out.write(' '.code)
            out.write(b, p, n)
            out.write(crlf)
            p += n
        }
        return out.toByteArray()
    }

    private fun pkcs7(key: SigningKey, sf: ByteArray): ByteArray {
        val cert = key.certificate
        val sha = Der.seq(Der.oid(Der.OID_SHA256), Der.nul())
        val signerInfo = Der.seq(
            Der.int(1),
            Der.seq(cert.issuerX500Principal.encoded, Der.int(cert.serialNumber)),
            sha,
            Der.seq(Der.oid(Der.OID_RSA), Der.nul()),
            Der.octets(rsaSign(key, sf)),
        )
        val signedData = Der.seq(
            Der.int(1),
            Der.set(sha),
            Der.seq(Der.oid(Der.OID_DATA)),
            Der.explicit(0, cert.encoded),
            Der.set(signerInfo),
        )
        return Der.seq(Der.oid(Der.OID_SIGNED_DATA), Der.explicit(0, signedData))
    }
}

/** APK Signature Scheme v2 (RSA PKCS#1 v1.5 + SHA-256, algorithm 0x0103). */
object V2Signer {
    private const val ALG = 0x0103
    private const val BLOCK_ID = 0x7109871a
    private const val CHUNK = 1024 * 1024

    /**
     * Inserts the signing block into [unsigned] (central directory at [cdOffset], [cdSize] long,
     * followed by a comment-less EOCD) and writes the result to [out].
     */
    fun sign(unsigned: File, cdOffset: Long, cdSize: Long, out: File, key: SigningKey) {
        RandomAccessFile(unsigned, "r").use { raf ->
            val eocdOffset = cdOffset + cdSize
            val eocd = ByteArray((raf.length() - eocdOffset).toInt())
            raf.seek(eocdOffset); raf.readFully(eocd)
            val cd = ByteArray(cdSize.toInt())
            raf.seek(cdOffset); raf.readFully(cd)

            val chunkDigests = ByteArrayOutputStream()
            var chunks = 0
            fun digestChunk(b: ByteArray, len: Int) {
                val md = MessageDigest.getInstance("SHA-256")
                md.update(0xa5.toByte())
                md.update(le32(len))
                md.update(b, 0, len)
                chunkDigests.write(md.digest())
                chunks++
            }
            val buf = ByteArray(CHUNK)
            var p = 0L
            while (p < cdOffset) {
                val n = minOf(CHUNK.toLong(), cdOffset - p).toInt()
                raf.seek(p); raf.readFully(buf, 0, n)
                digestChunk(buf, n)
                p += n
            }
            for (section in listOf(cd, eocd)) {
                var q = 0
                while (q < section.size) {
                    val n = minOf(CHUNK, section.size - q)
                    System.arraycopy(section, q, buf, 0, n)
                    digestChunk(buf, n)
                    q += n
                }
            }
            val top = MessageDigest.getInstance("SHA-256").run {
                update(0x5a.toByte())
                update(le32(chunks))
                update(chunkDigests.toByteArray())
                digest()
            }

            val signedData = cat(
                lp(lp(cat(le32(ALG), lp(top)))),
                lp(lp(key.certificateDer)),
                lp(ByteArray(0)),
            )
            val signer = cat(
                lp(signedData),
                lp(lp(cat(le32(ALG), lp(rsaSign(key, signedData))))),
                lp(key.certificate.publicKey.encoded),
            )
            val value = lp(lp(signer))
            val pair = cat(le64(4L + value.size), le32(BLOCK_ID), value)
            val blockSize = pair.size + 8L + 16L
            val block = cat(le64(blockSize), pair, le64(blockSize), "APK Sig Block 42".toByteArray(Charsets.US_ASCII))

            val newEocd = eocd.copyOf()
            val newCdOffset = cdOffset + block.size
            newEocd[16] = newCdOffset.toByte(); newEocd[17] = (newCdOffset shr 8).toByte()
            newEocd[18] = (newCdOffset shr 16).toByte(); newEocd[19] = (newCdOffset shr 24).toByte()

            FileOutputStream(out).use { fo ->
                var r = 0L
                while (r < cdOffset) {
                    val n = minOf(CHUNK.toLong(), cdOffset - r).toInt()
                    raf.seek(r); raf.readFully(buf, 0, n)
                    fo.write(buf, 0, n)
                    r += n
                }
                fo.write(block)
                fo.write(cd)
                fo.write(newEocd)
            }
        }
    }

    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun le64(v: Long) = ByteArray(8) { (v shr (8 * it)).toByte() }
    private fun lp(b: ByteArray) = cat(le32(b.size), b)
    private fun cat(vararg parts: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        parts.forEach { o.write(it) }
        return o.toByteArray()
    }
}
