package com.facesorter.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object Sharp {
    /**
     * Laplacian variance of an image (typically a face cut at full resolution) shown at a fixed size,
     * so faces from different photos can be compared. Higher = crisper.
     */
    fun atSize(img: Rgb, size: Int = 160): Float {
        val s = size.toFloat() / max(img.w, img.h)
        val w = max(3, (img.w * s).roundToInt()); val h = max(3, (img.h * s).roundToInt())
        val g = FloatArray(w * h)
        val sx = img.w.toFloat() / w; val sy = img.h.toFloat() / h
        for (y in 0 until h) {
            val y0 = (y * sy).toInt().coerceIn(0, img.h - 1)
            val y1 = max(y0 + 1, ((y + 1) * sy).toInt()).coerceAtMost(img.h)
            for (x in 0 until w) {
                val x0 = (x * sx).toInt().coerceIn(0, img.w - 1)
                val x1 = max(x0 + 1, ((x + 1) * sx).toInt()).coerceAtMost(img.w)
                var sum = 0f
                for (yy in y0 until y1) for (xx in x0 until x1) sum += 0.299f * img.r(xx, yy) + 0.587f * img.g(xx, yy) + 0.114f * img.b(xx, yy)
                g[y * w + x] = sum / ((y1 - y0) * (x1 - x0))
            }
        }
        if (img.w < w || img.h < h) smooth(g, w, h)          // enlarged tiny face: nearest copies must not look "sharp"
        var n = 0; var mean = 0.0; var sq = 0.0
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val v = (g[i - 1] + g[i + 1] + g[i - w] + g[i + w] - 4 * g[i]).toDouble()
            mean += v; sq += v * v; n++
        }
        val m = mean / max(1, n)
        return (sq / max(1, n) - m * m).toFloat()
    }

    private fun smooth(g: FloatArray, w: Int, h: Int) {
        val c = g.copyOf()
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0f; var n = 0
            for (yy in max(0, y - 1)..min(h - 1, y + 1)) for (xx in max(0, x - 1)..min(w - 1, x + 1)) { sum += c[yy * w + xx]; n++ }
            g[y * w + x] = sum / n
        }
    }
}
