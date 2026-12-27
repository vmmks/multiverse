package mv.engine.dex

import mv.engine.res.i32
import mv.engine.res.put32
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.Adler32

/**
 * Fast dex string renaming by rebuilding only the string pool.
 *
 * A full dexlib2 rewrite re-emits every class, method and instruction of a dex just to
 * rename a handful of package strings; on a large modern app that is minutes of phone CPU
 * per dex and was the whole reason cloning big apps crawled.
 *
 * Simply appending replacement strings does not work: ART's verifier requires string_ids
 * to stay sorted by content and every string_data item to lie inside the map list's
 * string_data section. So this patcher does the smallest correct thing instead:
 *
 *  - decode the string pool, apply the rename map, re-sort it, and build an
 *    old-index -> new-index remap;
 *  - append a fresh string_data section in sorted order and point string_ids at it;
 *  - remap every string-index reference in place or in rebuilt sections: type/proto/
 *    field/method/class tables, const-string instructions, debug info, annotations,
 *    encoded arrays (static values and call-site arguments);
 *  - relocate the debug/annotation/encoded-array sections and the map list next to the
 *    new string pool (their items change size when a remapped index crosses a uleb128
 *    boundary), zero the dead originals so they still compress away, and refresh the
 *    header (file/data size, map offset, SHA-1 signature, Adler-32 checksum).
 *
 * Code, class data and every other section stay byte-for-byte identical, so the work is
 * O(strings + references), not O(code). Anything this patcher does not fully understand
 * (container dex, duplicate renamed strings, a const-string whose new index no longer
 * fits in 16 bits, an unparseable section, ...) falls back to [fallback], the full
 * dexlib2 rewrite, so the fast path can only ever make cloning faster.
 */
class DexStringPoolPatcher(private val fallback: DexStringPatcher) : DexStringPatcher {

    override fun patch(dex: ByteArray, map: Map<String, String>): ByteArray {
        if (map.isEmpty()) return dex
        val fast = try {
            rebuild(dex, map)
        } catch (e: Exception) {
            if (System.getProperty("mv.dex.debug") != null) e.printStackTrace()
            null
        }
        return fast ?: fallback.patch(dex, map)
    }

