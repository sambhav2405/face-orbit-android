package com.facesorter.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// ------------------------------------------------------------------ what we know about each photo
class Attr(val sharp: Float, val bright: Float, val sat: Float, val white: Float, val faces: Int, val eyes: Float, val smile: Float,
           val hash: Long, val screenshot: Boolean, val aes: Float, val tech: Float, val faceFrac: Float, val aspect: Float)

object Attrs {
    private fun file(ctx: Context) = File(ctx.filesDir, "attrs.json")

    fun load(ctx: Context): HashMap<String, Attr> {
        val out = HashMap<String, Attr>()
        try {
            val o = JSONObject(file(ctx).readText())
            for (k in o.keys()) {
                val a = o.getJSONArray(k)
                if (a.length() < 13) continue          // checked by an older version: look again
                out[k] = Attr(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), a.getDouble(2).toFloat(), a.getDouble(3).toFloat(),
                    a.getInt(4), a.getDouble(5).toFloat(), a.getDouble(6).toFloat(), a.getLong(7), a.getBoolean(8),
                    a.getDouble(9).toFloat(), a.getDouble(10).toFloat(), a.getDouble(11).toFloat(), a.getDouble(12).toFloat())
            }
        } catch (_: Exception) { }
        return out
    }

    fun save(ctx: Context, map: Map<String, Attr>) {
        val o = JSONObject()
        for ((k, a) in map) o.put(k, JSONArray().put(a.sharp.toDouble()).put(a.bright.toDouble()).put(a.sat.toDouble()).put(a.white.toDouble())
            .put(a.faces).put(a.eyes.toDouble()).put(a.smile.toDouble()).put(a.hash).put(a.screenshot)
            .put(a.aes.toDouble()).put(a.tech.toDouble()).put(a.faceFrac.toDouble()).put(a.aspect.toDouble()))
        val tmp = File(ctx.filesDir, "attrs.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file(ctx))
    }
}

/** Looks at one photo on the phone: sharpness, light, colour, and (Google ML Kit) open eyes and smiles. */
class Analyzer(ctx: Context) : AutoCloseable {
    private val nima: Nima? = try { Nima(ctx) } catch (e: Throwable) { null }     // the other checks still work without it
    private val faces = FaceDetection.getClient(
        FaceDetectorOptions.Builder().setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL).setMinFaceSize(0.08f).build())

    fun analyze(ctx: Context, key: String, isScreenshot: Boolean): Attr? = try {
        val thumb = ctx.contentResolver.loadThumbnail(Gallery.keyToUri(key), Size(720, 720), null)   // already rotated
        val bmp = if (thumb.config == Bitmap.Config.ARGB_8888) thumb else thumb.copy(Bitmap.Config.ARGB_8888, false)
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h).also { bmp.getPixels(it, 0, w, 0, 0, w, h) }
        fun g(x: Int, y: Int) = (px[y * w + x] shr 8) and 0xFF
        var n = 0; var lap = 0.0; var lap2 = 0.0; var bright = 0.0; var sat = 0.0; var white = 0
        for (y in 2 until h - 2 step 2) for (x in 2 until w - 2 step 2) {
            val c = px[y * w + x]
            val r = (c shr 16) and 0xFF; val gg = (c shr 8) and 0xFF; val b = c and 0xFF
            val hi = max(r, max(gg, b)); val lo = min(r, min(gg, b))
            bright += (r + gg + b) / 3.0
            sat += if (hi == 0) 0.0 else (hi - lo).toDouble() / hi
            if (lo > 165 && hi - lo < 40) white++
            val v = 4 * gg - g(x - 2, y) - g(x + 2, y) - g(x, y - 2) - g(x, y + 2)
            lap += v; lap2 += v.toDouble() * v; n++
        }
        val count = max(1, n)
        var bits = 0L
        val small = Bitmap.createScaledBitmap(bmp, 9, 8, true)
        for (y in 0 until 8) for (x in 0 until 8) {
            bits = bits shl 1
            if (((small.getPixel(x + 1, y) shr 8) and 0xFF) > ((small.getPixel(x, y) shr 8) and 0xFF)) bits = bits or 1L
        }
        val found = if (isScreenshot) emptyList() else Tasks.await(faces.process(InputImage.fromBitmap(bmp, 0)))
        val eyes = found.mapNotNull { f -> f.leftEyeOpenProbability?.let { l -> f.rightEyeOpenProbability?.let { r -> min(l, r) } } }
        val smiles = found.mapNotNull { it.smilingProbability }
        val look = if (isScreenshot) null else try { nima?.score(bmp) } catch (e: Throwable) { null }
        val faceFrac = found.maxOfOrNull { it.boundingBox.width().toFloat() / w } ?: 0f
        Attr((lap2 / count - (lap / count) * (lap / count)).toFloat(), (bright / count).toFloat(), (sat / count).toFloat(), white.toFloat() / count,
            found.size, if (eyes.isEmpty()) -1f else eyes.average().toFloat(), if (smiles.isEmpty()) -1f else smiles.average().toFloat(), bits, isScreenshot,
            look?.first ?: -1f, look?.second ?: -1f, faceFrac, w.toFloat() / h)
    } catch (e: Throwable) { null }

    override fun close() { faces.close(); nima?.close() }
}

