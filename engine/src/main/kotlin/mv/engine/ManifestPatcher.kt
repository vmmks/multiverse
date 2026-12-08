package mv.engine

import mv.engine.res.AxmlDocument
import mv.engine.res.AxmlDocument.Companion.TYPE_REFERENCE
import mv.engine.res.XmlAttr
import mv.engine.res.XmlEnd
import mv.engine.res.XmlStart

/** Rewrites a compiled AndroidManifest.xml for a clone. */
object ManifestPatcher {
    const val LABEL = 0x01010001
    const val ICON = 0x01010002
    const val NAME = 0x01010003
    const val AUTHORITIES = 0x01010018
    const val SHARED_USER_ID = 0x0101000b
    const val SHARED_USER_LABEL = 0x01010261
    const val MIN_SDK = 0x0101020c
    const val TARGET_ACTIVITY = 0x01010202
    const val BACKUP_AGENT = 0x0101027f
    const val PARENT_ACTIVITY = 0x010103a7
    const val ROUND_ICON = 0x0101052c

    private val COMPONENTS = setOf("application", "activity", "activity-alias", "service", "receiver", "provider", "instrumentation")
    private const val LAUNCHER = "android.intent.category.LAUNCHER"

    class Result(val bytes: ByteArray, val oldPackage: String, val iconIds: Set<Int>, val minSdk: Int)

    fun readPackage(manifest: ByteArray): String {
        val doc = AxmlDocument.parse(manifest)
        return doc.stringValue(packageAttr(doc, root(doc))) ?: error("manifest package is not a string")
    }

    /**
     * @param isBase base APK: also sets [label] on the application and launcher activities and reports icon ids.
     */
    fun patch(manifest: ByteArray, newPackage: String, classNames: Set<String>, label: String?, isBase: Boolean): Result {
        val doc = AxmlDocument.parse(manifest)
        val root = root(doc)
        val oldPkg = doc.stringValue(packageAttr(doc, root)) ?: error("manifest package is not a string")
        val rule = PackageRule(oldPkg, newPackage, classNames)
        val originalCount = doc.pool.size

        root.attrs.filter { doc.isAttr(it, SHARED_USER_ID, "sharedUserId") || doc.isAttr(it, SHARED_USER_LABEL, "sharedUserLabel") }
            .forEach { doc.removeAttr(root, it) }

        var minSdk = 1
        val stack = ArrayList<XmlStart>()
        val launchers = LinkedHashSet<XmlStart>()
        for (n in doc.nodes) {
            when (n) {
                is XmlStart -> {
                    val tag = doc.tag(n)
                    for (a in n.attrs) {
                        when {
                            tag in COMPONENTS && doc.isAttr(a, NAME, "name") -> absolutize(doc, a, oldPkg)
                            doc.isAttr(a, TARGET_ACTIVITY, "targetActivity") ||
                                doc.isAttr(a, BACKUP_AGENT, "backupAgent") ||
                                doc.isAttr(a, PARENT_ACTIVITY, "parentActivityName") -> absolutize(doc, a, oldPkg)
                            doc.isAttr(a, AUTHORITIES, "authorities") -> doc.stringValue(a)?.let { v ->
                                doc.setString(a, v.split(';').joinToString(";") { part ->
                                    rule.map(part) ?: if (part.isEmpty() || part.startsWith(newPackage)) part else "$part.$newPackage"
                                })
                            }
                        }
                    }
                    if (tag == "uses-sdk") {
                        n.attrs.firstOrNull { doc.isAttr(it, MIN_SDK, "minSdkVersion") }?.let {
                            minSdk = if (it.type in 0x10..0x1f) it.data else 10000
                        }
                    }
                    if (tag == "category" && stack.size >= 2 && doc.tag(stack.last()) == "intent-filter") {
                        val v = n.attrs.firstOrNull { doc.isAttr(it, NAME, "name") }?.let { doc.stringValue(it) }
                        val owner = stack[stack.size - 2]
                        if (v == LAUNCHER && doc.tag(owner) in setOf("activity", "activity-alias")) launchers.add(owner)
                    }
                    stack.add(n)
                }
                is XmlEnd -> if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
                else -> Unit
            }
        }

        val iconIds = LinkedHashSet<Int>()
        if (isBase) {
            val app = doc.nodes.firstOrNull { it is XmlStart && doc.tag(it) == "application" } as XmlStart?
            for (e in listOfNotNull(app) + launchers) {
                for (a in e.attrs) {
                    if (label != null && doc.isAttr(a, LABEL, "label")) doc.setString(a, label)
                    val isIcon = doc.isAttr(a, ICON, "icon") || doc.isAttr(a, ROUND_ICON, "roundIcon")
                    if (isIcon && a.type == TYPE_REFERENCE && a.data != 0) iconIds.add(a.data)
                }
            }
        }

        for (i in 0 until originalCount) rule.map(doc.pool[i])?.let { doc.pool[i] = it }
        return Result(doc.toByteArray(), oldPkg, iconIds, minSdk)
    }

    private fun root(doc: AxmlDocument): XmlStart =
        doc.nodes.firstOrNull { it is XmlStart } as XmlStart? ?: error("manifest has no root element")

    private fun packageAttr(doc: AxmlDocument, root: XmlStart): XmlAttr =
        root.attrs.firstOrNull { doc.attrResId(it) == 0 && doc.attrName(it) == "package" } ?: error("manifest has no package")

    private fun absolutize(doc: AxmlDocument, a: XmlAttr, oldPkg: String) {
        val v = doc.stringValue(a) ?: return
        val abs = when {
            v.startsWith(".") -> oldPkg + v
            v.isNotEmpty() && !v.contains('.') -> "$oldPkg.$v"
            else -> return
        }
        doc.setString(a, abs)
    }
}