    private fun rebuild(dex: ByteArray, map: Map<String, String>): ByteArray? {
        // ---- header -------------------------------------------------------------
        if (dex.size < HEADER_SIZE) return null
        if (dex[0] != 'd'.code.toByte() || dex[1] != 'e'.code.toByte() ||
            dex[2] != 'x'.code.toByte() || dex[3] != '\n'.code.toByte()
        ) return null
        val version = String(dex, 4, 3, Charsets.US_ASCII)
        if (version !in setOf("035", "037", "038", "039", "040")) return null
        if (dex.i32(FILE_SIZE) != dex.size) return null
        if (dex.i32(HEADER_SIZE_OFF) != HEADER_SIZE) return null
        if (dex.i32(ENDIAN_TAG) != 0x12345678) return null
        val mapOff = dex.i32(MAP_OFF)
        val stringIdsSize = dex.i32(STRING_IDS_SIZE)
        val stringIdsOff = dex.i32(STRING_IDS_OFF)
        if (stringIdsSize <= 0 || stringIdsOff < HEADER_SIZE ||
            stringIdsOff.toLong() + 4L * stringIdsSize > dex.size
        ) return null
        if (mapOff <= 0 || mapOff.toLong() + 4 > dex.size) return null
        val mapCount = dex.i32(mapOff)
        if (mapCount <= 0 || mapOff.toLong() + 4 + 12L * mapCount > dex.size) return null
        val sections = ArrayList<Section>(mapCount)
        for (i in 0 until mapCount) {
            val e = mapOff + 4 + 12 * i
            val type = dex.u16(e)
            val count = dex.i32(e + 4)
            val off = dex.i32(e + 8)
            if (count < 0 || off < 0 || off > dex.size) return null
            sections.add(Section(type, count, off))
        }
        if (sections.map { it.type }.toSet().size != sections.size) return null
        fun section(type: Int): Section? = sections.firstOrNull { it.type == type }
        val stringData = section(TYPE_STRING_DATA) ?: return null
        if (stringData.count != stringIdsSize) return null

        // ---- string pool: decode, rename, re-sort -------------------------------
        val oldStrings = ArrayList<String>(stringIdsSize)
        for (i in 0 until stringIdsSize) {
            val off = dex.i32(stringIdsOff + 4 * i)
            oldStrings.add(decodeStringData(dex, off) ?: return null)
        }
        for (i in 0 until stringIdsSize - 1) {
            if (oldStrings[i] >= oldStrings[i + 1]) return null // pool must start sorted/unique
        }
        val renamed = oldStrings.map { map[it] ?: it }
        if (renamed.toHashSet().size != stringIdsSize) return null // rename would merge strings
        val order = renamed.indices.sortedBy { renamed[it] }
        val remap = IntArray(stringIdsSize)
        val sortedStrings = ArrayList<String>(stringIdsSize)
        for ((newIdx, oldIdx) in order.withIndex()) {
            remap[oldIdx] = newIdx
            sortedStrings.add(renamed[oldIdx])
        }

        val out = dex.copyOf()
        val appended = ByteArrayOutputStream()
        val relocated = HashMap<Int, Int>() // section type -> new offset
        val deadRanges = ArrayList<IntRange>()

        // ---- new string_data section --------------------------------------------
        val stringDataBase = dex.size + appended.size()
        val newStringOffsets = IntArray(stringIdsSize)
        for ((i, s) in sortedStrings.withIndex()) {
            newStringOffsets[i] = stringDataBase + appended.size()
            appended.write(encodeStringData(s))
        }
        relocated[TYPE_STRING_DATA] = stringDataBase
        deadRanges.add(stringData.off until walkEnd(dex, stringData) { pos -> stringDataEnd(dex, pos) })
        for (i in 0 until stringIdsSize) out.put32(stringIdsOff + 4 * i, newStringOffsets[i])

        // ---- debug info, annotations, encoded arrays ----------------------------
        val debugOffsets = relocate(dex, section(TYPE_DEBUG_INFO), appended, deadRanges, relocated) { pos, w ->
            transformDebugInfo(dex, pos, remap, w)
        } ?: return null
        val annotationOffsets = relocate(dex, section(TYPE_ANNOTATION_ITEM), appended, deadRanges, relocated) { pos, w ->
            if (pos >= dex.size) return@relocate -1
            w.write(dex[pos].toInt())
            transformEncodedAnnotation(dex, pos + 1, remap, w)
        } ?: return null
        val encodedOffsets = relocate(dex, section(TYPE_ENCODED_ARRAY), appended, deadRanges, relocated) { pos, w ->
            transformEncodedArray(dex, pos, remap, w)
        } ?: return null

        // ---- tables remapped in place -------------------------------------------
        fun table(sizeOff: Int, offOff: Int, itemSize: Int): Pair<Int, Int>? {
            val size = dex.i32(sizeOff)
            val off = dex.i32(offOff)
            if (size < 0 || (size > 0 && (off < HEADER_SIZE || off.toLong() + itemSize.toLong() * size > dex.size))) return null
            return size to off
        }
        val (typeCount, typeOff) = table(TYPE_IDS_SIZE, TYPE_IDS_OFF, 4) ?: return null
        for (i in 0 until typeCount) {
            val idx = dex.i32(typeOff + 4 * i)
            if (idx !in 0 until stringIdsSize) return null
            out.put32(typeOff + 4 * i, remap[idx])
        }
        val (protoCount, protoOff) = table(PROTO_IDS_SIZE, PROTO_IDS_OFF, 12) ?: return null
        for (i in 0 until protoCount) {
            val idx = dex.i32(protoOff + 12 * i)
            if (idx !in 0 until stringIdsSize) return null
            out.put32(protoOff + 12 * i, remap[idx])
        }
        for ((sizeOff, offOff) in listOf(FIELD_IDS_SIZE to FIELD_IDS_OFF, METHOD_IDS_SIZE to METHOD_IDS_OFF)) {
            val (count, off) = table(sizeOff, offOff, 8) ?: return null
            for (i in 0 until count) {
                val idx = dex.i32(off + 8 * i + 4)
                if (idx !in 0 until stringIdsSize) return null
                out.put32(off + 8 * i + 4, remap[idx])
            }
        }
        val (classCount, classOff) = table(CLASS_DEFS_SIZE, CLASS_DEFS_OFF, 32) ?: return null
        for (i in 0 until classCount) {
            val base = classOff + 32 * i
            val sourceIdx = dex.i32(base + 16)
            if (sourceIdx != NO_INDEX) {
                if (sourceIdx !in 0 until stringIdsSize) return null
                out.put32(base + 16, remap[sourceIdx])
            }
            val staticOff = dex.i32(base + 28)
            if (staticOff != 0) {
                out.put32(base + 28, encodedOffsets[staticOff] ?: return null)
            }
        }
        section(TYPE_CALL_SITE_ID)?.let { sec ->
            if (sec.off.toLong() + 4L * sec.count > dex.size) return null
            for (i in 0 until sec.count) {
                val off = dex.i32(sec.off + 4 * i)
                out.put32(sec.off + 4 * i, encodedOffsets[off] ?: return null)
            }
        }
        section(TYPE_ANNOTATION_SET)?.let { sec ->
            var pos = sec.off
            repeat(sec.count) {
                if (pos.toLong() + 4 > dex.size) return null
                val n = dex.i32(pos)
                if (n < 0 || pos.toLong() + 4 + 4L * n > dex.size) return null
                for (j in 0 until n) {
                    val off = dex.i32(pos + 4 + 4 * j)
                    if (off != 0) out.put32(pos + 4 + 4 * j, annotationOffsets[off] ?: return null)
                }
                pos += 4 + 4 * n
            }
        }

        // ---- code items: const-string operands + debug offsets ------------------
        section(TYPE_CODE_ITEM)?.let { sec ->
            var pos = sec.off
            repeat(sec.count) {
                pos = align4(pos)
                if (pos.toLong() + 16 > dex.size) return null
                val debugOff = dex.i32(pos + 8)
                if (debugOff != 0) out.put32(pos + 8, debugOffsets[debugOff] ?: return null)
                val insnsSize = dex.i32(pos + 12)
                if (insnsSize < 0 || pos.toLong() + 16 + 2L * insnsSize > dex.size) return null
                if (!remapInstructions(out, pos + 16, insnsSize, remap)) return null
                pos = codeItemEnd(dex, pos) ?: return null
            }
        }

        // ---- new map list ---------------------------------------------------------
        while ((dex.size + appended.size()) % 4 != 0) appended.write(0)
        val newMapOff = dex.size + appended.size()
        relocated[TYPE_MAP_LIST] = newMapOff
        deadRanges.add(mapOff until mapOff + 4 + 12 * mapCount)
        val newSections = sections
            .map { Section(it.type, it.count, relocated[it.type] ?: it.off) }
            .sortedBy { it.off }
        val mapWriter = ByteArrayOutputStream()
        mapWriter.write32(newSections.size)
        for (sec in newSections) {
            mapWriter.write16(sec.type)
            mapWriter.write16(0)
            mapWriter.write32(sec.count)
            mapWriter.write32(sec.off)
        }
        appended.write(mapWriter.toByteArray())

        // ---- assemble, zero dead sections, refresh header ------------------------
        val result = out + appended.toByteArray()
        for (range in deadRanges) {
            if (range.first < 0 || range.last >= dex.size) return null
            result.fill(0, range.first, range.last + 1)
        }
        result.put32(FILE_SIZE, result.size)
        val dataOff = dex.i32(DATA_OFF)
        if (dataOff > 0) result.put32(DATA_SIZE, result.size - dataOff)
        result.put32(MAP_OFF, newMapOff)
        val sha = MessageDigest.getInstance("SHA-1")
        sha.update(result, 32, result.size - 32)
        sha.digest().copyInto(result, 12)
        val adler = Adler32()
        adler.update(result, 12, result.size - 12)
        result.put32(8, adler.value.toInt())

        // Self-check: the new pool re-reads sorted and exactly as intended.
        for (i in 0 until stringIdsSize) {
            val off = result.i32(stringIdsOff + 4 * i)
            if (decodeStringData(result, off) != sortedStrings[i]) return null
        }
        return result
    }

