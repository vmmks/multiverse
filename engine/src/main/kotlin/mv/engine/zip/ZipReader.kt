package mv.engine.zip

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** Minimal zip reader that exposes raw (still compressed) entry data for fast copying. */
class ZipReader(private val file: File, sharedEntries: List<Entry>? = null) : Closeable {
    class Entry(
        val name: String,
        val flags: Int,
        val method: Int,
        val time: Int,
        val date: Int,
        val crc: Int,
        val compressedSize: Long,
        val size: Long,
        val localHeaderOffset: Long,
    ) {
        val isDirectory: Boolean get() = name.endsWith("/")
    }

    private val raf = RandomAccessFile(file, "r")
    val entries: List<Entry>

    /**
     * Another reader over the same file with its own file handle, sharing the parsed
     * central directory. A single reader is not thread-safe (shared seek position);
     * parallel entry patching forks one reader per task.
     */
    fun fork(): ZipReader = ZipReader(file, entries)

    init {
        if (sharedEntries != null) {
            entries = sharedEntries
        } else {
        val len = raf.length()
        val tailLen = minOf(len, 65_557L).toInt()
        val tail = ByteArray(tailLen)
        raf.seek(len - tailLen)
        raf.readFully(tail)
        var eocd = -1
        for (i in tailLen - 22 downTo 0) {
            if (le32(tail, i) == 0x06054b50) { eocd = i; break }
        }
        require(eocd >= 0) { "not a zip file" }
        val count = le16(tail, eocd + 10)
        val cdSize = le32(tail, eocd + 12).toLong() and 0xFFFFFFFFL
        val cdOffset = le32(tail, eocd + 16).toLong() and 0xFFFFFFFFL
        val cd = ByteArray(cdSize.toInt())
        raf.seek(cdOffset)
        raf.readFully(cd)
        val list = ArrayList<Entry>(count)
        var p = 0
        while (p + 46 <= cd.size && le32(cd, p) == 0x02014b50) {
            val nameLen = le16(cd, p + 28)
            val extraLen = le16(cd, p + 30)
            val commentLen = le16(cd, p + 32)
            list.add(
                Entry(
                    name = String(cd, p + 46, nameLen, Charsets.UTF_8),
                    flags = le16(cd, p + 8),
                    method = le16(cd, p + 10),
                    time = le16(cd, p + 12),
                    date = le16(cd, p + 14),
                    crc = le32(cd, p + 16),
                    compressedSize = le32(cd, p + 20).toLong() and 0xFFFFFFFFL,
                    size = le32(cd, p + 24).toLong() and 0xFFFFFFFFL,
                    localHeaderOffset = le32(cd, p + 42).toLong() and 0xFFFFFFFFL,
                )
            )
            p += 46 + nameLen + extraLen + commentLen
        }
        entries = list
        }
    }

    fun find(name: String): Entry? = entries.firstOrNull { it.name == name }

    fun dataOffset(e: Entry): Long {
        val h = ByteArray(30)
        raf.seek(e.localHeaderOffset)
        raf.readFully(h)
        require(le32(h, 0) == 0x04034b50) { "bad local header for ${e.name}" }
        return e.localHeaderOffset + 30 + le16(h, 26) + le16(h, 28)
    }

    /** Copies the raw stored/compressed bytes of [e] to [out]. */
    fun copyRaw(e: Entry, out: (ByteArray, Int, Int) -> Unit) {
        var pos = dataOffset(e)
        var left = e.compressedSize
        val buf = ByteArray(256 * 1024)
        while (left > 0) {
            val n = minOf(left, buf.size.toLong()).toInt()
            raf.seek(pos)
            raf.readFully(buf, 0, n)
            out(buf, 0, n)
            pos += n
            left -= n
        }
    }

    fun open(e: Entry): InputStream {
        return when (e.method) {
            0 -> RawStream(dataOffset(e), e.compressedSize, false)
            8 -> InflaterInputStream(RawStream(dataOffset(e), e.compressedSize, true), Inflater(true), 64 * 1024)
            else -> error("unsupported compression method ${e.method} for ${e.name}")
        }
    }

    fun read(e: Entry): ByteArray {
        if (e.size in 0..Int.MAX_VALUE.toLong()) {
            val out = ByteArray(e.size.toInt())
            open(e).use { input ->
                var p = 0
                while (p < out.size) {
                    val n = input.read(out, p, out.size - p)
                    if (n < 0) break
                    p += n
                }
                if (p == out.size) return out
            }
        }
        return open(e).use { it.readBytes() }
    }

    override fun close() = raf.close()

    private inner class RawStream(private var pos: Long, private var left: Long, private var extraZero: Boolean) : InputStream() {
        // Inflater(nowrap) may need one dummy byte after the deflate data.
        override fun read(): Int {
            val b = ByteArray(1)
            return if (read(b, 0, 1) == 1) b[0].toInt() and 0xFF else -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) {
                if (extraZero && len > 0) { extraZero = false; b[off] = 0; return 1 }
                return -1
            }
            val n = minOf(left, len.toLong()).toInt()
            raf.seek(pos)
            raf.readFully(b, off, n)
            pos += n
            left -= n
            return n
        }
    }

    companion object {
        fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
        fun le32(b: ByteArray, o: Int) = le16(b, o) or (le16(b, o + 2) shl 16)
    }
}
