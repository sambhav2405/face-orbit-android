package com.facesorter.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.facesorter.core.*
import kotlinx.coroutines.*
import java.io.*
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

class DrivePerson(val centre: FloatArray, val photos: Set<String>, val face: Bitmap)

/** What was read from the current Drive link. Previews are never written to the phone. */
object DriveState {
    @Volatile var link = ""
    @Volatile var title = ""
    @Volatile var files: List<DriveFile> = emptyList()
    @Volatile var faces: Map<String, List<FloatArray>> = emptyMap()
    @Volatile var people: List<DrivePerson> = emptyList()
    val recent = kotlinx.coroutines.flow.MutableStateFlow<List<Bitmap>>(emptyList())   // small copies for the globe
    @Volatile var chosen: Set<Int> = emptySet()
    @Volatile var mode = "any"                      // any | together | alone
    @Volatile var arrange = "none"                  // none | folder | date | place

    fun selected(): List<DriveFile> {
        val sets = chosen.mapNotNull { people.getOrNull(it)?.photos }
        if (sets.isEmpty()) return emptyList()
        var ids = if (mode == "together") sets.reduce { a, b -> a intersect b } else sets.reduce { a, b -> a union b }
        if (mode == "alone") ids = ids.filter { faces[it]?.size == 1 }.toSet()
        return files.filter { it.id in ids }
    }
}

private fun cacheFile(ctx: Context, folder: String) =
    FaceModel.file(ctx, "drive_" + MessageDigest.getInstance("SHA-1").digest(folder.toByteArray()).joinToString("") { "%02x".format(it) }.take(16) + ".bin")

private fun readCache(f: File): HashMap<String, List<FloatArray>> {
    val map = HashMap<String, List<FloatArray>>()
    if (f.exists()) try {
        DataInputStream(f.inputStream().buffered()).use { s ->
            while (true) {
                val id = try { s.readUTF() } catch (_: EOFException) { break }
                map[id] = List(s.readInt()) { FloatArray(512) { s.readFloat() } }
            }
        }
    } catch (_: Exception) { f.delete() }
    return map
}