    /**
     * Rebuilds one variable-size section at the end of [appended], transforming each item.
     * Returns old-offset -> new-offset for every item, or null on any inconsistency.
     * A missing section yields an empty map.
     */
    private fun relocate(
        dex: ByteArray,
        sec: Section?,
        appended: ByteArrayOutputStream,
        deadRanges: MutableList<IntRange>,
        relocated: MutableMap<Int, Int>,
        transform: (pos: Int, out: ByteArrayOutputStream) -> Int,
    ): Map<Int, Int>? {
        if (sec == null) return emptyMap()
        if (sec.count == 0) return emptyMap()
        val base = dex.size + appended.size()
        val offsets = HashMap<Int, Int>(sec.count * 2)
        var pos = sec.off
        repeat(sec.count) {
            if (pos < 0 || pos >= dex.size) return null
            offsets[pos] = base + (appended.size() - (base - dex.size))
            val end = transform(pos, appended)
            if (end <= pos || end > dex.size) return null
            pos = end
        }
        relocated[sec.type] = base
        deadRanges.add(sec.off until pos)
        return offsets
    }

    private fun walkEnd(dex: ByteArray, sec: Section, itemEnd: (Int) -> Int?): Int {
        var pos = sec.off
        repeat(sec.count) {
            pos = itemEnd(pos) ?: return sec.off
            if (pos > dex.size) return sec.off
        }
        return pos
    }

