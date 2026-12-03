package com.pluone7.rtlsdrtoolkit.ui

import android.graphics.Bitmap
import android.graphics.Color

/** Scrolling waterfall backed by a bitmap: newest row at the top. */
class Waterfall(private val width: Int, private val height: Int = 160) {
    val bitmap: Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val pixels = IntArray(width * height)
    var minDb = -90f
    var maxDb = -10f

    @Synchronized
    fun push(db: FloatArray) {
        System.arraycopy(pixels, 0, pixels, width, width * (height - 1))
        for (x in 0 until width) {
            val v = db[(x * db.size / width).coerceAtMost(db.size - 1)]
            pixels[x] = color(((v - minDb) / (maxDb - minDb)).coerceIn(0f, 1f))
        }
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
    }

    private fun color(t: Float): Int {
        // black -> blue -> cyan -> yellow -> red
        val h = (1f - t) * 240f
        return Color.HSVToColor(floatArrayOf(h, 1f, 0.15f + 0.85f * t))
    }
}
