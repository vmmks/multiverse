package mv.engine.res

/** Compiled (binary) Android XML: string pool, resource map and a flat list of nodes. */
class AxmlDocument(
    val pool: StringPool,
    var resMap: IntArray,
    val nodes: MutableList<XmlNode>,
) {
    fun attrResId(a: XmlAttr): Int = if (a.name in resMap.indices) resMap[a.name] else 0
    fun attrName(a: XmlAttr): String = pool[a.name]
    fun tag(e: XmlStart): String = pool[e.name]

    /** True when [a] is the attribute with resource id [id], or (unmapped) has the plain [name]. */
    fun isAttr(a: XmlAttr, id: Int, name: String): Boolean {
        val rid = attrResId(a)
        return if (rid != 0) rid == id else attrName(a) == name
    }

    fun stringValue(a: XmlAttr): String? = when {
        a.type == TYPE_STRING && a.data in 0 until pool.size -> pool[a.data]
        a.rawValue in 0 until pool.size -> pool[a.rawValue]
        else -> null
    }

    /** Points [a] at a newly appended string. */
    fun setString(a: XmlAttr, s: String) {
        val idx = pool.add(s)
        a.rawValue = idx
        a.type = TYPE_STRING
        a.data = idx
    }

    fun removeAttr(e: XmlStart, a: XmlAttr) {
        val pos = e.attrs.indexOf(a)
        if (pos < 0) return
        e.attrs.removeAt(pos)
        val oneBased = pos + 1
        fun fix(i: Int) = when {
            i == oneBased -> 0
            i > oneBased -> i - 1
            else -> i
        }
        e.idIndex = fix(e.idIndex)
        e.classIndex = fix(e.classIndex)
        e.styleIndex = fix(e.styleIndex)
    }

    fun toByteArray(): ByteArray {
        val body = ByteBuilder(4096)
        body.bytes(pool.toByteArray())
        if (resMap.isNotEmpty()) {
            body.u16(RES_MAP).u16(8).u32(8 + 4 * resMap.size)
            resMap.forEach { body.u32(it) }
        }
        for (n in nodes) {
            when (n) {
                is XmlStart -> {
                    body.u16(START_ELEMENT).u16(16).u32(16 + 20 + 20 * n.attrs.size)
                    body.u32(n.line).u32(n.comment)
                    body.u32(n.ns).u32(n.name).u16(20).u16(20).u16(n.attrs.size)
                    body.u16(n.idIndex).u16(n.classIndex).u16(n.styleIndex)
                    for (a in n.attrs) {
                        body.u32(a.ns).u32(a.name).u32(a.rawValue)
                        body.u16(8).u8(0).u8(a.type).u32(a.data)
                    }
                }
                is XmlEnd -> {
                    body.u16(END_ELEMENT).u16(16).u32(24)
                    body.u32(n.line).u32(n.comment).u32(n.ns).u32(n.name)
                }
                is XmlRaw -> body.bytes(n.bytes)
            }
        }
        val out = ByteBuilder(body.size + 8)
        out.u16(XML).u16(8).u32(body.size + 8)
        out.bytes(body.toByteArray())
        return out.toByteArray()
    }

    companion object {
        const val XML = 0x0003
        const val STRING_POOL = 0x0001
        const val RES_MAP = 0x0180
        const val START_NS = 0x0100
        const val END_NS = 0x0101
        const val START_ELEMENT = 0x0102
        const val END_ELEMENT = 0x0103

        const val TYPE_NULL = 0x00
        const val TYPE_REFERENCE = 0x01
        const val TYPE_STRING = 0x03
        const val TYPE_INT_DEC = 0x10
        const val TYPE_INT_BOOLEAN = 0x12

        fun isBinaryXml(b: ByteArray): Boolean = b.size >= 8 && b.u16(0) == XML && b.u16(2) == 8

        fun parse(b: ByteArray): AxmlDocument {
            require(isBinaryXml(b)) { "not binary XML" }
            val end = minOf(b.i32(4), b.size)
            var p = b.u16(2)
            var pool: StringPool? = null
            var resMap = IntArray(0)
            val nodes = ArrayList<XmlNode>()
            while (p + 8 <= end) {
                val type = b.u16(p)
                val headerSize = b.u16(p + 2)
                val size = b.i32(p + 4)
                if (size < 8 || p + size > end) break
                when (type) {
                    STRING_POOL -> if (pool == null) pool = StringPool.parse(b, p)
                    RES_MAP -> resMap = IntArray((size - headerSize) / 4) { b.i32(p + headerSize + 4 * it) }
                    START_ELEMENT -> {
                        val x = p + headerSize
                        val attrStart = b.u16(x + 8)
                        val attrSize = b.u16(x + 10)
                        val count = b.u16(x + 12)
                        val attrs = ArrayList<XmlAttr>(count)
                        for (i in 0 until count) {
                            val a = x + attrStart + i * attrSize
                            attrs.add(XmlAttr(b.i32(a), b.i32(a + 4), b.i32(a + 8), b.u8(a + 15), b.i32(a + 16)))
                        }
                        nodes.add(
                            XmlStart(
                                b.i32(p + 8), b.i32(p + 12), b.i32(x), b.i32(x + 4), attrs,
                                b.u16(x + 14), b.u16(x + 16), b.u16(x + 18),
                            )
                        )
                    }
                    END_ELEMENT -> {
                        val x = p + headerSize
                        nodes.add(XmlEnd(b.i32(p + 8), b.i32(p + 12), b.i32(x), b.i32(x + 4)))
                    }
                    else -> nodes.add(XmlRaw(b.copyOfRange(p, p + size)))
                }
                p += size
            }
            return AxmlDocument(requireNotNull(pool) { "binary XML without string pool" }, resMap, nodes)
        }
    }
}

sealed class XmlNode

class XmlStart(
    var line: Int, var comment: Int, var ns: Int, var name: Int,
    val attrs: MutableList<XmlAttr>, var idIndex: Int = 0, var classIndex: Int = 0, var styleIndex: Int = 0,
) : XmlNode()

class XmlEnd(var line: Int, var comment: Int, var ns: Int, var name: Int) : XmlNode()

class XmlRaw(val bytes: ByteArray) : XmlNode()

class XmlAttr(var ns: Int, var name: Int, var rawValue: Int, var type: Int, var data: Int)
