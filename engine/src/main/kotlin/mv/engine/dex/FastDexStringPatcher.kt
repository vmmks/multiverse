package mv.engine.dex

import mv.engine.res.i32
import mv.engine.res.put32
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.Adler32

/**
 * Fast dex string renaming without rewriting the dex.
 *
 * A full dexlib2 rewrite re-emits every class, method and instruction of a dex just to
 * rename a handful of package strings; on a large modern app that is minutes of phone CPU
 * per dex and was the whole reason cloning big apps crawled. Instead, this patcher appends
 * the replacement string_data items at the end of the dex, points the affected string_ids
 * at them, and refreshes the header (file size, data size, map list string_data count,
 * SHA-1 signature, Adler-32 checksum). Everything else — code, class definitions, every
 * other section — stays byte-for-byte identical, so the work is O(strings), not O(code).
 *
 * The renamed strings are package names and authorities (see PackageRule): they are not
 * type descriptors, field/method names or proto shorties, so no other table's ordering or
 * meaning depends on their content. Any dex that does not pass the structural checks, or
 * whose patched form does not re-read exactly as intended, falls back to [fallback]
 * (the full dexlib2 rewrite), so the fast path can only ever make cloning faster.
 */
class FastDexStringPatcher(private val fallback: DexStringPatcher) : DexStringPatcher {

    override fun patch(dex: ByteArray, map: Map<String, String>): ByteArray {
        if (map.isEmpty()) return dex
        val fast = try {
            patchFast(dex, map)
        } catch (e: Exception) {
            null
        }
        return fast ?: fallback.patch(dex, map)
    }

    private fun patchFast(dex: ByteArray, map: Map<String, String>): ByteArray? {
        if (!DexScanner.isDex(dex)) return null
        if (dex.i32(HEADER_SIZE) != 0x70) return null
        if (dex.i32(ENDIAN_TAG) != 0x12345678) return null
        if (dex.i32(FILE_SIZE) != dex.size) return null
        val stringCount = DexScanner.stringCount(dex)
        val stringIdsOff = dex.i32(STRING_IDS_OFF)
        if (stringCount < 0 || stringCount > 4_000_000) return null
        if (stringIdsOff < 0x70 || stringIdsOff.toLong() + 4L * stringCount > dex.size) return null
        val dataOff = dex.i32(DATA_OFF)
        val dataSize = dex.i32(DATA_SIZE)
        if (dataOff < 0 || dataSize < 0 || dataOff.toLong() + dataSize > dex.size) return null
        val mapOff = dex.i32(MAP_OFF)
        if (mapOff != 0 && (mapOff < 0x70 || mapOff.toLong() + 4 > dex.size)) return null

        // Length pre-filter: only strings whose UTF-16 length matches a map key are decoded.
        val keyLengths = map.keys.mapTo(HashSet()) { it.length }
        val changed = ArrayList<Pair<Int, String>>() // string index -> replacement
        for (i in 0 until stringCount) {
            val off = dex.i32(stringIdsOff + 4 * i)
            if (off < 0x70 || off >= dex.size) return null
            if (DexScanner.stringLengthAt(dex, off) !in keyLengths) continue
            val s = DexScanner.readStringAt(dex, off)
            map[s]?.let { changed.add(i to it) }
        }
        if (changed.isEmpty()) return dex

        // Append one string_data item per distinct replacement value.
        val appended = ByteArrayOutputStream()
        val newOffsets = HashMap<String, Int>()
        for ((_, replacement) in changed) {
            if (replacement in newOffsets) continue
            newOffsets[replacement] = dex.size + appended.size()
            writeStringData(appended, replacement)
        }
        val tail = appended.toByteArray()
        val out = dex.copyOf(dex.size + tail.size)
        System.arraycopy(tail, 0, out, dex.size, tail.size)
        for ((index, replacement) in changed) {
            out.put32(stringIdsOff + 4 * index, newOffsets.getValue(replacement))
        }
        out.put32(FILE_SIZE, out.size)
        if (dataOff > 0) out.put32(DATA_SIZE, out.size - dataOff)
        if (mapOff != 0) {
            val items = out.i32(mapOff)
            if (items < 0 || mapOff.toLong() + 4 + 12L * items > dex.size) return null
            for (i in 0 until items) {
                val e = mapOff + 4 + 12 * i
                val type = out[e].toInt() and 0xFF or ((out[e + 1].toInt() and 0xFF) shl 8)
                if (type == MAP_STRING_DATA) out.put32(e + 4, out.i32(e + 4) + newOffsets.size)
            }
        }

        // Header signature (SHA-1 over everything from offset 32) then checksum
        // (Adler-32 over everything from offset 12, signature included).
        val sha = MessageDigest.getInstance("SHA-1").digest(out.copyOfRange(32, out.size))
        System.arraycopy(sha, 0, out, 12, 20)
        val adler = Adler32().apply { update(out, 12, out.size - 12) }.value.toInt()
        out.put32(CHECKSUM, adler)

        // Self-check: the patched dex must re-read with exactly the intended strings.
        if (out.i32(FILE_SIZE) != out.size) return null
        for ((index, replacement) in changed) {
            if (DexScanner.readStringAt(out, DexScanner.stringOffset(out, index)) != replacement) return null
        }
        val verify = Adler32().apply { update(out, 12, out.size - 12) }.value.toInt()
        if (verify != out.i32(CHECKSUM)) return null
        return out
    }

    private fun writeStringData(out: ByteArrayOutputStream, s: String) {
        var n = s.length
        while (true) { // uleb128 UTF-16 length
            var x = n and 0x7F
            n = n ushr 7
            if (n != 0) x = x or 0x80
            out.write(x)
            if (n == 0) break
        }
        for (c in s) { // MUTF-8
            val v = c.code
            when {
                v in 1..0x7F -> out.write(v)
                v <= 0x7FF -> {
                    out.write(0xC0 or (v shr 6))
                    out.write(0x80 or (v and 0x3F))
                }
                else -> {
                    out.write(0xE0 or (v shr 12))
                    out.write(0x80 or ((v shr 6) and 0x3F))
                    out.write(0x80 or (v and 0x3F))
                }
            }
        }
        out.write(0)
    }

    private companion object {
        const val CHECKSUM = 0x08
        const val FILE_SIZE = 0x20
        const val HEADER_SIZE = 0x24
        const val ENDIAN_TAG = 0x28
        const val MAP_OFF = 0x34
        const val STRING_IDS_OFF = 0x3C
        const val DATA_SIZE = 0x68
        const val DATA_OFF = 0x6C
        const val MAP_STRING_DATA = 0x2002
    }
}
