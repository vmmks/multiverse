package mv.engine

import mv.engine.res.ByteBuilder
import mv.engine.res.StringPool
import mv.engine.res.i32
import mv.engine.res.u16
import org.junit.Assert.assertEquals
import org.junit.Test

class ArscPatcherTest {
    /** entry value: (dataType, data) or null for no entry; compact entries when [compact]. */
    private fun typeChunk(typeId: Int, density: Int, values: List<Pair<Int, Int>?>, mode: String = "dense"): ByteArray {
        val configSize = 64
        val headerSize = 20 + configSize
        val entries = ByteBuilder()
        val offsets = ArrayList<Int>()
        values.forEachIndexed { i, v ->
            if (v == null) { offsets.add(-1); return@forEachIndexed }
            offsets.add(entries.size)
            if (mode == "compact") {
                entries.u16(i).u16((v.first shl 8) or 0x08).u32(v.second)
            } else {
                entries.u16(8).u16(0).u32(i)
                entries.u16(8).u8(0).u8(v.first).u32(v.second)
            }
        }
        val offs = ByteBuilder()
        var count = values.size
        var flags = 0
        when (mode) {
            "sparse" -> {
                flags = 0x01
                val present = offsets.withIndex().filter { it.value >= 0 }
                count = present.size
                present.forEach { offs.u16(it.index).u16(it.value / 4) }
            }
            "offset16" -> { flags = 0x02; offsets.forEach { offs.u16(if (it < 0) 0xFFFF else it / 4) }; offs.pad4() }
            else -> offsets.forEach { offs.u32(it) }
        }
        val entriesStart = headerSize + offs.size
        val b = ByteBuilder()
        b.u16(0x0201).u16(headerSize).u32(entriesStart + entries.size)
        b.u8(typeId).u8(flags).u16(0).u32(count).u32(entriesStart)
        val config = ByteArray(configSize)
        config[0] = configSize.toByte()
        config[14] = (density and 0xFF).toByte(); config[15] = (density shr 8).toByte()
        b.bytes(config)
        b.bytes(offs.toByteArray())
        b.bytes(entries.toByteArray())
        return b.toByteArray()
    }

    private fun table(pool: List<String>, pkgName: String, types: List<ByteArray>): ByteArray {
        val typeStrings = StringPool.create(listOf("drawable", "string", "x", "x", "x", "x", "x", "x", "x", "x", "x", "mipmap"), false).toByteArray()
        val keyStrings = StringPool.create(listOf("ic_launcher", "ic_launcher_round", "other"), true).toByteArray()
        val pk = ByteBuilder()
        val headerSize = 288
        pk.u16(0x0200).u16(headerSize).u32(0)
        pk.u32(0x7f)
        for (i in 0 until 128) pk.u16(if (i < pkgName.length) pkgName[i].code else 0)
        pk.u32(headerSize).u32(0).u32(headerSize + typeStrings.size).u32(0).u32(0)
        pk.bytes(typeStrings).bytes(keyStrings)
        types.forEach { pk.bytes(it) }
        pk.set32(4, pk.size)
        val gp = StringPool.create(pool, true).toByteArray()
        val t = ByteBuilder()
        t.u16(0x0002).u16(12).u32(0).u32(1)
        t.bytes(gp).bytes(pk.toByteArray())
        t.set32(4, t.size)
        return t.toByteArray()
    }

    private val pool = listOf(
        "res/mipmap-xxhdpi/ic_launcher.png", "res/mipmap-anydpi-v26/ic_launcher.xml",
        "res/other.png", "com.v2ray.ang.provider", "hello",
    )

    fun build(mode: String) = table(
        pool, "com.v2ray.ang",
        listOf(
            // mipmap (type 0x0c): entry0 = icon, entry1 = round icon -> reference to entry0, entry2 = other
            typeChunk(0x0c, 480, listOf(3 to 0, 1 to 0x7f0c0000, 3 to 2), mode),
            typeChunk(0x0c, 0xFFFE, listOf(3 to 1, null, null), mode),
            typeChunk(0x02, 0, listOf(3 to 3, 3 to 4), mode),
        ),
    )

    private fun patchedPool(bytes: ByteArray): StringPool = StringPool.parse(bytes, bytes.u16(2))

    private fun pkgName(bytes: ByteArray): String {
        val gpSize = bytes.i32(12 + 4)
        val pk = 12 + gpSize
        return (0 until 128).map { bytes.u16(pk + 12 + 2 * it) }.takeWhile { it != 0 }.map { it.toChar() }.joinToString("")
    }

    @Test fun iconFilesRenamedInEveryLayout() {
        for (mode in listOf("dense", "sparse", "offset16", "compact")) {
            val rule = PackageRule("com.v2ray.ang", "com.v2ray.ang.mv3", emptySet())
            val r = ArscPatcher.patch(build(mode), rule, setOf(0x7f0c0001))
            assertEquals(mode, listOf("res/mv/ic0.png", "res/mv/ic1.png"), r.iconPaths)
            val gp = patchedPool(r.bytes)
            assertEquals(mode, "res/mv/ic0.png", gp[0])
            assertEquals(mode, "res/mv/ic1.png", gp[1])
            assertEquals(mode, "res/other.png", gp[2])
            assertEquals(mode, "com.v2ray.ang.mv3.provider", gp[3])
            assertEquals(mode, "hello", gp[4])
            assertEquals(mode, "com.v2ray.ang.mv3", pkgName(r.bytes))
            assertEquals(mode, r.bytes.size, r.bytes.i32(4))
            assertEquals(mode, listOf(480, 640, 0), typeDensities(r.bytes))
        }
    }

    /** Density of each type chunk, in order. */
    private fun typeDensities(b: ByteArray): List<Int> {
        val pk = 12 + b.i32(12 + 4)
        val out = ArrayList<Int>()
        var c = pk + b.u16(pk + 2)
        while (c < pk + b.i32(pk + 4)) {
            if (b.u16(c) == 0x0201) out.add(b.u16(c + 34))
            c += b.i32(c + 4)
        }
        return out
    }

    @Test fun noIconsLeavesPathsAlone() {
        val r = ArscPatcher.patch(build("dense"), PackageRule("com.v2ray.ang", "a.b", emptySet()), emptySet())
        assertEquals(emptyList<String>(), r.iconPaths)
        assertEquals("res/mipmap-xxhdpi/ic_launcher.png", patchedPool(r.bytes)[0])
        assertEquals("a.b", pkgName(r.bytes))
        assertEquals(listOf(480, 0xFFFE, 0), typeDensities(r.bytes))
    }
}
