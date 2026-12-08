package mv.engine

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/** Plain RGBA8 PNG writer (one IDAT, no colour-space chunks) for launcher icons. */
object PngEncoder {
    /** @param argb pixels as non-premultiplied 0xAARRGGBB, row by row. */
    fun encode(width: Int, height: Int, argb: IntArray): ByteArray {
        require(argb.size == width * height)
        val raw = ByteArray((width * 4 + 1) * height)
        var p = 0
        for (y in 0 until height) {
            raw[p++] = 0
            for (x in 0 until width) {
                val c = argb[y * width + x]
                raw[p++] = (c shr 16).toByte()
                raw[p++] = (c shr 8).toByte()
                raw[p++] = c.toByte()
                raw[p++] = (c ushr 24).toByte()
            }
        }
        val def = Deflater(9)
        def.setInput(raw)
        def.finish()
        val z = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (!def.finished()) z.write(buf, 0, def.deflate(buf))
        def.end()
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = ByteArrayOutputStream().apply {
            write(be32(width)); write(be32(height)); write(8); write(6); write(0); write(0); write(0)
        }.toByteArray()
        chunk(out, "IHDR", ihdr)
        chunk(out, "IDAT", z.toByteArray())
        chunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    private fun chunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val t = type.toByteArray(Charsets.US_ASCII)
        out.write(be32(data.size))
        out.write(t)
        out.write(data)
        val crc = CRC32().apply { update(t); update(data) }.value.toInt()
        out.write(be32(crc))
    }
}
