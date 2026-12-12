package com.facesorter.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class Box(val l: Float, val t: Float, val r: Float, val b: Float)
class Crop(val l: Int, val t: Int, val w: Int, val h: Int)

/** Pure geometry for DP / Status / Post crops, so it can be tested on a PC. */
object SmartCrop {
    /**
     * Largest window with the given width/height ratio that keeps every face, with some room around.
     * Returns null when the faces cannot all fit (then the whole photo should be shown instead of cutting someone).
     */
    fun frame(w: Int, h: Int, faces: List<Box>, ratio: Float): Crop? {
        if (faces.isEmpty()) return null
        var cw = w
        var ch = (w / ratio).roundToInt()
        if (ch > h) { ch = h; cw = min(w, (h * ratio).roundToInt()) }
        val l = faces.minOf { it.l }; val t = faces.minOf { it.t }
        val r = faces.maxOf { it.r }; val b = faces.maxOf { it.b }
        val fw = faces.maxOf { it.r - it.l }
        val needL = max(0f, l - fw * 0.25f); val needR = min(w.toFloat(), r + fw * 0.25f)
        val needT = max(0f, t - fw * 0.45f); val needB = min(h.toFloat(), b + fw * 0.35f)
        if (needR - needL > cw || needB - needT > ch) return null
        val x = ((l + r) / 2 - cw / 2f).coerceIn(needR - cw, needL).coerceIn(0f, (w - cw).toFloat())
        val y = ((t + b) / 2 - ch * 0.38f).coerceIn(needB - ch, needT).coerceIn(0f, (h - ch).toFloat())
        return Crop(x.roundToInt().coerceIn(0, w - cw), y.roundToInt().coerceIn(0, h - ch), cw, ch)
    }

    /** The people the photo is about: drops faces less than 45% as wide as the biggest (passers-by behind). */
    fun mainFaces(faces: List<Box>): List<Box> {
        val biggest = faces.maxOfOrNull { it.r - it.l } ?: return emptyList()
        return faces.filter { it.r - it.l >= 0.45f * biggest }
    }

    /** Square head-and-shoulders crop around one face. */
    fun portrait(w: Int, h: Int, face: Box): Crop {
        val size = max(face.r - face.l, face.b - face.t)
        val side = (size * 2.4f).roundToInt().coerceIn(1, min(w, h))
        val x = ((face.l + face.r) / 2 - side / 2f).roundToInt().coerceIn(0, w - side)
        val y = ((face.t + face.b) / 2 - side * 0.46f).roundToInt().coerceIn(0, h - side)
        return Crop(x, y, side, side)
    }
}
