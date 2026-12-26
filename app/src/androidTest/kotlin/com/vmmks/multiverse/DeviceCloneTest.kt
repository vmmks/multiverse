package com.vmmks.multiverse

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vmmks.multiverse.core.Apps
import com.vmmks.multiverse.core.IconFactory
import com.vmmks.multiverse.core.KeyManager
import mv.engine.CloneEngine
import mv.engine.CloneRequest
import mv.engine.dex.Dexlib2StringPatcher
import mv.engine.dex.FastDexStringPatcher
import mv.engine.sign.KeyBackup
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Runs the whole clone pipeline on the device (Android crypto, dexlib2 on ART). CI installs the result. */
@RunWith(AndroidJUnit4::class)
class DeviceCloneTest {
    @Test
    fun cloneInstalledApp() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val src = InstrumentationRegistry.getArguments().getString("source") ?: "com.v2ray.ang"
        val ai = Apps.info(ctx, src)
        assumeTrue("source app $src is not installed", ai != null)
        val out = File(ctx.filesDir, "device-clone").apply { deleteRecursively(); mkdirs() }
        val icon = IconFactory.render(Apps.icon(ctx, src), null, IconFactory.palette[1], 3, IconFactory.badgeColors[0])
        File(out, "icon-render.png").writeBytes(IconFactory.toPng(icon))
        val res = CloneEngine(FastDexStringPatcher(Dexlib2StringPatcher(ctx.cacheDir))).clone(
            CloneRequest(Apps.apkFiles(ai!!), "$src.dev", "Device Clone", IconFactory.toPng(icon), out),
            KeyManager.get(ctx),
        )
        assertTrue(res.outputApks.isNotEmpty() && res.outputApks.all { it.length() > 0 })

        val key = KeyManager.get(ctx)
        val back = KeyBackup.import(KeyManager.export(ctx, "1234".toCharArray()), "1234".toCharArray())
        assertArrayEquals(key.certificateDer, back.certificateDer)
    }
}
