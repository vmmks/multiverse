package mv.engine.sign

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Tiny DER encoder: just what certificates and PKCS#7 SignedData need. */
object Der {
    fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 6)
        out.write(tag)
        val n = content.size
        when {
            n < 0x80 -> out.write(n)
            n < 0x100 -> { out.write(0x81); out.write(n) }
            n < 0x10000 -> { out.write(0x82); out.write(n shr 8); out.write(n and 0xFF) }
            n < 0x1000000 -> { out.write(0x83); out.write(n shr 16); out.write((n shr 8) and 0xFF); out.write(n and 0xFF) }
            else -> { out.write(0x84); out.write(n ushr 24); out.write((n shr 16) and 0xFF); out.write((n shr 8) and 0xFF); out.write(n and 0xFF) }
        }
        out.write(content)
        return out.toByteArray()
    }

    fun cat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    fun seq(vararg parts: ByteArray) = tlv(0x30, cat(*parts))
    fun set(vararg parts: ByteArray) = tlv(0x31, cat(*parts))
    fun int(v: BigInteger) = tlv(0x02, v.toByteArray())
    fun int(v: Int) = int(BigInteger.valueOf(v.toLong()))
    fun nul() = byteArrayOf(0x05, 0x00)
    fun octets(b: ByteArray) = tlv(0x04, b)
    fun bits(b: ByteArray) = tlv(0x03, byteArrayOf(0) + b)
    fun utf8(s: String) = tlv(0x0C, s.toByteArray(Charsets.UTF_8))
    fun explicit(n: Int, content: ByteArray) = tlv(0xA0 + n, content)

    fun oid(dotted: String): ByteArray {
        val arcs = dotted.split('.').map { it.toLong() }
        val out = ByteArrayOutputStream()
        out.write((arcs[0] * 40 + arcs[1]).toInt())
        for (a in arcs.drop(2)) {
            val stack = ArrayList<Int>()
            var v = a
            stack.add((v and 0x7F).toInt())
            v = v shr 7
            while (v > 0) { stack.add(((v and 0x7F) or 0x80).toInt()); v = v shr 7 }
            stack.reversed().forEach { out.write(it) }
        }
        return tlv(0x06, out.toByteArray())
    }

    fun time(d: Date): ByteArray {
        val year = SimpleDateFormat("yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d).toInt()
        return if (year in 1950..2049) {
            tlv(0x17, fmt("yyMMddHHmmss'Z'", d).toByteArray(Charsets.US_ASCII))
        } else {
            tlv(0x18, fmt("yyyyMMddHHmmss'Z'", d).toByteArray(Charsets.US_ASCII))
        }
    }

    private fun fmt(p: String, d: Date) = SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d)

    const val OID_SHA256 = "2.16.840.1.101.3.4.2.1"
    const val OID_RSA = "1.2.840.113549.1.1.1"
    const val OID_SHA256_RSA = "1.2.840.113549.1.1.11"
    const val OID_DATA = "1.2.840.113549.1.7.1"
    const val OID_SIGNED_DATA = "1.2.840.113549.1.7.2"
    const val OID_CN = "2.5.4.3"
}
