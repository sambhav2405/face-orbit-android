package com.facesorter.app

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * Find screenshots and photos of papers by the words in them. Hindi and English are read on the phone (ML Kit);
 * only the words are kept, in the app's private storage.
 */
object TextIndex {
    private val map = ConcurrentHashMap<String, String>()          // photo key -> words, on one line
    private var loaded = false
    private fun file(ctx: Context) = File(ctx.filesDir, "text_index.tsv")

    fun plain(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase()

    @Synchronized fun load(ctx: Context) {
        if (loaded) return
        try {
            if (file(ctx).exists()) file(ctx).forEachLine { line ->
                val at = line.indexOf('\t')
                if (at > 0) map[line.substring(0, at)] = line.substring(at + 1)
            }
        } catch (_: Exception) { file(ctx).delete() }
        loaded = true
    }

    /** Reads the pictures that were not read before. Returns a line for the person. */
    fun scan(ctx: Context, screenshotsOnly: Boolean, progress: (String, Int, Int) -> Unit): String {
        load(ctx)
        val albums = if (screenshotsOnly) Gallery.albums(ctx).map { it.first }.filter { it.contains("screenshot", true) } else listOf<String?>(null)
        if (albums.isEmpty()) return "No Screenshots album was found. Choose All photos instead."
        val todo = albums.flatMap { Gallery.images(ctx, it) }.filter { !map.containsKey(it.key) }
        val reader = TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())   // reads Latin too
        var done = 0
        var failed = 0
        try {
            file(ctx).appendingWriter().use { out ->
                for (item in todo) {
                    if (ScanState.cancel) break
                    try {
                        val bmp = ImageIO.bitmap(ctx, item.uri, 2000)
                        if (bmp == null) failed++ else {
                            val words = Tasks.await(reader.process(InputImage.fromBitmap(bmp, 0))).text.replace(Regex("\\s+"), " ")
                            map[item.key] = words
                            out.write(item.key + "\t" + words + "\n")
                        }
                    } catch (_: Exception) { failed++ }
                    progress("Reading words", ++done, todo.size)
                    if (done % 25 == 0) out.flush()
                }
            }
        } finally { reader.close() }
        return (if (todo.isEmpty()) "Everything is already read" else "$done pictures read") + (if (failed > 0) ", $failed could not be read" else "")
    }

    private fun File.appendingWriter() = java.io.FileOutputStream(this, true).bufferedWriter()

    fun count() = map.size

    /* People spell Indian document names many ways; any spelling finds all of them. */
    private val same = listOf(
        listOf("aadhaar", "aadhar", "adhar", "adhaar", "आधार"),
        listOf("receipt", "रसीद", "raseed"),
        listOf("marksheet", "mark sheet", "marks sheet", "अंकतालिका"),
        listOf("pan", "permanent account number"),
    )

    /** Every word typed (or another spelling of it) must appear in the picture. Newest first. */
    fun search(query: String): List<String> {
        var words = plain(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        // "aadhaar card": the card itself often does not say "card"
        if (words.size > 1 && words.any { w -> same.any { w in it } }) words = words.filter { it != "card" && it != "कार्ड" }
        if (words.isEmpty()) return emptyList()
        val wanted = words.map { w -> same.firstOrNull { w in it } ?: listOf(w) }
        return map.entries.filter { e ->
            val text = " " + plain(e.value) + " "
            wanted.all { forms -> forms.any { f -> if (f == "pan") " pan " in text else f in text } }
        }.map { it.key }.sortedByDescending { it.substringAfter(':').toLongOrNull() ?: 0L }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun TextSearchScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val ui by ScanState.ui.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var screenshotsOnly by rememberSaveable { mutableStateOf(true) }
    var open by remember { mutableStateOf<Int?>(null) }
    var results by remember { mutableStateOf(emptyList<String>()) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var allowed by remember { mutableStateOf(hasMedia(ctx)) }
    var ready by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }

    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { TextIndex.load(ctx) }; ready = true }
    LaunchedEffect(query, ready, ui.running, ui.done / 20) {
        results = withContext(Dispatchers.Default) { TextIndex.search(query) }
    }
    val shown = remember(results) { results.take(300) }
    LaunchedEffect(shown) { selected = selected.intersect(shown.toSet()) }
    val selecting = selected.isNotEmpty()
    open?.let { at -> Viewer(shown, at) { open = null }; return }
    BackHandler { if (selecting) selected = emptySet() else onBack() }

    fun read() {
        if (!allowed) ask.launch(mediaPermission())
        else ContextCompat.startForegroundService(ctx, Intent(ctx, ScanService::class.java).putExtra("mode", "text").putExtra("screenshots", screenshotsOnly))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (selecting) "${selected.size} selected" else "Text search") },
                navigationIcon = { TextButton(onClick = { if (selecting) selected = emptySet() else onBack() }) { Text(if (selecting) "Cancel" else "Back") } },
                actions = {
                    if (selecting) IconButton(onClick = {
                        val picked = shown.filter { it in selected }
                        if (picked.size > 100) Toast.makeText(ctx, "Sharing first 100 selected photos", Toast.LENGTH_SHORT).show()
                        shareImages(ctx, picked.take(100), whatsapp = false)
                    }) { Icon(Icons.Default.Share, "Share selected photos") }
                    if (shown.isNotEmpty()) IconButton(onClick = {
                        selected = if (selected.size == shown.size) emptySet() else shown.toSet()
                    }) { Icon(Icons.Default.SelectAll, "Select all") }
                },
            )
        },
        bottomBar = {
            AnimatedVisibility(selecting, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                PhotoActions(shown.filter { it in selected }) { gone ->
                    results = results.filter { it !in gone }
                    selected = emptySet()
                }
            }
        },
    ) { pad ->
        LazyVerticalGrid(GridCells.Adaptive(110.dp), Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SearchField(query, { query = it }, "Receipt, password, आधार ...")
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (word in listOf("Aadhaar", "PAN", "Receipt", "Marksheet", "Password", "UPI"))
                            SuggestionChip({ query = word }, { Text(word) }, shape = CircleShape)
                    }
                    if (ui.running) ProgressCard(ui.phase, ui.done, ui.total, { ScanState.cancel = true })
                    else {
                        Segmented(listOf(true to "Screenshots", false to "All photos"), screenshotsOnly, { screenshotsOnly = it })
                        FilledTonalButton(onClick = { read() }, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                            Text(if (!allowed) "Allow photos" else if (ready && TextIndex.count() > 0) "Read new pictures" else "Read pictures")
                        }
                        if (ui.message.isNotEmpty()) Text(ui.message, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (query.isNotBlank() && results.isNotEmpty()) Text("${results.size} found", style = MaterialTheme.typography.titleSmall)
                }
            }
            if (shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                if (query.isBlank()) EmptyState(Icons.Default.Search, "Find any picture by its words",
                    "Read your pictures once, then type. Hindi and English are read on this phone; nothing is uploaded.")
                else EmptyState(Icons.Default.Search, "Nothing found",
                    if (ui.running) "Still reading. Results appear here as more pictures are read." else "Try one word, or read All photos.")
            }
            itemsIndexed(shown) { i, key ->
                val on = key in selected
                Box(
                    Modifier.fillMaxWidth().aspectRatio(0.72f).clip(MaterialTheme.shapes.small)
                        .combinedClickable(
                            onClick = { if (selecting) selected = if (on) selected - key else selected + key else open = i },
                            onLongClick = { selected = if (on) selected - key else selected + key },
                        ),
                ) {
                    AsyncImage(Gallery.keyToUri(key), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    if (on) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)))
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Default.Check, "Selected", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}
