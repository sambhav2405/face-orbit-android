package com.facesorter.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import com.facesorter.core.GroupCrypto
import com.facesorter.core.GroupError
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/* Videos travel in 8 MB pieces, each encrypted on its own. Every member of the group can see them. */
private const val PART = 8 * 1024 * 1024

fun isVideo(ctx: Context, uri: Uri) = ctx.contentResolver.getType(uri)?.startsWith("video/") == true

/** Blanks the "where it was filmed" boxes inside the MP4 header, in place. */
private fun hidePlace(file: File) {
    RandomAccessFile(file, "rw").use { f ->
        var at = 0L
        val size = f.length()
        while (at + 8 <= size) {
            f.seek(at)
            var length = f.readInt().toLong() and 0xffffffffL
            val kind = ByteArray(4).also { f.readFully(it) }.toString(Charsets.ISO_8859_1)
            if (length == 1L && at + 16 <= size) length = f.readLong() else if (length == 0L) length = size - at
            if (length < 8) return
            if (kind == "moov" && length < 64_000_000) {
                val moov = ByteArray(length.toInt())
                f.seek(at); f.readFully(moov)
                val text = String(moov, Charsets.ISO_8859_1)
                for (mark in listOf("©xyz", "loci")) {
                    var i = text.indexOf(mark)
                    while (i >= 0) {
                        f.seek(at + i); f.write("free".toByteArray())
                        i = text.indexOf(mark, i + 4)
                    }
                }
                return
            }
            at += length
        }
    }
}

private fun InputStream.piece(): ByteArray {
    val buffer = ByteArray(PART)
    var have = 0
    while (have < PART) { val n = read(buffer, have, PART - have); if (n < 0) break; have += n }
    return if (have == PART) buffer else buffer.copyOf(have)
}

private fun frameOf(file: File): Bitmap {
    val r = MediaMetadataRetriever()
    return try { r.setDataSource(file.path); r.getFrameAtTime(0) ?: Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888) }
    catch (_: Exception) { Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888) }
    finally { r.release() }
}

/** Returns false when the group already has this video. */
fun uploadVideo(ctx: Context, group: Membership, uri: Uri): Boolean {
    val api = group.api()
    val copy = File.createTempFile("send", ".mp4", ctx.cacheDir)
    var id: String? = null
    try {
        ctx.contentResolver.openInputStream(uri)?.use { input -> copy.outputStream().use { input.copyTo(it) } } ?: throw IOException("unreadable")
        hidePlace(copy)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(group.key, "HmacSHA256")) }
        copy.inputStream().use { s -> val b = ByteArray(65536); while (true) { val n = s.read(b); if (n < 0) break; mac.update(b, 0, n) } }
        val hash = mac.doFinal().joinToString("") { "%02x".format(it) }
        val parts = maxOf(1L, (copy.length() + PART - 1) / PART).toInt()
        copy.inputStream().use { input ->
            for (k in 0 until parts) {
                if (ScanState.cancel) throw IOException("stopped")
                val sealed = GroupCrypto.seal(group.key, input.piece(), "video:$k:$parts")
                if (k == 0) {
                    val first = api.startVideo(group.key, hash, parts, jpegBytes(shrink(frameOf(copy), 320), 70), sealed)
                    if (first.duplicate) return false
                    id = first.id
                } else api.videoPart(id!!, k, sealed)
            }
        }
        return true
    } catch (e: Exception) {
        id?.let { try { api.deletePhoto(it) } catch (_: Exception) { } }
        throw e
    } finally {
        copy.delete()
    }
}

/** Downloads and decrypts a whole video into `out`. */
fun fetchVideo(group: Membership, id: String, parts: Int, out: java.io.OutputStream, progress: (Int) -> Unit = {}) {
    val api = group.api()
    for (k in 0 until parts) {
        out.write(GroupCrypto.open(group.key, api.videoBytes(id, k), "video:$k:$parts"))
        progress(k + 1)
    }
}

fun saveVideoToGallery(ctx: Context, group: Membership, id: String, write: (java.io.OutputStream) -> Unit): Uri {
    val folder = "Movies/FaceOrbit/" + group.name.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().ifEmpty { "Group" }
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, "fo_$id.mp4")
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, folder)
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }
    val cr = ctx.contentResolver
    val uri = cr.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Cannot save")
    try {
        cr.openOutputStream(uri)!!.use(write)
    } catch (e: Exception) {
        cr.delete(uri, null, null)
        throw e
    }
    cr.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
    ctx.getSharedPreferences("saved", Context.MODE_PRIVATE).edit().putBoolean(id, true).apply()
    return uri
}