// ------------------------------------------------------------------ categories
enum class Category(val title: String, val note: String) {
    BEST("Best photos", "NIMA look score, sharpness, light, open eyes and smiles. Look-alikes removed."),
    SIMILAR("Extra similar shots", "Near-identical photos. The best one of each set is not listed."),
    EYES_CLOSED("Eyes closed", "Someone seems to be blinking. Check before deleting."),
    BLURRY("Blurry", "Much softer than your other photos. Check before deleting."),
    SCREENSHOTS("Screenshots", "Found by file and folder name."),
    DOCUMENTS("Documents", "Mostly white paper without faces. This is a guess, so check."),
}

fun isDocument(a: Attr) = !a.screenshot && a.faces == 0 && a.white > 0.38f && a.sat < 0.22f

fun inCategory(c: Category, attrs: Map<String, Attr>, order: List<String>): List<String> {
    val keys = order.filter { it in attrs }
    val normal = keys.filter { !attrs[it]!!.screenshot && !isDocument(attrs[it]!!) }
    val sorted = normal.map { attrs[it]!!.sharp }.sorted()
    val median = if (sorted.isEmpty()) 0f else sorted[sorted.size / 2]
    val soft = max(20f, median * 0.18f)
    return when (c) {
        Category.SCREENSHOTS -> keys.filter { attrs[it]!!.screenshot }
        Category.DOCUMENTS -> keys.filter { isDocument(attrs[it]!!) }
        Category.BLURRY -> normal.filter { attrs[it]!!.sharp < soft }
        Category.BEST -> {
            val score = scorer(attrs, order)
            val picked = ArrayList<String>()
            for (k in normal.filter { attrs[it]!!.sharp >= soft && (attrs[it]!!.eyes < 0 || attrs[it]!!.eyes > 0.35f) }.sortedByDescending { score(attrs[it]!!) }) {
                if (picked.none { java.lang.Long.bitCount(attrs[it]!!.hash xor attrs[k]!!.hash) <= 10 }) picked.add(k)
                if (picked.size == 100) break
            }
            picked
        }
        Category.EYES_CLOSED -> normal.filter { attrs[it]!!.faces > 0 && attrs[it]!!.eyes in 0f..0.3f }
        Category.SIMILAR -> {
            // shots taken one after another that look nearly the same: keep the best one, list the rest
            val score = scorer(attrs, order)
            val extra = ArrayList<String>()
            val used = HashSet<String>()
            for ((i, k) in normal.withIndex()) {
                if (k in used) continue
                val group = arrayListOf(k)
                for (j in i + 1 until min(normal.size, i + 12)) {
                    val other = normal[j]
                    if (other !in used && java.lang.Long.bitCount(attrs[k]!!.hash xor attrs[other]!!.hash) <= 6) group.add(other)
                }
                used.addAll(group)
                if (group.size > 1) {
                    val keep = group.maxByOrNull { score(attrs[it]!!) }
                    extra.addAll(group.filter { it != keep })
                }
            }
            extra
        }
    }
}

