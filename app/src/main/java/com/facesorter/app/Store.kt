package com.facesorter.app

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.facesorter.core.Face
import com.facesorter.core.FaceEngine
import com.facesorter.core.Rgb
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.max

// ---------------------------------------------------------------------------------- people
class Person(val id: String, var name: String, val emb: FloatArray, val thumb: String) {
    val matches = LinkedHashSet<String>()   // keys of the photos where this person was found (no copies are made)
    val more = ArrayList<FloatArray>()      // extra face examples gained by merging albums
    val added = LinkedHashSet<String>()     // photos the user put here: they stay through every new scan
    val removed = LinkedHashSet<String>()   // photos the user said are not this person: never come back
    var fav = false                         // pinned to the top of People
    var hidden = false                      // kept out of the list (still there, shown on request)
    var strict = 0f                         // after splitting a mixed album, only very close faces may join
    fun sim(e: FloatArray): Float {
        var best = FaceEngine.dot(emb, e)
        for (m in more) best = maxOf(best, FaceEngine.dot(m, e))
        return best
    }
}

class PeopleStore(private val ctx: Context, lazy: Boolean = false) {
    private val file get() = FaceModel.file(ctx, "people.json")
    val people = ArrayList<Person>()

    init { if (!lazy) load() }   // lazy: the screen fills it from a background thread, so a big list never blocks start-up

    companion object {
        /** The albums in another file (used when moving between face models). */
        fun read(ctx: Context, from: File): List<Person> = PeopleStore(ctx, lazy = true).also { it.load(from) }.people
    }

    fun load(source: File = file) {
        people.clear()
        if (!source.exists()) return
        val file = source
        val arr = JSONArray(file.readText())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val e = o.getJSONArray("emb")
            val p = Person(o.getString("id"), o.getString("name"), FloatArray(e.length()) { e.getDouble(it).toFloat() }, o.getString("thumb"))
            val c = o.optJSONArray("matches")
            if (c != null) for (k in 0 until c.length()) p.matches.add(c.getString(k))
            o.optJSONArray("added")?.let { a -> for (k in 0 until a.length()) p.added.add(a.getString(k)) }
            o.optJSONArray("removed")?.let { a -> for (k in 0 until a.length()) p.removed.add(a.getString(k)) }
            p.strict = o.optDouble("strict", 0.0).toFloat()
            p.fav = o.optBoolean("fav", false); p.hidden = o.optBoolean("hidden", false)
            o.optJSONArray("more")?.let { m -> for (j in 0 until m.length()) m.getJSONArray(j).let { a -> p.more.add(FloatArray(a.length()) { a.getDouble(it).toFloat() }) } }
            people.add(p)
        }
    }

    fun save() {
        val arr = JSONArray()
        for (p in people) arr.put(JSONObject().apply {
            put("id", p.id); put("name", p.name); put("thumb", p.thumb)
            put("emb", JSONArray().also { a -> p.emb.forEach { a.put(it.toDouble()) } })
            put("matches", JSONArray().also { a -> p.matches.forEach { a.put(it) } })
            put("added", JSONArray().also { a -> p.added.forEach { a.put(it) } })
            put("removed", JSONArray().also { a -> p.removed.forEach { a.put(it) } })
            put("strict", p.strict.toDouble()); put("fav", p.fav); put("hidden", p.hidden)
            put("more", JSONArray().also { m -> p.more.forEach { v -> m.put(JSONArray().also { a -> v.forEach { a.put(it.toDouble()) } }) } })
        })
        // write beside, then swap: a crash in the middle must never lose everyone
        val tmp = FaceModel.file(ctx, "people.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
    }

    fun add(p: Person) { people.add(p); save() }
    fun remove(p: Person) { people.remove(p); File(p.thumb).delete(); save() }
}

// ---------------------------------------------------------------------------------- embedding cache (resumable scans)
class CachedFace(val score: Float, val widthFrac: Float, val emb: FloatArray)