    private fun stringDataEnd(dex: ByteArray, pos: Int): Int? {
        val (len, afterLen) = readUleb(dex, pos) ?: return null
        var p = afterLen
        repeat(len) {
            if (p >= dex.size) return null
            val b = dex[p].toInt() and 0xFF
            p += when {
                b < 0x80 -> 1
                b < 0xE0 -> 2
                else -> 3
            }
        }
        if (p >= dex.size || dex[p] != 0.toByte()) return null
        return p + 1
    }

    private fun decodeStringData(dex: ByteArray, pos: Int): String? {
        if (pos < 0 || pos >= dex.size) return null
        val (len, afterLen) = readUleb(dex, pos) ?: return null
        var p = afterLen
        val sb = StringBuilder(len)
        repeat(len) {
            if (p >= dex.size) return null
            val b0 = dex[p].toInt() and 0xFF
            val unit = when {
                b0 in 0x01..0x7F -> {
                    p += 1
                    b0
                }
                b0 in 0xC0..0xDF -> {
                    if (p + 1 >= dex.size) return null
                    val b1 = dex[p + 1].toInt() and 0xFF
                    if (b1 !in 0x80..0xBF) return null
                    p += 2
                    ((b0 and 0x1F) shl 6) or (b1 and 0x3F)
                }
                b0 in 0xE0..0xEF -> {
                    if (p + 2 >= dex.size) return null
                    val b1 = dex[p + 1].toInt() and 0xFF
                    val b2 = dex[p + 2].toInt() and 0xFF
                    if (b1 !in 0x80..0xBF || b2 !in 0x80..0xBF) return null
                    p += 3
                    ((b0 and 0x0F) shl 12) or ((b1 and 0x3F) shl 6) or (b2 and 0x3F)
                }
                else -> return null
            }
            sb.append(unit.toChar())
        }
        if (p >= dex.size || dex[p] != 0.toByte()) return null
        return sb.toString()
    }

    private fun encodeStringData(s: String): ByteArray {
        val out = ByteArrayOutputStream(s.length + 6)
        out.writeUleb(s.length)
        for (ch in s) {
            val c = ch.code
            when {
                c in 0x01..0x7F -> out.write(c)
                c <= 0x7FF -> {
                    out.write(0xC0 or (c shr 6))
                    out.write(0x80 or (c and 0x3F))
                }
                else -> {
                    out.write(0xE0 or (c shr 12))
                    out.write(0x80 or ((c shr 6) and 0x3F))
                    out.write(0x80 or (c and 0x3F))
                }
            }
        }
        out.write(0)
        return out.toByteArray()
    }

    // ---- encoded values / annotations ------------------------------------------

    private fun transformEncodedArray(dex: ByteArray, pos: Int, remap: IntArray, out: ByteArrayOutputStream): Int {
        val (size, after) = readUleb(dex, pos) ?: return -1
        out.writeUleb(size)
        var p = after
        repeat(size) {
            p = transformEncodedValue(dex, p, remap, out, 0)
            if (p < 0) return -1
        }
        return p
    }

    private fun transformEncodedAnnotation(dex: ByteArray, pos: Int, remap: IntArray, out: ByteArrayOutputStream): Int {
        val (typeIdx, afterType) = readUleb(dex, pos) ?: return -1
        val (size, afterSize) = readUleb(dex, afterType) ?: return -1
        out.writeUleb(typeIdx)
        out.writeUleb(size)
        var p = afterSize
        repeat(size) {
            val (nameIdx, afterName) = readUleb(dex, p) ?: return -1
            if (nameIdx !in remap.indices) return -1
            out.writeUleb(remap[nameIdx])
            p = transformEncodedValue(dex, afterName, remap, out, 0)
            if (p < 0) return -1
        }
        return p
    }

