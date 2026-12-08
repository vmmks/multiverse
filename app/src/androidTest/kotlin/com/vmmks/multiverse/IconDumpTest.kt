package com.vmmks.multiverse

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Saves the launcher icons of the packages in argument "pkgs" as PNGs, so CI can show them. */
@RunWith(AndroidJUnit4::class)
class IconDumpTest {
    @Test
    fun dumpIcons() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val pkgs = InstrumentationRegistry.getArguments().getString("pkgs")?.split(',') ?: return
        val out = File(ctx.filesDir, "icons-dump").apply { deleteRecursively(); mkdirs() }
        for (p in pkgs) {
            val d = runCatching { ctx.packageManager.getApplicationIcon(p) }.getOrNull() ?: continue
            val b = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, 192, 192)
            d.draw(Canvas(b))
            File(out, "$p.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
