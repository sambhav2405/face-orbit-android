package com.facesorter.app

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Two ways to recognise faces. "Fast" is the small model inside the app. "Accurate" is InsightFace's larger
 * buffalo_l model, fetched once from InsightFace's own release page. The two describe faces differently, so each
 * keeps its own albums and scan memory (files starting with hq_). Groups always use the fast model, because
 * everyone in a group must describe faces the same way.
 */
object FaceModel {
    private const val URL_ZIP = "https://github.com/deepinsight/insightface/releases/download/v0.7/buffalo_l.zip"
    private const val SHA = "4c06341c33c2ca1f86781dab0e829f88ad5b64be9fba56e56bc9ebdefc619e43"
    private const val NAME = "w600k_r50.onnx"

    /** Text while the model is being fetched or albums are being prepared; empty when idle. */
    val busy = MutableStateFlow("")
    val changes = MutableStateFlow(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("facemodel", Context.MODE_PRIVATE)
    fun model(ctx: Context) = File(ctx.filesDir, NAME)
    fun accurate(ctx: Context) = !BuildConfig.PLAY && prefs(ctx).getBoolean("accurate", false) && model(ctx).exists()
    /** The Accurate model could not run: return to Fast so nothing gets mixed. */
    fun fallBack(ctx: Context) { prefs(ctx).edit().putBoolean("accurate", false).commit(); changes.value++ }
    // the Play build's face numbers come from another model, so they live in their own files (sf_)
    fun file(ctx: Context, name: String) = File(ctx.filesDir, if (BuildConfig.PLAY) "sf_$name" else if (accurate(ctx)) "hq_$name" else name)

    /** Face Orbit Pro, first start: names and albums come over from the Face Orbit already on this phone (same signing key). */
    fun importFromOriginal(ctx: Context) {
        if (BuildConfig.BUILD_TYPE != "pro") return
        val app = ctx.applicationContext
        val done = File(app.filesDir, "imported")
        // "2:" marks an import that worked; an earlier version could write an empty one
        if ((done.exists() && done.readText().startsWith("2:")) || busy.value.isNotEmpty()) return
        busy.value = "Bringing your albums\u2026"
        scope.launch {
            try {
                val base = android.net.Uri.parse("content://com.sambhavjain.faceorbit.people")
                val cr = app.contentResolver
                val links = HashMap<String, ArrayList<String>>()
                cr.query(android.net.Uri.withAppendedPath(base, "links"), null, null, null, null)?.use { c ->
                    while (c.moveToNext()) links.getOrPut(c.getString(0)) { ArrayList() }.add(c.getString(1))
                }
                val people = ArrayList<Person>()
                cr.query(android.net.Uri.withAppendedPath(base, "people"), null, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val thumb = File(app.filesDir, "thumb_imported_$id.jpg")
                        try { cr.openInputStream(android.net.Uri.parse("$base/people/$id/thumb"))?.use { i -> thumb.outputStream().use { i.copyTo(it) } } }
                        catch (_: Exception) { continue }
                        val p = Person(id, c.getString(1), FloatArray(512), thumb.absolutePath)
                        p.matches.addAll(links[id].orEmpty())
                        people.add(p)
                    }
                }
                if (people.isNotEmpty()) {
                    if (PeopleStore(app).people.isEmpty()) bringAlbums(app, people) else bringNames(app, people)
                    changes.value++
                }
                done.writeText("2:" + people.size)
            } catch (_: Exception) { /* the other app is not there, or too old: start empty */ } finally { busy.value = "" }
        }
    }

    /** This app already made its own albums: give them the names typed in the other app, matched by the photos they share. */
    private fun bringNames(ctx: Context, from: List<Person>) {
        val store = PeopleStore(ctx)
        val unnamed = Regex("Person \\d+")
        for (old in from) {
            if (unnamed.matches(old.name) || store.people.any { it.name == old.name }) continue
            val mine = old.matches.toSet()
            val best = store.people.maxByOrNull { p -> p.matches.count { it in mine } } ?: continue
            val shared = best.matches.count { it in mine }
            if (unnamed.matches(best.name) && shared >= 2 && shared * 2 >= minOf(mine.size, best.matches.size)) best.name = old.name
        }
        store.save()
    }

    /** First start after moving to the Play build: names and albums come along, face numbers are worked out again. */
    fun moveAlbumsForPlay(ctx: Context) {
        if (!BuildConfig.PLAY) return
        com.facesorter.core.FaceEngine.useSFaceScale()
        val done = File(ctx.filesDir, "sf_moved")
        val old = File(ctx.filesDir, "people.json")
        if (done.exists()) return
        if (!old.exists()) { done.writeText("1"); return }
        if (busy.value.isNotEmpty()) return
        busy.value = "Updating albums\u2026"
        val app = ctx.applicationContext
        scope.launch {
            try {
                val hq = File(app.filesDir, "hq_people.json")           // the Accurate model keeps its own albums
                bringAlbums(app, PeopleStore.read(app, if (prefs(app).getBoolean("accurate", false) && hq.exists()) hq else old))
                done.writeText("1")
                changes.value++
            } catch (_: Exception) { /* tried again at the next start */ } finally { busy.value = "" }
        }
    }

    /** A copy placed by cable in the app's own external folder saves the download. */
    private fun sideload(ctx: Context) = ctx.getExternalFilesDir(null)?.let { File(it, NAME) }?.takeIf { it.exists() }
    fun available(ctx: Context) = model(ctx).exists() || sideload(ctx) != null