    private fun transformEncodedValue(
        dex: ByteArray,
        pos: Int,
        remap: IntArray,
        out: ByteArrayOutputStream,
        depth: Int,
    ): Int {
        if (depth > 64 || pos < 0 || pos >= dex.size) return -1
        val header = dex[pos].toInt() and 0xFF
        val type = header and 0x1F
        val arg = header shr 5
        // Index payloads are fixed-width little-endian in arg+1 bytes, not uleb128.
        fun readIndex(): Int? {
            val n = arg + 1
            if (pos + 1 + n > dex.size) return null
            var v = 0
            for (i in 0 until n) v = v or ((dex[pos + 1 + i].toInt() and 0xFF) shl (8 * i))
            return v
        }
        fun writeIndex(idx: Int) {
            var n = 1
            while (idx ushr (8 * n) != 0) n++
            out.write(((n - 1) shl 5) or type)
            for (i in 0 until n) out.write((idx shr (8 * i)) and 0xFF)
        }
        return when (type) {
            0x00, 0x02, 0x03, 0x04, 0x06, 0x10, 0x11 -> { // byte/short/char/int/long/float/double
                val n = arg + 1
                if (pos + 1 + n > dex.size) -1 else {
                    out.write(header)
                    out.write(dex, pos + 1, n)
                    pos + 1 + n
                }
            }
            0x17 -> { // string
                val idx = readIndex() ?: return -1
                if (idx !in remap.indices) return -1
                writeIndex(remap[idx])
                pos + 2 + arg
            }
            0x15, 0x16, 0x18, 0x19, 0x1A, 0x1B -> { // method-type/handle/type/field/method/enum index
                val idx = readIndex() ?: return -1
                writeIndex(idx)
                pos + 2 + arg
            }
            0x1C -> { // array
                out.write(header)
                val (size, after) = readUleb(dex, pos + 1) ?: return -1
                out.writeUleb(size)
                var p = after
                repeat(size) {
                    p = transformEncodedValue(dex, p, remap, out, depth + 1)
                    if (p < 0) return -1
                }
                p
            }
            0x1D -> {
                out.write(header)
                transformEncodedAnnotation(dex, pos + 1, remap, out)
            }
            0x1E, 0x1F -> {
                out.write(header)
                pos + 1 // null / boolean (value is in arg)
            }
            else -> -1
        }
    }

    // ---- debug info ---------------------------------------------------------------

    private fun transformDebugInfo(dex: ByteArray, pos: Int, remap: IntArray, out: ByteArrayOutputStream): Int {
        var p = pos
        fun uleb(): Int? {
            val r = readUleb(dex, p) ?: return null
            p = r.second
            return r.first
        }
        fun sleb(): Int? {
            val r = readSleb(dex, p) ?: return null
            p = r.second
            return r.first
        }
        fun copyUleb(): Boolean {
            val v = uleb() ?: return false
            out.writeUleb(v)
            return true
        }
        fun remapP1(): Boolean {
            val v = uleb() ?: return false
            if (v == 0) {
                out.writeUleb(0)
                return true
            }
            val idx = v - 1
            if (idx !in remap.indices) return false
            out.writeUleb(remap[idx] + 1)
            return true
        }
        if (!copyUleb()) return -1 // line_start
        val params = uleb() ?: return -1
        out.writeUleb(params)
        repeat(params) { if (!remapP1()) return -1 }
        while (true) {
            if (p >= dex.size) return -1
            val op = dex[p].toInt() and 0xFF
            p++
            out.write(op)
            when (op) {
                0x00 -> return p // END_SEQUENCE
                0x01 -> if (!copyUleb()) return -1 // ADVANCE_PC
                0x02 -> {
                    val v = sleb() ?: return -1 // ADVANCE_LINE
                    out.writeSleb(v)
                }
                0x03 -> { // START_LOCAL reg, name, type
                    if (!copyUleb() || !remapP1() || !copyUleb()) return -1
                }
                0x04 -> { // START_LOCAL_EXTENDED reg, name, type, signature
                    if (!copyUleb() || !remapP1() || !copyUleb() || !remapP1()) return -1
                }
                0x05, 0x06 -> if (!copyUleb()) return -1 // END_LOCAL / RESTART_LOCAL
                0x07, 0x08 -> Unit // SET_PROLOGUE_END / SET_EPILOGUE_BEGIN
                0x09 -> if (!remapP1()) return -1 // SET_FILE
                in 0x0A..0xFF -> Unit // special opcodes carry no operands
                else -> return -1
            }
        }
    }

