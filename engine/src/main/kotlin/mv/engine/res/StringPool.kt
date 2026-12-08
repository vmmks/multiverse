package mv.engine.res

/**
 * ResStringPool chunk (type 0x0001). Unchanged strings keep their original encoded bytes so a
 * round trip without edits is byte-exact; edited and appended strings are re-encoded.
 * Indices never move: [set] changes content in place, [add] appends.
 */
class StringPool private constructor(
    private val headerExtra: ByteArray,
    val isUtf8: Boolean,
    private val flags: Int,
    private val values: MutableList<String>,
    private val raw: MutableList<ByteArray?>,
    private val styleOffsets: IntArray,
    private val styleData: ByteArray,
) {
    val size: Int get() = values.size

    operator fun get(i: Int): String = values[i]

    operator fun set(i: Int, s: String) {
        if (values[i] != s) {
            values[i] = s
            raw[i] = null
        }
    }

    /** Appends a new string and returns its index (never reuses an existing slot). */
    fun add(s: String): Int {
        values.add(s)
        raw.add(null)
        return values.size - 1
    }

    fun indexOf(s: String): Int = values.indexOf(s)

    fun toByteArray(): ByteArray {
        val headerSize = 28 + headerExtra.size
        val count = values.size
        val data = ByteBuilder(count * 16 + 16)
        val offsets = IntArray(count)
        val dedupe = HashMap<String, Int>()
        for (i in 0 until count) {
            val enc = raw[i] ?: encode(values[i])
            val key = String(enc, Charsets.ISO_8859_1)
            val existing = dedupe[key]
            if (existing != null) {
                offsets[i] = existing
            } else {
                offsets[i] = data.size
                dedupe[key] = data.size
                data.bytes(enc)
            }
        }
        data.pad4()
        val styleCount = styleOffsets.size
        val stringsStart = headerSize + 4 * count + 4 * styleCount
        val stylesStart = if (styleCount > 0) stringsStart + data.size else 0
        val total = stringsStart + data.size + styleData.size
        val out = ByteBuilder(total)
        out.u16(0x0001).u16(headerSize).u32(total)
        out.u32(count).u32(styleCount).u32(flags and SORTED_FLAG.inv())
        out.u32(stringsStart).u32(stylesStart)
        out.bytes(headerExtra)
        offsets.forEach { out.u32(it) }
        styleOffsets.forEach { out.u32(it) }
        out.bytes(data.toByteArray())
        out.bytes(styleData)
        out.pad4()
        return out.toByteArray()
    }

    private fun encode(s: String): ByteArray {
        val b = ByteBuilder(s.length * 2 + 8)
        if (isUtf8) {
            val utf8 = s.toByteArray(Charsets.UTF_8)
            writeLen8(b, s.length)
            writeLen8(b, utf8.size)
            b.bytes(utf8)
            b.u8(0)
        } else {
            val n = s.length
            if (n > 0x7FFF) {
                b.u16((n ushr 16) or 0x8000)
                b.u16(n and 0xFFFF)
            } else {
                b.u16(n)
            }
            for (c in s) b.u16(c.code)
            b.u16(0)
        }
        return b.toByteArray()
    }

    private fun writeLen8(b: ByteBuilder, v: Int) {
        require(v <= 0x7FFF) { "string too long for UTF-8 pool" }
        if (v > 0x7F) {
            b.u8((v shr 8) or 0x80)
            b.u8(v and 0xFF)
        } else {
            b.u8(v)
        }
    }

    companion object {
        const val SORTED_FLAG = 0x1
        const val UTF8_FLAG = 0x100

        fun create(strings: List<String>, utf8: Boolean): StringPool = StringPool(
            ByteArray(0), utf8, if (utf8) UTF8_FLAG else 0,
            strings.toMutableList(), MutableList(strings.size) { null }, IntArray(0), ByteArray(0),
        )

        /** Parses the pool chunk starting at [off]; returns the pool. Chunk length is `i32(off + 4)`. */
        fun parse(buf: ByteArray, off: Int): StringPool {
            require(buf.u16(off) == 0x0001) { "not a string pool" }
            val headerSize = buf.u16(off + 2)
            val chunkSize = buf.i32(off + 4)
            val count = buf.i32(off + 8)
            val styleCount = buf.i32(off + 12)
            val flags = buf.i32(off + 16)
            val stringsStart = buf.i32(off + 20)
            val stylesStart = buf.i32(off + 24)
            val utf8 = flags and UTF8_FLAG != 0
            val headerExtra = buf.copyOfRange(off + 28, off + headerSize)
            val values = ArrayList<String>(count)
            val raw = ArrayList<ByteArray?>(count)
            val base = off + stringsStart
            for (i in 0 until count) {
                val p = base + buf.i32(off + headerSize + 4 * i)
                if (utf8) {
                    var q = p
                    q += if (buf.u8(q) and 0x80 != 0) 2 else 1
                    val byteLen: Int
                    if (buf.u8(q) and 0x80 != 0) {
                        byteLen = ((buf.u8(q) and 0x7F) shl 8) or buf.u8(q + 1); q += 2
                    } else {
                        byteLen = buf.u8(q); q += 1
                    }
                    values.add(String(buf, q, byteLen, Charsets.UTF_8))
                    raw.add(buf.copyOfRange(p, q + byteLen + 1))
                } else {
                    var q = p
                    var n = buf.u16(q); q += 2
                    if (n and 0x8000 != 0) {
                        n = ((n and 0x7FFF) shl 16) or buf.u16(q); q += 2
                    }
                    val chars = CharArray(n) { buf.u16(q + 2 * it).toChar() }
                    values.add(String(chars))
                    raw.add(buf.copyOfRange(p, q + 2 * n + 2))
                }
            }
            val styleOffsets = IntArray(styleCount) { buf.i32(off + headerSize + 4 * count + 4 * it) }
            val styleData = if (styleCount > 0) buf.copyOfRange(off + stylesStart, off + chunkSize) else ByteArray(0)
            return StringPool(headerExtra, utf8, flags, values, raw, styleOffsets, styleData)
        }
    }
}
