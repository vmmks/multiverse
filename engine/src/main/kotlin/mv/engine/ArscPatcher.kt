package mv.engine

import mv.engine.res.ByteBuilder
import mv.engine.res.StringPool
import mv.engine.res.i32
import mv.engine.res.put16
import mv.engine.res.u16
import mv.engine.res.u8

/**
 * Rewrites resources.arsc for a clone: renames the package chunk, applies the package rule to the
 * global string pool, and points every file of the launcher icon resources at new PNG paths.
 */
object ArscPatcher {
    private const val TABLE = 0x0002
    private const val STRING_POOL = 0x0001
    private const val PACKAGE = 0x0200
    private const val TYPE = 0x0201

    private const val TYPE_REFERENCE = 0x01
    private const val TYPE_STRING = 0x03
    private const val TYPE_DYNAMIC_REFERENCE = 0x07

    /** Offset of ResTable_config.density inside a type chunk (header 20 bytes + 14 into the config). */
    private const val DENSITY = 34
    private const val DENSITY_ANY = 0xFFFE
    /** Icons are rendered at 192 px, i.e. 48 dp at xxxhdpi. */
    const val ICON_DENSITY = 640

    class Result(val bytes: ByteArray, val iconPaths: List<String>)

    fun patch(arsc: ByteArray, rule: PackageRule, iconIds: Set<Int>, iconPathPrefix: String = "res/mv/ic"): Result {
        require(arsc.u16(0) == TABLE) { "not a resources table" }
        val headerSize = arsc.u16(2)
        val total = minOf(arsc.i32(4), arsc.size)
        var pool: StringPool? = null
        val others = ArrayList<IntArray>() // [start, size] of chunks after the global pool
        val packages = ArrayList<Int>()
        var p = headerSize
        while (p + 8 <= total) {
            val size = arsc.i32(p + 4)
            if (size < 8 || p + size > total) break
            when {
                arsc.u16(p) == STRING_POOL && pool == null -> pool = StringPool.parse(arsc, p)
                else -> {
                    others.add(intArrayOf(p, size))
                    if (arsc.u16(p) == PACKAGE) packages.add(p)
                }
            }
            p += size
        }
        val gp = requireNotNull(pool) { "resources table without string pool" }

        val iconIdx = LinkedHashSet<Int>()
        val anyDensityChunks = HashSet<Int>()
        val visited = HashSet<Int>()
        fun collect(id: Int, depth: Int) {
            if (depth > 8 || !visited.add(id)) return
            for ((type, data, chunk) in valuesOf(arsc, packages, id)) {
                when (type) {
                    TYPE_STRING -> if (data in 0 until gp.size) {
                        iconIdx.add(data)
                        if (arsc.u16(chunk + DENSITY) == DENSITY_ANY) anyDensityChunks.add(chunk)
                    }
                    TYPE_REFERENCE, TYPE_DYNAMIC_REFERENCE -> if (data != 0) collect(data, depth + 1)
                }
            }
        }
        iconIds.forEach { collect(it, 0) }

        for (i in 0 until gp.size) if (i !in iconIdx) rule.map(gp[i])?.let { gp[i] = it }
        val paths = ArrayList<String>()
        iconIdx.forEachIndexed { k, idx ->
            val path = "$iconPathPrefix$k.png"
            gp[idx] = path
            paths.add(path)
        }

        val out = ByteBuilder(arsc.size + 1024)
        out.bytes(arsc, 0, headerSize)
        out.bytes(gp.toByteArray())
        for ((start, size) in others) {
            val chunk = arsc.copyOfRange(start, start + size)
            if (chunk.u16(0) == PACKAGE) renamePackage(chunk, rule)
            // A PNG in an "anydpi" configuration is scaled as if its density were 65534 dpi (it shows
            // as a 1x1 smear). Give those configurations the density the icon PNG is drawn for.
            for (c in anyDensityChunks) if (c in start until start + size) chunk.put16(c - start + DENSITY, ICON_DENSITY)
            out.bytes(chunk)
        }
        out.set32(4, out.size)
        return Result(out.toByteArray(), paths)
    }

    private fun renamePackage(chunk: ByteArray, rule: PackageRule) {
        val sb = StringBuilder()
        for (i in 0 until 128) {
            val c = chunk.u16(12 + 2 * i)
            if (c == 0) break
            sb.append(c.toChar())
        }
        val mapped = rule.map(sb.toString()) ?: return
        require(mapped.length <= 127) { "package name too long" }
        for (i in 0 until 128) chunk.put16(12 + 2 * i, if (i < mapped.length) mapped[i].code else 0)
    }

    /** All (dataType, data) values of resource [id] across every configuration. */
    internal fun valuesOf(b: ByteArray, packages: List<Int>, id: Int): List<Triple<Int, Int, Int>> {
        val pkgId = id ushr 24
        val typeId = (id ushr 16) and 0xFF
        val entry = id and 0xFFFF
        val res = ArrayList<Triple<Int, Int, Int>>()
        for (pk in packages) {
            if (b.i32(pk + 8) != pkgId) continue
            val end = pk + b.i32(pk + 4)
            var c = pk + b.u16(pk + 2)
            while (c + 8 <= end) {
                val size = b.i32(c + 4)
                if (size < 8 || c + size > end) break
                if (b.u16(c) == TYPE && b.u8(c + 8) == typeId) entryValue(b, c, entry)?.let { res.add(Triple(it.first, it.second, c)) }
                c += size
            }
        }
        return res
    }

    private fun entryValue(b: ByteArray, c: Int, entryIdx: Int): Pair<Int, Int>? {
        val headerSize = b.u16(c + 2)
        val flags = b.u8(c + 9)
        val count = b.i32(c + 12)
        val entriesStart = b.i32(c + 16)
        val offs = c + headerSize
        val off = when {
            flags and 0x01 != 0 -> {
                var r = -1
                for (i in 0 until count) if (b.u16(offs + 4 * i) == entryIdx) { r = b.u16(offs + 4 * i + 2) * 4; break }
                r
            }
            entryIdx >= count -> -1
            flags and 0x02 != 0 -> b.u16(offs + 2 * entryIdx).let { if (it == 0xFFFF) -1 else it * 4 }
            else -> b.i32(offs + 4 * entryIdx)
        }
        if (off < 0) return null
        val e = c + entriesStart + off
        val eflags = b.u16(e + 2)
        if (eflags and 0x08 != 0) return (eflags ushr 8) to b.i32(e + 4)
        if (eflags and 0x01 != 0) return null
        val v = e + b.u16(e)
        return b.u8(v + 3) to b.i32(v + 4)
    }
}