    // ---- code items -----------------------------------------------------------------

    private fun remapInstructions(out: ByteArray, insnsOff: Int, insnsSize: Int, remap: IntArray): Boolean {
        var i = 0
        while (i < insnsSize) {
            val unit = out.u16(insnsOff + 2 * i)
            val op = unit and 0xFF
            if (op == 0x00 && unit != 0) {
                // Payload pseudo-instructions.
                val width = when (unit) {
                    0x0100 -> { // packed-switch
                        if (i + 1 >= insnsSize) return false
                        4 + 2 * out.u16(insnsOff + 2 * (i + 1))
                    }
                    0x0200 -> { // sparse-switch
                        if (i + 1 >= insnsSize) return false
                        2 + 4 * out.u16(insnsOff + 2 * (i + 1))
                    }
                    0x0300 -> { // fill-array-data
                        if (i + 3 >= insnsSize) return false
                        val elemWidth = out.u16(insnsOff + 2 * (i + 1))
                        val size = out.i32(insnsOff + 2 * (i + 2)).toLong() and 0xFFFFFFFFL
                        4 + ((size * elemWidth + 1) / 2).toInt()
                    }
                    else -> return false
                }
                if (width <= 0 || i + width > insnsSize) return false
                i += width
                continue
            }
            val width = OPCODE_WIDTHS[op]
            if (width == 0 || i + width > insnsSize) return false
            when (op) {
                0x1A -> { // const-string, 16-bit index
                    val idx = out.u16(insnsOff + 2 * (i + 1))
                    if (idx !in remap.indices) return false
                    val newIdx = remap[idx]
                    if (newIdx > 0xFFFF) return false
                    out.put16(insnsOff + 2 * (i + 1), newIdx)
                }
                0x1B -> { // const-string/jumbo, 32-bit index
                    val idx = out.i32(insnsOff + 2 * (i + 1))
                    if (idx !in remap.indices) return false
                    out.put32(insnsOff + 2 * (i + 1), remap[idx])
                }
            }
            i += width
        }
        return i == insnsSize
    }

    private fun codeItemEnd(dex: ByteArray, pos: Int): Int? {
        if (pos.toLong() + 16 > dex.size) return null
        val triesSize = dex.u16(pos + 6)
        val insnsSize = dex.i32(pos + 12)
        if (insnsSize < 0) return null
        var p = pos + 16 + 2 * insnsSize
        if (p > dex.size) return null
        if (triesSize > 0) {
            p = align4(p)
            p += 8 * triesSize
            if (p > dex.size) return null
            val (handlers, afterCount) = readUleb(dex, p) ?: return null
            p = afterCount
            repeat(handlers) {
                val (size, afterSize) = readSleb(dex, p) ?: return null
                p = afterSize
                repeat(kotlin.math.abs(size)) {
                    p = readUleb(dex, p)?.second ?: return null
                    p = readUleb(dex, p)?.second ?: return null
                }
                if (size <= 0) p = readUleb(dex, p)?.second ?: return null
            }
        }
        return if (p <= dex.size) p else null
    }

    // ---- primitives -------------------------------------------------------------------

    private class Section(val type: Int, val count: Int, val off: Int)

    private fun align4(v: Int): Int = (v + 3) and 3.inv()

    private fun readUleb(b: ByteArray, pos: Int): Pair<Int, Int>? {
        var result = 0L
        var shift = 0
        var p = pos
        while (true) {
            if (p < 0 || p >= b.size || shift > 28) return null
            val byte = b[p].toInt() and 0xFF
            p++
            result = result or ((byte and 0x7F).toLong() shl shift)
            if (byte and 0x80 == 0) break
            shift += 7
        }
        if (result > Int.MAX_VALUE) return null
        return result.toInt() to p
    }

