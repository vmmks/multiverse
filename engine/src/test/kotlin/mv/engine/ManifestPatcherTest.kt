package mv.engine

import mv.engine.AxmlBuilder.Companion.attr
import mv.engine.AxmlBuilder.Companion.find
import mv.engine.AxmlBuilder.Companion.int
import mv.engine.AxmlBuilder.Companion.ref
import mv.engine.AxmlBuilder.Companion.str
import mv.engine.AxmlBuilder.Companion.value
import mv.engine.res.AxmlDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ManifestPatcherTest {
    private val classes = setOf(
        "com.v2ray.ang.AngApplication", "com.v2ray.ang.ui.MainActivity", "com.v2ray.ang.ui.SettingsActivity",
        "com.v2ray.ang.service.V2RayVpnService", "com.v2ray.ang.Receiver", "androidx.core.content.FileProvider",
    )

    private fun manifest(utf8: Boolean = true) = AxmlBuilder()
        .start("manifest", "package" to str("com.v2ray.ang"), "sharedUserId" to str("com.v2ray.shared"))
        .start("uses-sdk", "minSdkVersion" to int(21)).end("uses-sdk")
        .start("permission", "name" to str("com.v2ray.ang.permission.X")).end("permission")
        .start(
            "application", "label" to ref(0x7f0e0001), "icon" to ref(0x7f0c0000), "roundIcon" to ref(0x7f0c0001),
            "name" to str("com.v2ray.ang.AngApplication"),
        )
        .start("activity", "name" to str(".ui.MainActivity"), "label" to ref(0x7f0e0002))
        .start("intent-filter")
        .start("action", "name" to str("android.intent.action.MAIN")).end("action")
        .start("category", "name" to str("android.intent.category.LAUNCHER")).end("category")
        .end("intent-filter")
        .end("activity")
        .start("activity", "name" to str("com.v2ray.ang.ui.SettingsActivity"), "label" to ref(0x7f0e0003)).end("activity")
        .start(
            "service", "name" to str("com.v2ray.ang.service.V2RayVpnService"),
            "process" to str("com.v2ray.ang:RunSoLibV2RayDaemon"),
        ).end("service")
        .start(
            "provider", "name" to str("androidx.core.content.FileProvider"),
            "authorities" to str("com.v2ray.ang.cache;com.google.firebase.provider"),
        ).end("provider")
        .start("meta-data", "name" to str("firebase"), "value" to str("x")).end("meta-data")
        .start("receiver", "name" to str("Receiver")).end("receiver")
        .end("application")
        .end("manifest")
        .build(utf8)

    private fun patched(newPkg: String = "com.v2ray.ang.mv1", utf8: Boolean = true): Pair<ManifestPatcher.Result, AxmlDocument> {
        val r = ManifestPatcher.patch(manifest(utf8), newPkg, classes, "V2 کاری", isBase = true)
        return r to AxmlDocument.parse(r.bytes)
    }

    @Test fun readsPackage() = assertEquals("com.v2ray.ang", ManifestPatcher.readPackage(manifest()))

    @Test fun renamesPackageAndReportsFacts() {
        for (utf8 in listOf(true, false)) {
            val (r, doc) = patched(utf8 = utf8)
            assertEquals("com.v2ray.ang", r.oldPackage)
            assertEquals(setOf(0x7f0c0000, 0x7f0c0001), r.iconIds)
            assertEquals(21, r.minSdk)
            assertEquals("com.v2ray.ang.mv1", value(doc, find(doc, "manifest"), "package"))
            assertNull(attr(doc, find(doc, "manifest"), "sharedUserId"))
        }
    }

    @Test fun classNamesStayButRelativeNamesBecomeAbsolute() {
        val (_, doc) = patched()
        assertEquals("com.v2ray.ang.AngApplication", value(doc, find(doc, "application"), "name"))
        val main = find(doc, "activity") { value(doc, it, "name") == "com.v2ray.ang.ui.MainActivity" }
        assertEquals("com.v2ray.ang.ui.MainActivity", value(doc, main, "name"))
        assertEquals("com.v2ray.ang.Receiver", value(doc, find(doc, "receiver"), "name"))
        assertEquals("com.v2ray.ang.service.V2RayVpnService", value(doc, find(doc, "service"), "name"))
    }

    @Test fun packageDerivedStringsFollowTheNewPackageOnce() {
        val (_, doc) = patched()
        assertEquals("com.v2ray.ang.mv1.permission.X", value(doc, find(doc, "permission"), "name"))
        assertEquals("com.v2ray.ang.mv1:RunSoLibV2RayDaemon", value(doc, find(doc, "service"), "process"))
        assertEquals(
            "com.v2ray.ang.mv1.cache;com.google.firebase.provider.com.v2ray.ang.mv1",
            value(doc, find(doc, "provider"), "authorities"),
        )
        assertEquals("firebase", value(doc, find(doc, "meta-data"), "name"))
    }

    @Test fun unrelatedNewPackage() {
        val (_, doc) = patched(newPkg = "ir.clone.two")
        assertEquals("ir.clone.two", value(doc, find(doc, "manifest"), "package"))
        assertEquals("ir.clone.two.cache;com.google.firebase.provider.ir.clone.two", value(doc, find(doc, "provider"), "authorities"))
        assertEquals("com.v2ray.ang.ui.SettingsActivity", value(doc, find(doc, "activity") { value(doc, it, "name")!!.endsWith("Settings" + "Activity") }, "name"))
    }

    @Test fun labelOnApplicationAndLauncherOnly() {
        val (_, doc) = patched()
        assertEquals("V2 کاری", value(doc, find(doc, "application"), "label"))
        val main = find(doc, "activity") { value(doc, it, "name") == "com.v2ray.ang.ui.MainActivity" }
        assertEquals("V2 کاری", value(doc, main, "label"))
        val settings = find(doc, "activity") { value(doc, it, "name") == "com.v2ray.ang.ui.SettingsActivity" }
        val l = attr(doc, settings, "label")!!
        assertEquals(AxmlDocument.TYPE_REFERENCE, l.type)
        assertEquals(0x7f0e0003, l.data)
    }

    @Test fun splitManifestOnlyRenames() {
        val split = AxmlBuilder().start("manifest", "package" to str("com.v2ray.ang"), "split" to str("config.xxhdpi"))
            .start("application").end("application").end("manifest").build()
        val r = ManifestPatcher.patch(split, "x.y.z", emptySet(), "ignored", isBase = false)
        val doc = AxmlDocument.parse(r.bytes)
        assertEquals("x.y.z", value(doc, find(doc, "manifest"), "package"))
        assertEquals("config.xxhdpi", value(doc, find(doc, "manifest"), "split"))
        assertEquals(emptySet<Int>(), r.iconIds)
    }
}