/** One 0..1 "how good is this photo" number. NIMA scores sit close together, so they are ranked within your own library. */
fun scorer(attrs: Map<String, Attr>, order: List<String>): (Attr) -> Float {
    val known = order.mapNotNull { attrs[it] }.filter { !it.screenshot && !isDocument(it) }
    val aes = known.map { it.aes }.filter { it > 0 }.sorted().toFloatArray()
    val tech = known.map { it.tech }.filter { it > 0 }.sorted().toFloatArray()
    val sharps = known.map { it.sharp }.sorted()
    val median = if (sharps.isEmpty()) 1f else max(1f, sharps[sharps.size / 2])
    fun rank(v: Float, all: FloatArray): Float {
        if (v <= 0 || all.size < 2) return 0.5f
        val i = all.binarySearch(v)
        return (if (i >= 0) i else -i - 1).toFloat() / (all.size - 1)
    }
    return { a ->
        val sharp = min(1f, a.sharp / (median * 2f))
        val light = 1f - min(1f, abs(a.bright - 125f) / 110f)
        val colour = min(1f, a.sat / 0.45f)
        val eyes = if (a.eyes < 0) 0.55f else a.eyes
        val smile = if (a.smile < 0) 0.3f else a.smile
        0.28f * min(1f, rank(a.aes, aes)) + 0.17f * min(1f, rank(a.tech, tech)) + 0.15f * sharp + 0.08f * light + 0.04f * colour +
            0.16f * eyes + 0.12f * smile
    }
}

// ------------------------------------------------------------------ collage, Drive, delete
fun makeCollage(ctx: Context, keys: List<String>): Uri? {
    val bitmaps = keys.take(9).mapNotNull { k -> try { ctx.contentResolver.loadThumbnail(Gallery.keyToUri(k), Size(1400, 1400), null) } catch (_: Exception) { null } }
    if (bitmaps.size < 2) return null
    val w = 2160f; val h = 2700f; val gap = 18f
    val out = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(0xFF121214.toInt())
    // cells as fractions: rows of 1..3 pictures; the first row is the feature row
    val rows = when (bitmaps.size) { 2 -> listOf(1, 1); 3 -> listOf(1, 2); 4 -> listOf(2, 2); 5 -> listOf(2, 3); 6 -> listOf(2, 2, 2); 7 -> listOf(2, 3, 2); 8 -> listOf(3, 2, 3); else -> listOf(3, 3, 3) }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val rh = (h - gap * (rows.size + 1)) / rows.size
    var i = 0
    rows.forEachIndexed { r, cols ->
        val cw = (w - gap * (cols + 1)) / cols
        for (c in 0 until cols) {
            val b = bitmaps[i++]
            val dst = RectF(gap + c * (cw + gap), gap + r * (rh + gap), gap + c * (cw + gap) + cw, gap + r * (rh + gap) + rh)
            val ratio = cw / rh
            val sw: Int; val sh: Int
            if (b.width.toFloat() / b.height > ratio) { sh = b.height; sw = (sh * ratio).toInt() } else { sw = b.width; sh = (sw / ratio).toInt() }
            val left = (b.width - sw) / 2
            val top = ((b.height - sh) * 0.3f).toInt()          // keep heads: crop more from the bottom
            val path = android.graphics.Path().apply { addRoundRect(dst, 34f, 34f, android.graphics.Path.Direction.CW) }
            canvas.save(); canvas.clipPath(path)
            canvas.drawBitmap(b, Rect(left, top, left + sw, top + sh), dst, paint)
            canvas.restore()
        }
    }
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "Collage_${System.currentTimeMillis()}.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FaceOrbit")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
    ctx.contentResolver.openOutputStream(uri)?.use { out.compress(Bitmap.CompressFormat.JPEG, 93, it) }
    return uri
}

