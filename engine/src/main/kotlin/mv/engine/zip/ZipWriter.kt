package mv.engine.zip

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Streaming zip writer. STORED entries are aligned (4 bytes, 16 KiB for native libraries) with an
 * alignment extra field, like zipalign. Data descriptors are never used.
 */
class ZipWriter(file: File) : Closeable {
    class Written(val name: String, val cdOffset: Long, val cdSize: Long)

    private class Record(
        val name: ByteArray, val flags: Int, val method: Int, val time: Int, val date: Int,
        val crc: Int, val csize: Long, val size: Long, val offset: Long,
    )

    private val out = BufferedOutputStream(FileOutputStream(file), 256 * 1024)
    private var pos = 0L
    private val records = ArrayList<Record>()
    private val names = HashSet<String>()

    fun has(name: String) = name in names

    fun addStored(name: String, data: ByteArray) {
        val crc = CRC32().apply { update(data) }.value.toInt()
        writeEntry(name, 0, 0, DEFAULT_TIME, DEFAULT_DATE, crc, data.size.toLong(), data.size.toLong()) { w -> w(data, 0, data.size) }
    }

    fun addDeflated(name: String, data: ByteArray) {
        val crc = CRC32().apply { update(data) }.value.toInt()
        // Patched entries (dex, arsc, xml) are large and already mostly incompressible;
        // best-speed keeps the clone fast at a negligible size cost.
        val def = Deflater(Deflater.BEST_SPEED, true)
        def.setInput(data)
        def.finish()
        val comp = java.io.ByteArrayOutputStream(data.size / 2 + 64)
        val buf = ByteArray(64 * 1024)
        while (!def.finished()) {
            val n = def.deflate(buf)
            comp.write(buf, 0, n)
        }
        def.end()
        val c = comp.toByteArray()
        writeEntry(name, 0, 8, DEFAULT_TIME, DEFAULT_DATE, crc, c.size.toLong(), data.size.toLong()) { w -> w(c, 0, c.size) }
    }

    /** Copies [e] from [src] without recompressing. */
    fun addRaw(src: ZipReader, e: ZipReader.Entry) {
        writeEntry(e.name, e.flags, e.method, e.time, e.date, e.crc, e.compressedSize, e.size) { w -> src.copyRaw(e, w) }
    }

    private fun writeEntry(
        name: String, srcFlags: Int, method: Int, time: Int, date: Int, crc: Int, csize: Long, size: Long,
        body: ((ByteArray, Int, Int) -> Unit) -> Unit,
    ) {
        require(names.add(name)) { "duplicate entry $name" }
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        val ascii = nameBytes.size == name.length
        val flags = (srcFlags and 0x0808.inv()) or (if (ascii) 0 else 0x0800)
        val offset = pos
        val extra: ByteArray = if (method == 0) {
            val align = if (name.endsWith(".so")) 16384 else 4
            var extraLen = 6
            while ((offset + 30 + nameBytes.size + extraLen) % align != 0L) extraLen++
            ByteArray(extraLen).also {
                it[0] = 0x35; it[1] = 0xD9.toByte() // id 0xd935 (Android alignment)
                put16(it, 2, extraLen - 4)
                put16(it, 4, align)
            }
        } else {
            ByteArray(0)
        }
        val h = ByteArray(30)
        put32(h, 0, 0x04034b50)
        put16(h, 4, if (method == 0) 10 else 20)
        put16(h, 6, flags)
        put16(h, 8, method)
        put16(h, 10, time)
        put16(h, 12, date)
        put32(h, 14, crc)
        put32(h, 18, csize.toInt())
        put32(h, 22, size.toInt())
        put16(h, 26, nameBytes.size)
        put16(h, 28, extra.size)
        write(h, 0, h.size)
        write(nameBytes, 0, nameBytes.size)
        write(extra, 0, extra.size)
        val start = pos
        body { b, o, l -> write(b, o, l) }
        check(pos - start == csize) { "size mismatch for $name" }
        records.add(Record(nameBytes, flags, method, time, date, crc, csize, size, offset))
    }

    private fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        pos += len
    }

    /** Writes the central directory and EOCD; returns where the central directory starts. */
    fun finish(): Written {
        val cdStart = pos
        for (r in records) {
            val h = ByteArray(46)
            put32(h, 0, 0x02014b50)
            put16(h, 4, 20)
            put16(h, 6, if (r.method == 0) 10 else 20)
            put16(h, 8, r.flags)
            put16(h, 10, r.method)
            put16(h, 12, r.time)
            put16(h, 14, r.date)
            put32(h, 16, r.crc)
            put32(h, 20, r.csize.toInt())
            put32(h, 24, r.size.toInt())
            put16(h, 28, r.name.size)
            put32(h, 42, r.offset.toInt())
            write(h, 0, h.size)
            write(r.name, 0, r.name.size)
        }
        val cdSize = pos - cdStart
        val e = ByteArray(22)
        put32(e, 0, 0x06054b50)
        put16(e, 8, records.size)
        put16(e, 10, records.size)
        put32(e, 12, cdSize.toInt())
        put32(e, 16, cdStart.toInt())
        write(e, 0, e.size)
        out.flush()
        return Written("", cdStart, cdSize)
    }

    override fun close() = out.close()

    companion object {
        const val DEFAULT_TIME = 0
        const val DEFAULT_DATE = (1 shl 5) or 1 // 1980-01-01

        fun put16(b: ByteArray, o: Int, v: Int) { b[o] = v.toByte(); b[o + 1] = (v shr 8).toByte() }
        fun put32(b: ByteArray, o: Int, v: Int) { put16(b, o, v and 0xFFFF); put16(b, o + 2, v ushr 16) }
    }
}