class EmbCache(ctx: Context, fast: Boolean = false) {
    private val file = if (fast) File(ctx.filesDir, "emb_cache.bin") else FaceModel.file(ctx, "emb_cache.bin")
    val map = HashMap<String, List<CachedFace>>()
    private var out: DataOutputStream? = null

    init {
        if (file.exists()) try {
            DataInputStream(file.inputStream().buffered()).use { inp ->
                while (true) {
                    val key = try { inp.readUTF() } catch (e: java.io.EOFException) { break }
                    val n = inp.readInt()
                    if (n !in 0..200) throw java.io.EOFException("corrupt face count")
                    map[key] = List(n) { CachedFace(inp.readFloat(), inp.readFloat(), FloatArray(512) { inp.readFloat() }) }
                }
            }
        } catch (_: Exception) { rewrite() /* damaged tail after a crash: keep the good records */ }
    }

    private fun rewrite() {
        val good = HashMap(map)
        file.delete(); map.clear()
        for ((k, v) in good) put(k, v)
        flush()
    }

    @Synchronized fun put(key: String, faces: List<CachedFace>) {
        map[key] = faces
        if (out == null) out = DataOutputStream(java.io.FileOutputStream(file, true).buffered())   // append mode
        out!!.writeUTF(key); out!!.writeInt(faces.size)
        for (f in faces) { out!!.writeFloat(f.score); out!!.writeFloat(f.widthFrac); f.emb.forEach { out!!.writeFloat(it) } }
    }

    @Synchronized fun flush() { out?.flush() }
    @Synchronized fun clear() { out?.close(); out = null; map.clear(); file.delete() }
}

object FaceCounts {
    private fun file(ctx: Context) = File(ctx.filesDir, "face_counts.json")
    fun save(ctx: Context, counts: Map<String, Int>) {
        val all = HashMap(load(ctx)); all.putAll(counts)
        file(ctx).writeText(JSONObject(all as Map<*, *>).toString())
    }
    fun load(ctx: Context): Map<String, Int> = try {
        val o = JSONObject(file(ctx).readText())
        o.keys().asSequence().associateWith { o.getInt(it) }
    } catch (_: Exception) { emptyMap() }
}

// ---------------------------------------------------------------------------------- image loading
object ImageIO {
    /** Decode (downscaled to maxSide, EXIF-rotated) into plain RGB. */
    fun load(ctx: Context, uri: Uri, maxSide: Int = 1600): Rgb? = try {
        bitmap(ctx, uri, maxSide)?.let { toRgb(it) }
    } catch (e: Throwable) { null }

    fun bitmap(ctx: Context, uri: Uri, maxSide: Int): Bitmap? = try {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) null else {
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            if (bmp == null) null else {
                val big = max(bmp.width, bmp.height)
                if (big > maxSide) {
                    val s = maxSide.toFloat() / big
                    val scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt().coerceAtLeast(1), (bmp.height * s).toInt().coerceAtLeast(1), true)
                    if (scaled !== bmp) bmp.recycle()
                    bmp = scaled
                }
                val orient = cr.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
                    ?: ExifInterface.ORIENTATION_NORMAL
                rotate(bmp!!, orient)
            }
        }
    } catch (e: Throwable) { null }

    private fun rotate(b: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(-90f); m.postScale(-1f, 1f) }
            else -> return b
        }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true).also { if (it !== b) b.recycle() }
    }

    fun toRgb(b: Bitmap): Rgb {
        val w = b.width; val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        val out = ByteArray(w * h * 3)
        for (i in px.indices) {
            val p = px[i]
            out[i * 3] = (p shr 16).toByte(); out[i * 3 + 1] = (p shr 8).toByte(); out[i * 3 + 2] = p.toByte()
        }
        return Rgb(w, h, out)
    }

    fun saveBitmap(bmp: Bitmap, dest: File) {
        dest.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    /** Square face thumbnail (for showing / saving). */
    fun faceBitmap(img: Rgb, f: Face, size: Int = 192): Bitmap {
        val full = Bitmap.createBitmap(img.w, img.h, Bitmap.Config.ARGB_8888)
        val px = IntArray(img.w * img.h)
        for (i in px.indices) px[i] = (0xFF shl 24) or (img.px[i * 3].toInt() and 0xFF shl 16) or (img.px[i * 3 + 1].toInt() and 0xFF shl 8) or (img.px[i * 3 + 2].toInt() and 0xFF)
        full.setPixels(px, 0, img.w, 0, 0, img.w, img.h)
        val side = (max(f.width, f.height) * 1.6f).toInt().coerceAtLeast(40)
        val cx = ((f.x1 + f.x2) / 2).toInt(); val cy = ((f.y1 + f.y2) / 2).toInt()
        val l = (cx - side / 2).coerceIn(0, max(0, img.w - 1)); val t = (cy - side / 2).coerceIn(0, max(0, img.h - 1))
        val cw = minOf(side, img.w - l).coerceAtLeast(1); val ch = minOf(side, img.h - t).coerceAtLeast(1)
        val crop = Bitmap.createBitmap(full, l, t, cw, ch)
        full.recycle()
        return Bitmap.createScaledBitmap(crop, size, size, true).also { if (it !== crop) crop.recycle() }
    }
}