private fun decode(bytes: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

/** Lists the folder, reads each small preview in memory and groups the faces into people. */
suspend fun driveScan(ctx: Context, progress: (String, Int, Int) -> Unit): String {
    val folder = DriveLink.folderId(DriveState.link) ?: return "This is not a Google Drive folder link"
    DriveState.people = emptyList(); DriveState.chosen = emptySet(); DriveState.recent.value = emptyList()
    progress("Looking through folders", 0, 0)
    val (title, files) = try {
        withContext(Dispatchers.IO) { DriveLink.walk(folder, { ScanState.cancel }) { d, n -> progress("Looking through $d folders, $n photos", 0, 0) } }
    } catch (_: Exception) { return "Could not open the folder. Is it shared as 'Anyone with the link'?" }
    if (files.isEmpty()) return "No photos found. Is the folder shared as 'Anyone with the link'?"
    DriveState.title = title; DriveState.files = files

    val engine = Engines.get(ctx)
    val store = cacheFile(ctx, folder)
    val cache = readCache(store)
    val failed = AtomicInteger()
    var done = 0
    DataOutputStream(FileOutputStream(store, true).buffered()).use { out ->
        for (part in files.chunked(6)) {
            if (ScanState.cancel) break
            val previews = coroutineScope {
                part.map { f -> async(Dispatchers.IO) {
                    f to if (f.id in cache) null else try { DriveLink.preview(f.id) } catch (_: Exception) { failed.incrementAndGet(); null }
                } }.awaitAll()
            }
            for ((f, bytes) in previews) {
                val bmp = bytes?.let { decode(it) }
                if (bmp != null) {
                    val rgb = ImageIO.toRgb(bmp.copy(Bitmap.Config.ARGB_8888, false))
                    val found = engine.facesWithEmbeddings(rgb).filter { it.face.score >= 0.6f && it.face.width >= rgb.w * 0.025f }.map { it.emb }
                    cache[f.id] = found
                    DriveState.recent.value = (DriveState.recent.value + shrink(bmp, 160)).takeLast(18)
                    out.writeUTF(f.id); out.writeInt(found.size)
                    found.forEach { e -> e.forEach { out.writeFloat(it) } }
                }
                progress("Finding faces", ++done, files.size)
            }
            out.flush()
        }
    }
    DriveState.faces = files.mapNotNull { f -> cache[f.id]?.let { f.id to it } }.toMap()

    val grouper = FaceGrouper(0.42f)
    for ((id, found) in DriveState.faces) {
        grouper.newPhoto()
        for (e in found) grouper.add(id, e, 1f)
    }
    val groups = grouper.groups.filter { it.keys.size >= 3 }.sortedByDescending { it.keys.size }.take(80)
    val people = ArrayList<DrivePerson>()
    for ((n, g) in groups.withIndex()) {
        if (ScanState.cancel && people.size > 12) break
        progress("Making the list of people", n, groups.size)
        // a clear picture of the face: look at a few of this person's photos and keep the biggest
        var best: Bitmap? = null
        var size = 0f
        for (id in g.keys.sortedBy { DriveState.faces[it]?.size ?: 99 }.take(3)) {
            val rgb = try { decode(withContext(Dispatchers.IO) { DriveLink.preview(id) })?.let { ImageIO.toRgb(it) } } catch (_: Exception) { null } ?: continue
            val face = engine.facesWithEmbeddings(rgb).maxByOrNull { FaceEngine.dot(it.emb, g.centroid) } ?: continue
            if (face.face.width > size) { size = face.face.width; best = ImageIO.faceBitmap(rgb, face.face, 160) }
            if (size > 120f) break
        }
        best?.let { people.add(DrivePerson(g.centroid, g.keys.toSet(), it)) }
    }
    DriveState.people = people
    return "${people.size} people found in $done photos" + (if (failed.get() > 0) ", ${failed.get()} not readable" else "")
}

private fun placeAndDate(data: ByteArray): Pair<String, String> = try {
    val exif = ExifInterface(ByteArrayInputStream(data))
    val at = exif.latLong
    (at?.let { "%.2f, %.2f".format(java.util.Locale.US, it[0], it[1]) } ?: "No location saved") to
        (exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.take(10)?.replace(':', '-') ?: "No date saved")
} catch (_: Exception) { "No location saved" to "No date saved" }

/** Downloads only the chosen photos into Pictures/FaceOrbit/Drive. */
suspend fun driveSave(ctx: Context, progress: (String, Int, Int) -> Unit): String {
    val items = DriveState.selected()
    if (items.isEmpty()) return "No photos match this choice"
    val root = "Pictures/FaceOrbit/Drive/" + DriveLink.safe(DriveState.title)
    val done = AtomicInteger(); val failed = AtomicInteger()
    val arrange = DriveState.arrange
    for (part in items.chunked(3)) {
        if (ScanState.cancel) break
        coroutineScope {
            part.map { f -> async(Dispatchers.IO) {
                try {
                    val data = DriveLink.original(f.id)
                    val (place, date) = placeAndDate(data)
                    val sub = when (arrange) { "folder" -> f.path; "date" -> date; "place" -> place; else -> "" }
                    val values = ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, DriveLink.safe(f.name))
                        put(MediaStore.Images.Media.MIME_TYPE, if (f.name.endsWith(".png", true)) "image/png" else if (f.name.endsWith(".webp", true)) "image/webp" else "image/jpeg")
                        put(MediaStore.Images.Media.RELATIVE_PATH, if (sub.isEmpty()) root else "$root/$sub")
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }
                    val cr = ctx.contentResolver
                    val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("cannot save")
                    cr.openOutputStream(uri)!!.use { it.write(data) }
                    cr.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                } catch (_: Exception) { failed.incrementAndGet() }
                progress("Saving", done.incrementAndGet(), items.size)
            } }.awaitAll()
        }
    }
    return "${done.get() - failed.get()} photos saved in $root" + if (failed.get() > 0) ", ${failed.get()} failed" else ""
}