    private fun keep(ctx: Context, input: InputStream, total: Long, label: String) {
        val part = File(ctx.filesDir, "$NAME.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        part.outputStream().use { out ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n); digest.update(buffer, 0, n); done += n
                if (total > 0) busy.value = "$label ${100 * done / total}%"
            }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != SHA) { part.delete(); throw IllegalStateException("The model file did not match") }
        if (!part.renameTo(model(ctx))) throw IllegalStateException("Could not save the model")
    }

    private fun fetch(ctx: Context) {
        if (model(ctx).exists()) return
        sideload(ctx)?.let { f -> f.inputStream().use { keep(ctx, it, f.length(), "Preparing") }; f.delete(); return }
        val c = URL(URL_ZIP).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "FaceOrbit")
        c.connectTimeout = 20_000; c.readTimeout = 120_000
        try {
            if (c.responseCode != 200) throw IllegalStateException("Download failed (${c.responseCode})")
            ZipInputStream(c.inputStream.buffered()).use { zip ->
                busy.value = "Downloading…"
                while (true) {
                    val entry = zip.nextEntry ?: throw IllegalStateException("The model was not in the download")
                    if (entry.name.endsWith(NAME)) { keep(ctx, zip, 174_383_860L, "Downloading"); return }
                }
            }
        } finally { c.disconnect() }
    }

    fun choose(ctx: Context, accurate: Boolean, onError: (String) -> Unit = {}) {
        val app = ctx.applicationContext
        if (busy.value.isNotEmpty()) return
        busy.value = "Please wait…"
        scope.launch {
            try {
                if (accurate) fetch(app)
                val before = PeopleStore(app).people.toList()
                prefs(app).edit().putBoolean("accurate", accurate).commit()
                bringAlbums(app, before)
                Engines.reset()
                DriveState.people = emptyList(); DriveState.chosen = emptySet(); DriveState.faces = emptyMap()
                changes.value++
            } catch (e: Exception) {
                kotlinx.coroutines.withContext(Dispatchers.Main) { onError(e.message ?: "Could not switch. Check the internet.") }
            } finally { busy.value = "" }
        }
    }

    /** The first time a mode is used, names and chosen photos come along; the face numbers are worked out again. */
    private fun bringAlbums(ctx: Context, from: List<Person>) {
        if (from.isEmpty() || PeopleStore(ctx).people.isNotEmpty()) return
        val store = PeopleStore(ctx)
        val engine = Engines.get(ctx)
        from.forEachIndexed { i, p ->
            busy.value = "Preparing albums ${i + 1} / ${from.size}"
            val thumb = File(p.thumb)
            if (!thumb.exists()) return@forEachIndexed
            val img = ImageIO.load(ctx, android.net.Uri.fromFile(thumb), 640) ?: return@forEachIndexed
            // the saved picture is a close crop: without room around it the face is often not found.
            // A person whose face still is not found keeps their name and photos.
            val px = ByteArray(img.w * 2 * img.h * 2 * 3) { 128.toByte() }
            for (y in 0 until img.h) img.px.copyInto(px, ((y + img.h / 2) * img.w * 2 + img.w / 2) * 3, y * img.w * 3, (y + 1) * img.w * 3)
            val emb = engine.facesWithEmbeddings(com.facesorter.core.Rgb(img.w * 2, img.h * 2, px)).maxByOrNull { it.face.width }?.emb ?: FloatArray(512)
            val copy = File(ctx.filesDir, (if (accurate(ctx)) "thumb_hq_" else "thumb_") + p.id + "_m.jpg")
            thumb.copyTo(copy, overwrite = true)
            val q = Person(p.id, p.name, emb, copy.absolutePath)
            q.matches.addAll(p.matches); q.added.addAll(p.added); q.removed.addAll(p.removed)
            store.people.add(q)
        }
        store.save()
    }
}

/** The Fast / Accurate switch shown on the Scan screen. */
@Composable
fun FaceModelChoice(enabled: Boolean) {
    if (BuildConfig.PLAY) return
    val ctx = LocalContext.current
    val busy by FaceModel.busy.collectAsStateWithLifecycle()
    val changes by FaceModel.changes.collectAsStateWithLifecycle()
    var ask by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    val accurate = remember(changes) { FaceModel.accurate(ctx) }
    fun pick(value: Boolean) { problem = ""; FaceModel.choose(ctx, value) { problem = it } }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Recognition", style = MaterialTheme.typography.titleSmall)
        Segmented(listOf(false to "Fast", true to "Accurate"), accurate, {
            if (it != accurate && enabled && busy.isEmpty()) { if (it && !FaceModel.available(ctx)) ask = true else pick(it) }
        }, enabled = enabled && busy.isEmpty())
        if (busy.isNotEmpty()) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(busy, style = MaterialTheme.typography.bodySmall) }
        else Text(if (accurate) "Slower, more reliable. Press Start once to read photos with it."
            else "Quick and light.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (problem.isNotEmpty()) Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text("Download the accurate model?") },
        text = { Text("About 175 MB, once (use Wi-Fi). Photos are then read again, which takes longer.") },
        confirmButton = { TextButton(onClick = { ask = false; pick(true) }) { Text("Download") } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text("Cancel") } },
    )
}
