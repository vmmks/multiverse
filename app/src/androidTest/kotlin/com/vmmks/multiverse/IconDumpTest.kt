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
            // Diagnostics: which drawable, and the raw bytes of the icon file the framework picked.
            val ai = ctx.packageManager.getApplicationInfo(p, 0)
            val res = ctx.packageManager.getResourcesForApplication(ai)
            val info = StringBuilder("$p drawable=${d.javaClass.name} ${d.intrinsicWidth}x${d.intrinsicHeight} icon=0x${Integer.toHexString(ai.icon)}")
            runCatching {
                val raw = res.openRawResource(ai.icon).use { it.readBytes() }
                File(out, "$p.raw.png").writeBytes(raw)
                val tv = android.util.TypedValue()
                res.getValue(ai.icon, tv, true)
                info.append(" file=${tv.string} bytes=${raw.size}")
                val bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size)
                info.append(" decoded=${bmp?.width}x${bmp?.height} cfg=${bmp?.config} alpha=${bmp?.hasAlpha()} px=${bmp?.getPixel(96, 96)?.let { Integer.toHexString(it) }}")
            }.onFailure { info.append(" rawErr=$it") }
            android.util.Log.i("IconDump", info.toString())
            File(out, "$p.txt").writeText(info.toString())
        }
    }
}
