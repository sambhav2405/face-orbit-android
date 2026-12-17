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
    fun accurate(ctx: Context) = prefs(ctx).getBoolean("accurate", false) && model(ctx).exists()
    /** The Accurate model could not run: return to Fast so nothing gets mixed. */
    fun fallBack(ctx: Context) { prefs(ctx).edit().putBoolean("accurate", false).commit(); changes.value++ }
    fun file(ctx: Context, name: String) = File(ctx.filesDir, if (accurate(ctx)) "hq_$name" else name)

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
        if (file(ctx, "people.json").exists() || from.isEmpty()) return
        val store = PeopleStore(ctx)
        val engine = Engines.get(ctx)
        from.forEachIndexed { i, p ->
            busy.value = "Preparing albums ${i + 1} / ${from.size}"
            val thumb = File(p.thumb)
            if (!thumb.exists()) return@forEachIndexed
            val img = ImageIO.load(ctx, android.net.Uri.fromFile(thumb), 640) ?: return@forEachIndexed
            val emb = engine.facesWithEmbeddings(img).maxByOrNull { it.face.width }?.emb ?: return@forEachIndexed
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
