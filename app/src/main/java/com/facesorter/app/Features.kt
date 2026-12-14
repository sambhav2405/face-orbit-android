package com.facesorter.app

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.facesorter.core.FaceEngine
import com.facesorter.core.FaceGrouper
import com.facesorter.core.Rgb
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max

// ------------------------------------------------------------------ photo quality (for "Best")
object Quality {
    private fun file(ctx: Context) = File(ctx.filesDir, "quality.json")

    /** Sharpness: variance of a Laplacian on a sparse grid, cheap enough to run for every photo. */
    fun of(img: Rgb): Float {
        val step = max(1, max(img.w, img.h) / 320)
        var n = 0; var sum = 0.0; var sq = 0.0
        var y = step
        while (y < img.h - step) {
            var x = step
            while (x < img.w - step) {
                val v = 4 * img.g(x, y) - img.g(x - step, y) - img.g(x + step, y) - img.g(x, y - step) - img.g(x, y + step)
                sum += v; sq += v.toDouble() * v; n++
                x += step
            }
            y += step
        }
        return if (n == 0) 0f else (sq / n - (sum / n) * (sum / n)).toFloat()
    }

    fun load(ctx: Context): Map<String, Float> = try {
        val o = JSONObject(file(ctx).readText())
        o.keys().asSequence().associateWith { o.getDouble(it).toFloat() }
    } catch (_: Exception) { emptyMap() }

    fun save(ctx: Context, values: Map<String, Float>) {
        val all = HashMap(load(ctx)); all.putAll(values)
        val o = JSONObject()
        all.forEach { (k, v) -> o.put(k, v.toDouble()) }
        file(ctx).writeText(o.toString())
    }
}

// ------------------------------------------------------------------ month of each photo
fun photoMonths(ctx: Context): Map<String, String> {
    val out = HashMap<String, String>()
    val fmt = SimpleDateFormat("MMM yyyy", Locale.getDefault())
    val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    try {
        ctx.contentResolver.query(uri, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val taken = c.getLong(1)
                val ms = if (taken > 0) taken else c.getLong(2) * 1000
                out["m:${c.getLong(0)}"] = fmt.format(Date(ms))
            }
        }
    } catch (_: Exception) { }
    return out
}

// ------------------------------------------------------------------ find everyone automatically
/** Groups faces that don't belong to a saved person yet. No limit on people; very rare or tiny faces are left out. */
fun findEveryone(ctx: Context, store: PeopleStore, cache: EmbCache, keys: List<String>, thr: Float, engine: FaceEngine,
                 progress: (String, Int, Int) -> Unit = { _, _, _ -> }): Int {
    val grouper = FaceGrouper(maxOf(thr + 0.05f, 0.45f))
    val known = store.people.toList()
    for ((n, key) in keys.withIndex()) {
        if (ScanState.cancel) return 0
        if (n % 200 == 0) progress("Finding everyone", n, keys.size)
        grouper.newPhoto()
        for (f in cache.map[key] ?: continue) {
            if (f.widthFrac < 0.05f || f.score < 0.65f) continue
            if (known.any { it.sim(f.emb) >= thr }) continue
            grouper.add(key, f.emb, f.widthFrac * f.score)
        }
    }
    // in a big library someone seen only 3 times is usually a passer-by; a person also needs one clear, close face
    val least = if (keys.size > 3000) 5 else 3
    val groups = grouper.groups.filter { it.keys.size >= least && it.best >= 0.07f }.sortedByDescending { it.keys.size }
    var added = 0
    var number = known.mapNotNull { it.name.removePrefix("Person ").toIntOrNull() }.maxOrNull() ?: 0
    for ((n, g) in groups.withIndex()) {
        if (ScanState.cancel) break
        progress("Making albums", n, groups.size)
        try {
            val img = ImageIO.load(ctx, Gallery.keyToUri(g.bestKey), 1280) ?: continue
            val c = g.centroid
            val face = engine.facesWithEmbeddings(img).maxByOrNull { FaceEngine.dot(it.emb, c) } ?: continue
            val id = UUID.randomUUID().toString()
            val thumb = File(ctx.filesDir, "thumb_$id.jpg")
            ImageIO.saveBitmap(ImageIO.faceBitmap(img, face.face, 192), thumb)
            val p = Person(id, "Person ${++number}", c, thumb.absolutePath)
            p.matches.addAll(g.keys)
            store.people.add(p)
            added++
            if (added % 25 == 0) store.save()
        } catch (_: Throwable) { }
    }
    store.save()
    return added
}

fun renamePerson(store: PeopleStore, id: String, name: String) {
    store.people.firstOrNull { it.id == id }?.let { it.name = name.trim().take(40); store.save() }
}

/** `other` is folded into `keep` (one person got two albums). */
fun mergePeople(store: PeopleStore, keepId: String, otherId: String) {
    val a = store.people.firstOrNull { it.id == keepId } ?: return
    val b = store.people.firstOrNull { it.id == otherId } ?: return
    absorb(a, b)
    store.remove(b)
}

// ------------------------------------------------------------------ PDF album
fun makeAlbum(ctx: Context, title: String, keys: List<String>): File {
    val doc = PdfDocument()
    val w = 595; val h = 842
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    keys.take(60).chunked(4).forEachIndexed { n, chunk ->
        val page = doc.startPage(PdfDocument.PageInfo.Builder(w, h, n + 1).create())
        val c = page.canvas
        c.drawColor(0xFF161617.toInt())
        paint.color = 0xFFF3F1EE.toInt(); paint.textSize = 18f; paint.isFakeBoldText = true
        c.drawText(title, 28f, 36f, paint)
        chunk.forEachIndexed { i, key ->
            val rgb = ImageIO.load(ctx, Gallery.keyToUri(key), 900) ?: return@forEachIndexed
            val px = IntArray(rgb.w * rgb.h) { (0xFF shl 24) or (rgb.r(it % rgb.w, it / rgb.w) shl 16) or (rgb.g(it % rgb.w, it / rgb.w) shl 8) or rgb.b(it % rgb.w, it / rgb.w) }
            val bmp = android.graphics.Bitmap.createBitmap(px, rgb.w, rgb.h, android.graphics.Bitmap.Config.ARGB_8888)
            val cw = (w - 28 * 2 - 12) / 2f; val ch = (h - 70 - 12) / 2f - 12
            val s = minOf(cw / bmp.width, ch / bmp.height)
            val dw = bmp.width * s; val dh = bmp.height * s
            val left = 28 + (i % 2) * (cw + 12) + (cw - dw) / 2
            val top = 56 + (i / 2) * (ch + 12) + (ch - dh) / 2
            c.drawBitmap(bmp, null, android.graphics.RectF(left, top, left + dw, top + dh), paint)
        }
        doc.finishPage(page)
    }
    val dir = File(ctx.cacheDir, "albums").apply { mkdirs() }
    val file = File(dir, title.replace(Regex("[\\\\/:*?\"<>|]"), "_") + " album.pdf")
    file.outputStream().use { doc.writeTo(it) }
    doc.close()
    return file
}

fun sharePdf(ctx: Context, file: File) {
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
    val i = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, "Share album"))
}
