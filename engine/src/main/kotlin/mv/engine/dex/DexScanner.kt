package mv.engine.dex

import mv.engine.res.i32
import mv.engine.res.u8

/** Reads the string and type tables of a dex file without any dependency. */
object DexScanner {
    fun isDex(b: ByteArray): Boolean =
        b.size >= 0x70 && b[0] == 'd'.code.toByte() && b[1] == 'e'.code.toByte() && b[2] == 'x'.code.toByte() && b[3] == '\n'.code.toByte()

    /** Dex format version, e.g. 35 for "035". */
    fun version(b: ByteArray): Int = (b[4] - '0'.code.toByte()) * 100 + (b[5] - '0'.code.toByte()) * 10 + (b[6] - '0'.code.toByte())

    fun stringCount(b: ByteArray): Int = b.i32(0x38)

    fun stringOffset(b: ByteArray, index: Int): Int = b.i32(b.i32(0x3C) + 4 * index)

    /** UTF-16 length prefix of the string_data item at [offset], without decoding it. */
    fun stringLengthAt(b: ByteArray, offset: Int): Int {
        var p = offset
        var len = 0
        var shift = 0
        while (true) {
            val x = b.u8(p++)
            len = len or ((x and 0x7F) shl shift)
            if (x and 0x80 == 0) break
            shift += 7
        }
        return len
    }

    fun strings(b: ByteArray): List<String> = List(stringCount(b)) { readStringAt(b, stringOffset(b, it)) }

    /**
     * Applies [transform] to every string in the pool and collects the ones it renames.
     * Only renamed strings are retained, so a dex with a hundred thousand strings costs
     * one pass and almost no allocation.
     */
    fun mapStrings(b: ByteArray, transform: (String) -> String?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (i in 0 until stringCount(b)) {
            val s = readStringAt(b, stringOffset(b, i))
            transform(s)?.let { out[s] = it }
        }
        return out
    }

    /** Dotted names of every class type referenced or defined, e.g. `com.a.B` and `com.a.B$C`. */
    fun classNames(b: ByteArray): Set<String> {
        val count = b.i32(0x40)
        val off = b.i32(0x44)
        val out = HashSet<String>(count * 2)
        for (i in 0 until count) {
            // Only the descriptor strings of type_ids are decoded, not the whole pool.
            val d = readStringAt(b, stringOffset(b, b.i32(off + 4 * i)))
            if (d.length > 2 && d[0] == 'L' && d.last() == ';') out.add(d.substring(1, d.length - 1).replace('/', '.'))
        }
        return out
    }

    fun readStringAt(b: ByteArray, start: Int): String {
        var p = start
        var len = 0
        var shift = 0
        while (true) { // uleb128 utf16 length
            val x = b.u8(p++)
            len = len or ((x and 0x7F) shl shift)
            if (x and 0x80 == 0) break
            shift += 7
        }
        val sb = StringBuilder(len)
        while (true) {
            val a = b.u8(p++)
            if (a == 0) break
            when {
                a < 0x80 -> sb.append(a.toChar())
                a and 0xE0 == 0xC0 -> sb.append((((a and 0x1F) shl 6) or (b.u8(p++) and 0x3F)).toChar())
                a and 0xF0 == 0xE0 -> {
                    val c = ((a and 0x0F) shl 12) or ((b.u8(p) and 0x3F) shl 6) or (b.u8(p + 1) and 0x3F)
                    p += 2
                    sb.append(c.toChar())
                }
                else -> sb.append('�')
            }
        }
        return sb.toString()
    }
}

/** Replaces string constants in a dex file. */
interface DexStringPatcher {
    /** Returns a dex where every `const-string` whose value is a key of [map] loads the mapped value. */
    fun patch(dex: ByteArray, map: Map<String, String>): ByteArray
}
