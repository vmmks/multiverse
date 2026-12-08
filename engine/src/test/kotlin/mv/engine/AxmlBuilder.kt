package mv.engine

import mv.engine.res.AxmlDocument
import mv.engine.res.StringPool
import mv.engine.res.XmlAttr
import mv.engine.res.XmlEnd
import mv.engine.res.XmlNode
import mv.engine.res.XmlRaw
import mv.engine.res.XmlStart

/** Builds small compiled-XML documents for tests, laid out like aapt2 output. */
class AxmlBuilder {
    private val mapped = listOf(
        "label" to 0x01010001, "icon" to 0x01010002, "name" to 0x01010003, "process" to 0x01010011,
        "authorities" to 0x01010018, "value" to 0x01010024, "sharedUserId" to 0x0101000b,
        "minSdkVersion" to 0x0101020c, "targetActivity" to 0x01010202, "roundIcon" to 0x0101052c,
    )
    private val strings = ArrayList<String>(mapped.map { it.first })
    private val nodes = ArrayList<XmlNode>()
    private val androidNs = s("http://schemas.android.com/apk/res/android")

    fun s(x: String): Int {
        val i = strings.indexOf(x)
        if (i >= 0) return i
        strings.add(x)
        return strings.size - 1
    }

    sealed class V {
        class Str(val v: String) : V()
        class Ref(val id: Int) : V()
        class Num(val v: Int) : V()
    }

    fun start(tag: String, vararg attrs: Pair<String, V>): AxmlBuilder {
        val list = attrs.map { (n, v) ->
            val ns = if (n == "package") -1 else androidNs
            when (v) {
                is V.Str -> XmlAttr(ns, s(n), s(v.v), AxmlDocument.TYPE_STRING, s(v.v))
                is V.Ref -> XmlAttr(ns, s(n), -1, AxmlDocument.TYPE_REFERENCE, v.id)
                is V.Num -> XmlAttr(ns, s(n), -1, AxmlDocument.TYPE_INT_DEC, v.v)
            }
        }.toMutableList()
        nodes.add(XmlStart(1, -1, -1, s(tag), list))
        return this
    }

    fun end(tag: String): AxmlBuilder { nodes.add(XmlEnd(1, -1, -1, s(tag))); return this }

    fun build(utf8: Boolean = true): ByteArray {
        val nsStart = mv.engine.res.ByteBuilder().u16(0x0100).u16(16).u32(24).u32(1).u32(-1).u32(s("android")).u32(androidNs).toByteArray()
        val nsEnd = mv.engine.res.ByteBuilder().u16(0x0101).u16(16).u32(24).u32(1).u32(-1).u32(s("android")).u32(androidNs).toByteArray()
        val all = ArrayList<XmlNode>()
        all.add(XmlRaw(nsStart)); all.addAll(nodes); all.add(XmlRaw(nsEnd))
        val doc = AxmlDocument(StringPool.create(strings, utf8), mapped.map { it.second }.toIntArray(), all)
        return doc.toByteArray()
    }

    companion object {
        fun str(v: String) = V.Str(v)
        fun ref(id: Int) = V.Ref(id)
        fun int(v: Int) = V.Num(v)

        /** Finds the first element [tag] whose android:name (or any attr) satisfies [where]. */
        fun find(doc: AxmlDocument, tag: String, where: (XmlStart) -> Boolean = { true }): XmlStart =
            doc.nodes.filterIsInstance<XmlStart>().first { doc.tag(it) == tag && where(it) }

        fun attr(doc: AxmlDocument, e: XmlStart, name: String): XmlAttr? = e.attrs.firstOrNull { doc.attrName(it) == name }
        fun value(doc: AxmlDocument, e: XmlStart, name: String): String? = attr(doc, e, name)?.let { doc.stringValue(it) }
    }
}