/** Hands the photos to the Google Drive app. Drive asks for the folder (you can create one) and uploads in the background. */
fun uploadToDrive(ctx: Context, keys: List<String>) {
    if (keys.isEmpty()) return
    val list = keys.take(300)
    if (keys.size > 300) Toast.makeText(ctx, "Sending the first 300. Repeat for the rest.", Toast.LENGTH_LONG).show()
    val uris = ArrayList(list.map { Gallery.keyToUri(it) })
    val i = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    i.clipData = ClipData.newRawUri(null, uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
    try { ctx.startActivity(i.setPackage("com.google.android.apps.docs")) }
    catch (_: ActivityNotFoundException) { Toast.makeText(ctx, "Install or enable the Google Drive app first.", Toast.LENGTH_LONG).show() }
}

/** The buttons shown under any photo selection. */
@Composable
fun PhotoActions(keys: List<String>, onRemoved: (Set<String>) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(setOf<String>()) }
    val trash = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) { onRemoved(pending); Toast.makeText(ctx, "Moved to the bin. You can restore from your gallery for 30 days.", Toast.LENGTH_LONG).show() }
        pending = emptySet()
    }
    Surface(tonalElevation = 6.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1FA855), contentColor = Color.White), onClick = {
                    if (keys.size > 30) Toast.makeText(ctx, "WhatsApp takes 30 at a time: sending the first 30.", Toast.LENGTH_LONG).show()
                    shareImages(ctx, keys.take(30), whatsapp = true)
                }) { Text("WhatsApp") }
                Button(onClick = { uploadToDrive(ctx, keys) }) { Text("Upload to Drive") }
                OutlinedButton(enabled = !busy && keys.size >= 2, onClick = {
                    busy = true
                    scope.launch {
                        val uri = withContext(Dispatchers.Default) { try { makeCollage(ctx, keys) } catch (e: Throwable) { null } }
                        busy = false
                        if (uri == null) Toast.makeText(ctx, "Could not make the collage", Toast.LENGTH_SHORT).show()
                        else {
                            Toast.makeText(ctx, "Collage saved in Pictures/FaceOrbit", Toast.LENGTH_LONG).show()
                            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share collage"))
                        }
                    }
                }) { Text("Collage (${min(keys.size, 9)})") }
                OutlinedButton(onClick = { shareImages(ctx, keys.take(100), whatsapp = false) }) { Text("Share") }
                if (Build.VERSION.SDK_INT >= 30) OutlinedButton(colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFFF8A80)), onClick = {
                    val gallery = keys.filter { it.startsWith("m:") }.take(500)
                    if (gallery.isEmpty()) return@OutlinedButton
                    pending = gallery.toSet()
                    val request = MediaStore.createTrashRequest(ctx.contentResolver, gallery.map { Gallery.keyToUri(it) }, true)
                    trash.launch(IntentSenderRequest.Builder(request.intentSender).build())
                }) { Text("Delete") }
            }
        }
    }
}

