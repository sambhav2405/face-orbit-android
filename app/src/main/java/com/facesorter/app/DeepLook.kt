package com.facesorter.app

import android.content.Context
import android.graphics.Bitmap
import android.util.Size
import com.facesorter.core.Box
import com.facesorter.core.Sharp
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A second, slower look at the shortlist only: faces and tiles are judged at full size, because a photo shrunk
 * for the first check hides soft focus. Our own code (inspired by judging at several scales, as MUSIQ does; not MUSIQ).
 */
object DeepLook {
    private class Look(val face: Float, val tiles: Float)

    private fun file(ctx: Context) = File(ctx.filesDir, "deep.json")

    private fun load(ctx: Context): HashMap<String, Look> {
        val out = HashMap<String, Look>()
        try {
            val o = JSONObject(file(ctx).readText())
            for (k in o.keys()) o.getJSONArray(k).let { out[k] = Look(it.getDouble(0).toFloat(), it.getDouble(1).toFloat()) }
        } catch (_: Exception) { }
        return out
    }

    private fun save(ctx: Context, map: Map<String, Look>) {
        val o = JSONObject()
        for ((k, v) in map) o.put(k, JSONArray().put(v.face.toDouble()).put(v.tiles.toDouble()))
        file(ctx).writeText(o.toString())
    }

    private fun tile(b: Bitmap, cx: Float, cy: Float, side: Int): Bitmap {
        val s = min(side, min(b.width, b.height))
        val x = (cx - s / 2f).roundToInt().coerceIn(0, b.width - s)
        val y = (cy - s / 2f).roundToInt().coerceIn(0, b.height - s)
        return Bitmap.createBitmap(b, x, y, s, s)
    }

    private fun look(ctx: Context, key: String, nima: Nima?): Look? = try {
        val loaded = ctx.contentResolver.loadThumbnail(Gallery.keyToUri(key), Size(2200, 2200), null)
        val bmp = if (loaded.config == Bitmap.Config.ARGB_8888) loaded else loaded.copy(Bitmap.Config.ARGB_8888, false)
        val faces: List<Box> = mlFaces(bmp).sortedByDescending { it.r - it.l }.take(3)
        val sharp = faces.mapNotNull { f ->
            val w = (f.r - f.l).toInt(); val h = (f.b - f.t).toInt()
            if (w < 24 || h < 24) null else Sharp.atSize(ImageIO.toRgb(Bitmap.createBitmap(bmp, f.l.toInt(), f.t.toInt(), min(w, bmp.width - f.l.toInt()), min(h, bmp.height - f.t.toInt()))))
        }
        val tiles = ArrayList<Bitmap>()
        faces.firstOrNull()?.let { f -> tiles.add(tile(bmp, (f.l + f.r) / 2, (f.t + f.b) / 2, max(448, ((f.r - f.l) * 1.8f).toInt()))) }
        tiles.add(tile(bmp, bmp.width / 2f, bmp.height / 2f, 448))
        val tech = if (nima == null) emptyList() else tiles.map { nima.score(it).second }
        Look(if (sharp.isEmpty()) -1f else sharp.average().toFloat(), if (tech.isEmpty()) -1f else tech.average().toFloat())
    } catch (e: Exception) { null } catch (e: OutOfMemoryError) { null }

    /** Re-orders a shortlist. `base` is the first-look score (look, light, eyes, smile). Results are remembered. */
    suspend fun rerank(ctx: Context, keys: List<String>, base: (String) -> Float, progress: (Int, Int) -> Unit): List<String> {
        if (keys.size < 2) return keys
        val cache = load(ctx)
        val todo = keys.filter { it !in cache }
        if (todo.isNotEmpty()) {
            val nima = try { Nima(ctx) } catch (e: Throwable) { null }
            try {
                todo.forEachIndexed { i, k ->
                    coroutineContext.ensureActive()                 // stop at once if the screen is left
                    progress(i, todo.size)
                    look(ctx, k, nima)?.let { cache[k] = it }
                }
            } finally { nima?.close(); save(ctx, cache) }
        }
        fun ranks(value: (Look) -> Float): Map<String, Float> {
            val known = keys.filter { cache[it] != null && value(cache[it]!!) >= 0 }.sortedBy { value(cache[it]!!) }
            return known.withIndex().associate { (i, k) -> k to if (known.size > 1) i.toFloat() / (known.size - 1) else 0.5f }
        }
        val face = ranks { it.face }
        val tiles = ranks { it.tiles }
        val total = keys.associateWith { 0.55f * base(it) + 0.30f * (face[it] ?: 0.5f) + 0.15f * (tiles[it] ?: 0.5f) }
        return keys.sortedByDescending { total[it] }
    }
}