// ---------------------------------------------------------------------------------- gallery access
class GalleryImage(val id: Long, val uri: Uri, val name: String, val mime: String, val bucket: String) {
    val key get() = "m:$id"
}

object Gallery {
    private val coll: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI

    fun albums(ctx: Context): List<Pair<String, Int>> {
        val map = LinkedHashMap<String, Int>()
        ctx.contentResolver.query(coll, arrayOf(MediaStore.Images.Media.BUCKET_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) { val b = c.getString(0) ?: "?"; map[b] = (map[b] ?: 0) + 1 }
        }
        return map.entries.sortedByDescending { it.value }.map { it.key to it.value }
    }

    /** album == null -> whole gallery. Our own output album is always skipped so copies are never re-scanned. */
    fun images(ctx: Context, album: String?, fromMs: Long = 0L, toMs: Long = 0L): List<GalleryImage> {
        val out = ArrayList<GalleryImage>()
        val proj = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME, MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED)
        ctx.contentResolver.query(coll, proj, null, null, "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { c ->
            while (c.moveToNext()) {
                val rel = c.getString(4) ?: ""
                if (rel.startsWith("Pictures/FaceSorter") || rel.startsWith("Pictures/FaceOrbit")) continue
                val bucket = c.getString(3) ?: "?"
                if (album != null && bucket != album) continue
                if (fromMs > 0L || toMs > 0L) {
                    val taken = c.getLong(5).let { if (it > 0L) it else c.getLong(6) * 1000L }
                    if (fromMs > 0L && taken < fromMs) continue
                    if (toMs > 0L && taken > toMs) continue
                }
                val id = c.getLong(0)
                out.add(GalleryImage(id, ContentUris.withAppendedId(coll, id), c.getString(1) ?: "img_$id.jpg", c.getString(2) ?: "image/jpeg", bucket))
            }
        }
        return out
    }

    /** Photo key -> content Uri of the ORIGINAL photo ("m:<mediaId>" from the gallery, "u:<uri>" from the picker). */
    fun keyToUri(key: String): Uri =
        if (key.startsWith("m:")) ContentUris.withAppendedId(coll, key.substring(2).toLong()) else Uri.parse(key.substring(2))

    fun nameAndMime(ctx: Context, uri: Uri): Pair<String, String> {
        var name = "photo_${System.currentTimeMillis()}.jpg"; var mime = "image/jpeg"
        ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE), null, null, null)?.use { c ->
            if (c.moveToFirst()) { c.getString(0)?.let { name = it }; c.getString(1)?.let { mime = it } }
        }
        return name to mime
    }
}