// ------------------------------------------------------------------ the "Smart" tab
@Composable
fun SmartTab(ui: ScanUi, onOpen: (Category) -> Unit, onSuggest: (Use) -> Unit) {
    val ctx = LocalContext.current
    var attrs by remember { mutableStateOf<Map<String, Attr>>(emptyMap()) }
    var order by remember { mutableStateOf<List<String>>(emptyList()) }
    var granted by remember { mutableStateOf(hasMedia(ctx)) }
    fun start() = ContextCompat.startForegroundService(ctx, Intent(ctx, ScanService::class.java).putExtra("mode", "analyse"))
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; if (it) start() }
    LaunchedEffect(ui.running, granted) {
        if (!ui.running && granted) withContext(Dispatchers.IO) { Attrs.load(ctx) to Gallery.images(ctx, null).map { it.key } }.let { attrs = it.first; order = it.second }
    }
    var counts by remember { mutableStateOf<Map<Category, List<String>>>(emptyMap()) }
    LaunchedEffect(attrs, order) { counts = withContext(Dispatchers.Default) { Category.entries.associateWith { inCategory(it, attrs, order) } } }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Column {
                Text("${order.count { it in attrs }} of ${order.size} photos checked", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                if (ui.running) {
                    if (ui.total > 0) LinearProgressIndicator(progress = { ui.done.toFloat() / ui.total }, Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("${ui.phase} ${ui.done} / ${ui.total}", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = { ctx.startService(Intent(ctx, ScanService::class.java).setAction("STOP")) }) { Text("Stop (progress is saved)") }
                } else Button(modifier = Modifier.fillMaxWidth(), onClick = { if (!hasMedia(ctx)) perm.launch(mediaPermission()) else start() }) { Text("Check my photos") }
            }
        }
        item {
            Button(modifier = Modifier.fillMaxWidth(), onClick = { showRewind.value = true }) { Text("Year rewind poster") }
        }
        item { Text("Ready to post", style = MaterialTheme.typography.titleMedium) }
        items(Use.entries.size) { i ->
            val u = Use.entries[i]
            Card(Modifier.fillMaxWidth().clickable(enabled = attrs.isNotEmpty()) { onSuggest(u) }) {
                Column(Modifier.padding(14.dp)) {
                    Text(u.title, style = MaterialTheme.typography.titleMedium)
                    Text(if (attrs.isEmpty()) "Check your photos first." else u.note, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        item { Text("Sort and clean", style = MaterialTheme.typography.titleMedium) }
        items(Category.entries.size) { i ->
            val c = Category.entries[i]
            val list = counts[c].orEmpty()
            Card(Modifier.fillMaxWidth().clickable(enabled = list.isNotEmpty()) { onOpen(c) }) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(64.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
                        list.firstOrNull()?.let { AsyncImage(Gallery.keyToUri(it), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(c.title, style = MaterialTheme.typography.titleMedium)
                        Text(c.note, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("${list.size}", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun CategoryScreen(category: Category, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var keys by remember { mutableStateOf<List<String>?>(null) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var looking by remember { mutableStateOf("") }
    var viewing by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(category) {
        val (attrs, order) = withContext(Dispatchers.IO) { Attrs.load(ctx) to Gallery.images(ctx, null).map { it.key } }
        val first = withContext(Dispatchers.Default) { inCategory(category, attrs, order) }
        keys = first
        if (category == Category.BEST) {
            keys = withContext(Dispatchers.Default) {
                val score = scorer(attrs, order)
                DeepLook.rerank(ctx, first, { score(attrs[it]!!) }) { n, all -> looking = "Looking closer $n / $all" }
            }
            looking = ""
        }
    }
    val list = keys.orEmpty()
    BackHandler { if (selected.isNotEmpty()) selected = emptySet() else onBack() }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(if (selected.isEmpty()) "${category.title} · ${list.size}" else "${selected.size} selected") },
                navigationIcon = { IconButton(onClick = { if (selected.isNotEmpty()) selected = emptySet() else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (selected.isNotEmpty()) IconButton(onClick = {
                        val picked = list.filter { it in selected }
                        if (picked.size > 100) Toast.makeText(ctx, "Sharing first 100 selected photos", Toast.LENGTH_SHORT).show()
                        shareImages(ctx, picked.take(100), whatsapp = false)
                    }) { Icon(Icons.Default.Share, "Share selected photos") }
                    IconButton(onClick = { selected = if (selected.size == list.size) emptySet() else list.toSet() }) { Icon(Icons.Default.SelectAll, "Select all") }
                })
        },
        bottomBar = {
            if (selected.isNotEmpty()) PhotoActions(list.filter { it in selected }) { gone -> keys = list.filter { it !in gone }; selected = emptySet() }
        },
    ) { pad ->
        if (keys == null) LinearProgressIndicator(Modifier.padding(pad).fillMaxWidth())
        else Column(Modifier.padding(pad).fillMaxSize()) {
        if (looking.isNotEmpty()) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(looking, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall) }
        LazyVerticalGrid(GridCells.Adaptive(112.dp), Modifier.weight(1f), contentPadding = PaddingValues(2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items(list, key = { it }) { k ->
                val on = k in selected
                Box(Modifier.aspectRatio(1f).combinedClickable(
                    onClick = {
                        if (selected.isNotEmpty()) selected = if (on) selected - k else selected + k
                        else viewing = list.indexOf(k)
                    },
                    onLongClick = { selected = if (on) selected - k else selected + k })) {
                    AsyncImage(Gallery.keyToUri(k), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    if (on) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Check, "Selected", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
        }
    }
    viewing?.let { start -> Viewer(list, start) { viewing = null } }
}