    private fun readSleb(b: ByteArray, pos: Int): Pair<Int, Int>? {
        var result = 0
        var shift = 0
        var p = pos
        while (true) {
            if (p < 0 || p >= b.size || shift > 28) return null
            val byte = b[p].toInt() and 0xFF
            p++
            result = result or ((byte and 0x7F) shl shift)
            shift += 7
            if (byte and 0x80 == 0) {
                if (shift < 32 && byte and 0x40 != 0) result = result or (-1 shl shift)
                break
            }
        }
        return result to p
    }

    private fun ByteArray.u16(off: Int): Int =
        (this[off].toInt() and 0xFF) or ((this[off + 1].toInt() and 0xFF) shl 8)

    private fun ByteArray.put16(off: Int, v: Int) {
        this[off] = v.toByte()
        this[off + 1] = (v shr 8).toByte()
    }

    private fun ByteArrayOutputStream.writeUleb(v: Int) {
        var value = v
        while (true) {
            val byte = value and 0x7F
            value = value ushr 7
            if (value == 0) {
                write(byte)
                return
            }
            write(byte or 0x80)
        }
    }

    private fun ByteArrayOutputStream.writeSleb(v: Int) {
        var value = v
        while (true) {
            val byte = value and 0x7F
            value = value shr 7
            val signBit = byte and 0x40 != 0
            if ((value == 0 && !signBit) || (value == -1 && signBit)) {
                write(byte)
                return
            }
            write(byte or 0x80)
        }
    }

    private fun ByteArrayOutputStream.write16(v: Int) {
        write(v and 0xFF)
        write((v shr 8) and 0xFF)
    }

    private fun ByteArrayOutputStream.write32(v: Int) {
        write(v and 0xFF)
        write((v shr 8) and 0xFF)
        write((v shr 16) and 0xFF)
        write((v shr 24) and 0xFF)
    }

    private companion object {
        const val HEADER_SIZE = 0x70
        const val NO_INDEX = -1
        const val FILE_SIZE = 0x20
        const val HEADER_SIZE_OFF = 0x24
        const val ENDIAN_TAG = 0x28
        const val MAP_OFF = 0x34
        const val STRING_IDS_SIZE = 0x38
        const val STRING_IDS_OFF = 0x3C
        const val TYPE_IDS_SIZE = 0x40
        const val TYPE_IDS_OFF = 0x44
        const val PROTO_IDS_SIZE = 0x48
        const val PROTO_IDS_OFF = 0x4C
        const val FIELD_IDS_SIZE = 0x50
        const val FIELD_IDS_OFF = 0x54
        const val METHOD_IDS_SIZE = 0x58
        const val METHOD_IDS_OFF = 0x5C
        const val CLASS_DEFS_SIZE = 0x60
        const val CLASS_DEFS_OFF = 0x64
        const val DATA_SIZE = 0x68
        const val DATA_OFF = 0x6C

        const val TYPE_MAP_LIST = 0x1000
        const val TYPE_ANNOTATION_SET = 0x1003
        const val TYPE_CODE_ITEM = 0x2001
        const val TYPE_STRING_DATA = 0x2002
        const val TYPE_DEBUG_INFO = 0x2003
        const val TYPE_ANNOTATION_ITEM = 0x2004
        const val TYPE_ENCODED_ARRAY = 0x2005
        const val TYPE_CALL_SITE_ID = 0x0007

        /** Instruction widths in 16-bit code units, by opcode; 0 = unused/invalid. */
        val OPCODE_WIDTHS = intArrayOf(
            1, 1, 2, 3, 1, 2, 3, 1, 2, 3, 1, 1, 1, 1, 1, 1,
            1, 1, 1, 2, 3, 2, 2, 3, 5, 2, 2, 3, 2, 1, 1, 2,
            2, 1, 2, 2, 3, 3, 3, 1, 1, 2, 3, 3, 3, 2, 2, 2,
            2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 0, 0,
            0, 0, 0, 0, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
            2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
            2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 3, 3,
            3, 3, 3, 1, 3, 3, 3, 3, 3, 0, 0, 1, 1, 1, 1, 1,
            1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
            2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
            2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
            1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
            1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
            2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
            2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 3, 3, 2, 2, 2,
            2, 2, 2, 0, 0, 0, 0, 0, 0, 0, 4, 4, 3, 3, 2, 2,
        )
    }
}
