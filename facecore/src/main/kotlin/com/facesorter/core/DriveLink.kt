package com.facesorter.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class DriveFile(val id: String, val name: String, val path: String)
class DriveEntry(val id: String, val isFolder: Boolean, val name: String)

/** Reads a Google Drive folder shared as "Anyone with the link" (the page Drive offers for embedding it). */
object DriveLink {
    private val images = listOf(".jpg", ".jpeg", ".png", ".webp")

    fun folderId(link: String): String? =
        (Regex("/folders/([\\w-]{10,100})").find(link) ?: Regex("[?&]id=([\\w-]{10,100})").find(link))?.groupValues?.get(1)

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

    fun safe(name: String): String = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim(' ', '.').take(80).ifEmpty { "Photos" }

    /** Bytes and content type. Waits and retries when Google asks to slow down. */
    fun fetch(url: String, tries: Int = 4): Pair<ByteArray, String> {
        var n = 0
        while (true) {
            try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 20_000
                c.readTimeout = 60_000
                c.setRequestProperty("User-Agent", "Mozilla/5.0 FaceOrbit")
                try {
                    val code = c.responseCode
                    if (code == 200) return c.inputStream.use { it.readBytes() } to (c.contentType ?: "")
                    if (code !in listOf(429, 500, 502, 503)) throw SecurityException("HTTP $code")
                    throw IOException("HTTP $code")
                } finally {
                    c.disconnect()
                }
            } catch (e: IOException) {
                if (++n >= tries) throw e
                Thread.sleep(2000L * n * n)
            }
        }
    }

    fun listing(folderId: String): Pair<String, List<DriveEntry>> {
        val page = fetch("https://drive.google.com/embeddedfolderview?id=$folderId").first.decodeToString()
        return parse(page)
    }

    fun parse(page: String): Pair<String, List<DriveEntry>> {
        val title = Regex("<title>(.*?)</title>", RegexOption.DOT_MATCHES_ALL).find(page)?.groupValues?.get(1) ?: "Drive folder"
        val rows = Regex("id=\"entry-([\\w-]+)\".*?href=\"([^\"]+)\".*?flip-entry-title\">(.*?)</div>", RegexOption.DOT_MATCHES_ALL)
            .findAll(page).map { DriveEntry(it.groupValues[1], "/folders/" in it.groupValues[2], unescape(it.groupValues[3])) }.toList()
        return unescape(title) to rows
    }

    /** Every photo in the folder and the folders inside it. */
    fun walk(folderId: String, stop: () -> Boolean, progress: (folders: Int, photos: Int) -> Unit): Pair<String, List<DriveFile>> {
        val queue = ArrayDeque(listOf(folderId to ""))
        val seen = HashSet<String>()
        val files = ArrayList<DriveFile>()
        var title = "Drive folder"
        while (queue.isNotEmpty() && !stop() && files.size < 30_000) {
            val (id, path) = queue.removeFirst()
            if (!seen.add(id)) continue
            val (name, rows) = listing(id)
            if (path.isEmpty()) title = name
            for (r in rows) {
                if (r.isFolder) queue.addLast(r.id to (if (path.isEmpty()) safe(r.name) else "$path/${safe(r.name)}"))
                else if (images.any { r.name.lowercase().endsWith(it) }) files.add(DriveFile(r.id, r.name, path))
            }
            progress(seen.size, files.size)
        }
        return title to files
    }

    fun preview(id: String): ByteArray {
        val (data, type) = fetch("https://drive.google.com/thumbnail?id=$id&sz=w1600")
        if (!type.startsWith("image")) throw IOException("No preview")
        return data
    }

    fun original(id: String): ByteArray {
        val (data, type) = fetch("https://drive.usercontent.google.com/download?id=$id&export=download&confirm=t")
        if (type.startsWith("text/html")) throw IOException("Google did not give the file")
        return data
    }
}
