package com.vmmks.multiverse.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import java.io.ByteArrayOutputStream

/** Draws clone icons: original icon, colored plate or custom picture, plus an optional round badge. */
object IconFactory {
    const val SIZE = 192

    /** Default plate colors; copy n gets color n. */
    val palette: List<Int> = listOf(
        0xFF7F77DD, 0xFF1D9E75, 0xFF378ADD, 0xFFD85A30, 0xFFD4537E,
        0xFFBA7517, 0xFF639922, 0xFF0F6E56, 0xFF993556, 0xFF5F5E5A,
    ).map { it.toInt() }

    val badgeColors: List<Int> = listOf(0xFFD85A30, 0xFFE24B4A, 0xFF534AB7, 0xFF1D9E75, 0xFF378ADD, 0xFF2C2C2A).map { it.toInt() }

    fun render(source: Drawable?, custom: Bitmap?, color: Int?, badge: Int?, badgeColor: Int, size: Int = SIZE): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val radius = size * 0.22f
        val full = RectF(0f, 0f, size.toFloat(), size.toFloat())
        when {
            custom != null -> {
                val clip = Path().apply { addRoundRect(full, radius, radius, Path.Direction.CW) }
                c.save()
                c.clipPath(clip)
                val s = maxOf(size.toFloat() / custom.width, size.toFloat() / custom.height)
                val w = custom.width * s
                val h = custom.height * s
                val dst = RectF((size - w) / 2, (size - h) / 2, (size + w) / 2, (size + h) / 2)
                c.drawBitmap(custom, null, dst, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
                c.restore()
            }
            color != null -> {
                c.drawRoundRect(full, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
                source?.let { drawDrawable(c, it, (size * 0.17f).toInt(), size) }
            }
            else -> source?.let { drawDrawable(c, it, 0, size) }
        }
        if (badge != null) drawBadge(c, badge, badgeColor, size)
        return bmp
    }

    private fun drawDrawable(c: Canvas, d: Drawable, inset: Int, size: Int) {
        val old = Rect(d.bounds)
        d.setBounds(inset, inset, size - inset, size - inset)
        d.draw(c)
        d.bounds = old
    }

    /** Circle with the number in the middle, at the top-left corner (launchers put their own dots top-right). */
    private fun drawBadge(c: Canvas, n: Int, badgeColor: Int, size: Int) {
        val d = size * 0.44f
        val r = d / 2
        val cx = r + size * 0.01f
        val cy = r + size * 0.01f
        c.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = badgeColor })
        c.drawCircle(cx, cy, r - size * 0.012f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = size * 0.024f
        })
        val text = n.toString()
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            textSize = d * if (text.length > 1) 0.46f else 0.58f
        }
        val fm = p.fontMetrics
        c.drawText(text, cx, cy - (fm.ascent + fm.descent) / 2, p)
    }

    fun toPng(b: Bitmap): ByteArray = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
}
