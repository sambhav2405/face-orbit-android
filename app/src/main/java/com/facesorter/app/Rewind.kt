package com.facesorter.app

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.min

/** Year rewind pictures: the year's best photos in one poster, in a chosen look. (The laptop app also makes the video.) */
enum class RewindLook(val label: String) { WRAPPED("Wrapped"), FILM("Film"), SCRAP("Scrapbook"), NEON("Neon"), CLEAN("Clean") }

/** Every photo of `year` as (key, time in ms), oldest first. Our own output albums are skipped. */
fun rewindItems(ctx: Context, year: Int): List<Pair<String, Long>> {
    val from = Calendar.getInstance().apply { set(year, 0, 1, 0, 0, 0) }.timeInMillis
    val to = Calendar.getInstance().apply { set(year, 11, 31, 23, 59, 59) }.timeInMillis
    val proj = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.RELATIVE_PATH)
    val items = ArrayList<Pair<String, Long>>()
    ctx.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, null, null, null)?.use { c ->
        while (c.moveToNext()) {
            val rel = c.getString(3) ?: ""
            if (rel.startsWith("Pictures/FaceOrbit") || rel.startsWith("Pictures/FaceSorter")) continue
            val t = c.getLong(1).let { if (it > 0L) it else c.getLong(2) * 1000L }
            if (t in from..to) items.add("m:${c.getLong(0)}" to t)
        }
    }
    return items.sortedBy { it.second }
}

/** The photos "Auto pick" and the grid may use: only the chosen person's (or the searched people's) when there is one. */
fun rewindPool(items: List<Pair<String, Long>>, people: List<Person>, personId: String?, query: String, month: Int): List<Pair<String, Long>> {
    val q = query.trim()
    val wanted = when {
        personId != null -> people.filter { it.id == personId }
        q.isNotEmpty() -> people.filter { it.name.contains(q, true) }
        else -> null
    }
    val keys = wanted?.flatMapTo(HashSet<String>()) { (it.matches + it.added) - it.removed }
    return items.filter { (k, t) -> (keys == null || k in keys) && (month < 0 || monthOf(t) == month) }
}

fun monthOf(ms: Long): Int = Calendar.getInstance().apply { timeInMillis = ms }.get(Calendar.MONTH)

/** How good each photo is for the poster; screenshots and papers come last. */
private fun rank(ctx: Context, items: List<Pair<String, Long>>): (String) -> Float {
    val attrs = Attrs.load(ctx)
    val score = scorer(attrs, items.map { it.first })
    return { k -> attrs[k]?.takeIf { !it.screenshot && !isDocument(it) }?.let { score(it) } ?: if (attrs.isEmpty()) 0.5f else 0f }
}

/** A closer look at a few photos: a big face is good; a small one with lots of writing is an ad, a card or a paper.
 *  One face finder and one text reader serve the whole run (starting them for every photo is what made this slow). */
private val looked = java.util.concurrent.ConcurrentHashMap<String, Float>()

private class Looker(private val ctx: Context, seconds: Int) : AutoCloseable {
    private val until = android.os.SystemClock.elapsedRealtime() + seconds * 1000L
    private val faces = com.google.mlkit.vision.face.FaceDetection.getClient(com.google.mlkit.vision.face.FaceDetectorOptions.Builder()
        .setPerformanceMode(com.google.mlkit.vision.face.FaceDetectorOptions.PERFORMANCE_MODE_FAST).setMinFaceSize(0.05f).build())
    private var reader: com.google.mlkit.vision.text.TextRecognizer? = null
    val late get() = android.os.SystemClock.elapsedRealtime() > until

    fun score(key: String): Float = looked[key] ?: try {
        val uri = Gallery.keyToUri(key)
        val path = ctx.contentResolver.query(uri, arrayOf(MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) "${c.getString(0)} ${c.getString(1)}" else "" } ?: ""
        val bmp = ImageIO.bitmap(ctx, uri, 720)
        if (bmp == null) -5f else {
            val input = com.google.mlkit.vision.common.InputImage.fromBitmap(bmp, 0)
            val face = com.google.android.gms.tasks.Tasks.await(faces.process(input)).maxOfOrNull { it.boundingBox.width().toFloat() / bmp.width } ?: 0f
            var score = min(face / 0.22f, 1f) * 1.2f
            if (face < 0.14f) {                                   // a big face is never a paper: no need to read it
                val r = reader ?: com.google.mlkit.vision.text.TextRecognition.getClient(
                    com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions.Builder().build()).also { reader = it }
                val letters = com.google.android.gms.tasks.Tasks.await(r.process(input)).text.count { it.isLetterOrDigit() }
                if (letters > 60) score -= 3f else if (letters > 25) score -= 0.6f
            }
            if (path.contains("screenshot", true)) score -= 3f
            bmp.recycle()
            score.also { looked[key] = it }
        }
    } catch (e: Throwable) { 0f }

    override fun close() { faces.close(); reader?.close() }
}

/** One month's photos, best first. Photos are looked at one by one, and it stops at the first good one. */
private fun order(look: Looker, month: List<String>, base: (String) -> Float): List<String> {
    val byBase = month.sortedByDescending { base(it) }
    if (look.late) return byBase
    val step = maxOf(1, month.size / 4)
    val short = (byBase.take(3) + month.filterIndexed { i, _ -> i % step == step / 2 }.take(4)).distinct()
    val seen = ArrayList<Pair<String, Float>>()
    for (k in short) {
        val s = look.score(k)
        seen.add(k to s + base(k))
        if (s >= 0.65f || look.late) break
    }
    val best = seen.sortedByDescending { it.second }.map { it.first }
    return best + byBase.filter { it !in best }
}

/** The best photo of each month. With "one per month" off (or under three months), more good ones fill up. */
fun rewindAuto(ctx: Context, items: List<Pair<String, Long>>, onePerMonth: Boolean, count: Int = 12, progress: (Int, Int) -> Unit = { _, _ -> }): List<String> {
    if (items.isEmpty()) return emptyList()
    val base = rank(ctx, items)
    val time = items.toMap()
    val groups = items.groupBy { monthOf(it.second) }.toSortedMap().values.toList()
    val months = Looker(ctx, 15).use { look -> groups.mapIndexed { i, list -> progress(i, groups.size); order(look, list.map { it.first }, base) } }
    val picked = months.map { it.first() }.toMutableList()
    if (!onePerMonth || picked.size < 3) {                        // a poster needs three photos
        var turn = 1
        while (picked.size < count && months.any { turn < it.size }) {
            months.forEach { if (turn < it.size && picked.size < count) picked.add(it[turn]) }
            turn++
        }
    }
    return picked.take(count).sortedBy { time[it] }
}

/** The best photo of one month that has not had a turn yet; null when the month has no other. */
fun rewindNext(ctx: Context, items: List<Pair<String, Long>>, month: Int, chosen: List<String>, seen: MutableSet<String>): String? {
    seen.addAll(chosen)
    val all = items.filter { monthOf(it.second) == month }.map { it.first }.filter { it !in chosen }
    if (all.isEmpty()) return null
    var free = all.filter { it !in seen }
    if (free.isEmpty()) { seen.removeAll(all.toSet()); free = all }          // all have had a turn: start over
    return Looker(ctx, 8).use { order(it, free, rank(ctx, items)).first() }.also { seen.add(it) }
}

/** Copies of the chosen photos in their own folder, "downloaded" for keeping or sending later. */
fun saveCopies(ctx: Context, keys: List<String>, folder: String, progress: (Int) -> Unit): Int {
    val cr = ctx.contentResolver
    var saved = 0
    keys.forEachIndexed { i, k ->
        progress(i)
        try {
            val from = Gallery.keyToUri(k)
            var name = "photo_$i.jpg"; var taken = 0L
            cr.query(from, arrayOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_TAKEN), null, null, null)
                ?.use { c -> if (c.moveToFirst()) { name = c.getString(0) ?: name; taken = c.getLong(1) } }
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, cr.getType(from) ?: "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FaceOrbit/$folder")
                if (taken > 0L) put(MediaStore.Images.Media.DATE_TAKEN, taken)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val to = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@forEachIndexed
            try {
                cr.openInputStream(from)!!.use { input -> cr.openOutputStream(to)!!.use { input.copyTo(it) } }
                cr.update(to, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
                saved++
            } catch (e: Exception) { cr.delete(to, null, null) }              // never leave a broken copy
        } catch (_: Exception) { }
    }
    return saved
}

/** Every photo of the chosen person, month or year: pick any number, then share them or save copies. */
@Composable
private fun PickPhotos(keys: List<String>, title: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var saving by remember { mutableIntStateOf(-1) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 60.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        Text("${picked.size} of ${keys.size} selected", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { picked = if (picked.size == keys.size) emptySet() else keys.toSet() }) { Text(if (picked.size == keys.size) "None" else "Select all") }
                }
                androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Fixed(3), Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    gridItems(keys, key = { it }) { k ->
                        val on = k in picked
                        val model = remember(k) { coil.request.ImageRequest.Builder(ctx).data(Gallery.keyToUri(k)).size(300).build() }
                        Box(Modifier.aspectRatio(1f).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).clickable { picked = if (on) picked - k else picked + k }) {
                            coil.compose.AsyncImage(model, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            if (on) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)), contentAlignment = Alignment.TopEnd) {
                                Text("\u2713", Modifier.padding(6.dp).size(26.dp).background(MaterialTheme.colorScheme.primary, androidx.compose.foundation.shape.CircleShape).wrapContentSize(Alignment.Center),
                                    color = MaterialTheme.colorScheme.onPrimary)
                            }
                        }
                    }
                }
                if (saving >= 0) Text("Saving ${saving + 1} of ${picked.size}\u2026", style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val chosen = keys.filter { it in picked }                  // oldest first, as listed
                    OutlinedButton(enabled = chosen.isNotEmpty() && saving < 0, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp), onClick = {
                        saving = 0
                        scope.launch {
                            val folder = title.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().ifEmpty { "Photos" }
                            val n = withContext(Dispatchers.IO) { saveCopies(ctx, chosen, folder) { saving = it } }
                            saving = -1
                            android.widget.Toast.makeText(ctx, "$n photos saved in Pictures/FaceOrbit/$folder", android.widget.Toast.LENGTH_LONG).show()
                        }
                    }) { FitText("Save to phone") }
                    Button(enabled = chosen.isNotEmpty() && saving < 0, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp), onClick = {
                        if (chosen.size > 100) android.widget.Toast.makeText(ctx, "Sharing the first 100; use Save for all", android.widget.Toast.LENGTH_LONG).show()
                        shareImages(ctx, chosen.take(100), whatsapp = false)
                    }) { FitText("Share") }
                }
            }
        }
    }
}

/** The photo itself, turned the right way up and big enough to stay sharp (a system thumbnail can be tiny). */
private fun photo(ctx: Context, key: String, side: Int): Bitmap? = ImageIO.bitmap(ctx, Gallery.keyToUri(key), side)

/** Rows of whole photos: every photo keeps its own shape, nothing is cut off. */
private fun mosaic(aspects: List<Float>, area: RectF, gap: Float): List<RectF> {
    var best: List<RectF> = emptyList(); var covered = -1f
    val total = aspects.sum()
    for (rows in 1..aspects.size) {
        val groups = ArrayList<IntRange>(); var start = 0; var sum = 0f
        for (i in aspects.indices) {
            sum += aspects[i]
            val left = rows - groups.size
            if (left > 1 && (sum + aspects.getOrElse(i + 1) { 0f } / 2f >= total / rows || aspects.size - i - 1 == left - 1)) { groups.add(start..i); start = i + 1; sum = 0f }
        }
        if (start < aspects.size) groups.add(start..aspects.lastIndex)
        val heights = groups.map { g -> (area.width() - gap * (g.count() - 1)) / g.sumOf { aspects[it].toDouble() }.toFloat() }
        val scale = min(1f, (area.height() - gap * (groups.size - 1)) / heights.sum())
        if (scale <= 0f) continue
        val use = groups.indices.sumOf { r -> (heights[r] * scale * heights[r] * scale * groups[r].sumOf { aspects[it].toDouble() }.toFloat()).toDouble() }.toFloat()
        if (use <= covered) continue
        covered = use
        val tall = heights.sum() * scale + gap * (groups.size - 1)
        var y = area.top + (area.height() - tall) / 2f
        best = groups.flatMapIndexed { r, g ->
            val h = heights[r] * scale
            var x = area.left + (area.width() - (g.sumOf { aspects[it].toDouble() }.toFloat() * h + gap * (g.count() - 1))) / 2f
            val row = g.map { i -> RectF(x, y, x + aspects[i] * h, y + h).also { x += aspects[i] * h + gap } }
            y += h + gap; row
        }
    }
    return best
}

fun makeRewind(ctx: Context, keys: List<String>, year: Int, look: RewindLook, w: Int, h: Int, headline: String = "REWIND"): Bitmap? {
    val tiles = keys.take(12).mapNotNull { photo(ctx, it, 900) }
    if (tiles.size < 3) return null
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val c = Canvas(out)
    val ink = inkOf(look)
    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), background(look, w, h))
    // title: each line gets its own room, the photos start below both
    val title = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textAlign = Paint.Align.CENTER; textSize = w * 0.22f; typeface = faceOf(look) }
    val first = h * 0.02f + title.textSize * 0.82f
    c.drawText("$year", w / 2f, first, title)
    val words = headline.ifBlank { "REWIND" }
    title.textSize = w * 0.065f; title.letterSpacing = 0.25f
    val wide = title.measureText(words)
    if (wide > w * 0.9f) title.textSize *= w * 0.9f / wide
    val second = first + w * 0.11f
    c.drawText(words, w / 2f, second, title)
    // photos
    val gap = w * 0.032f
    val places = mosaic(tiles.map { it.width / it.height.toFloat() }, RectF(gap, second + w * 0.05f, w - gap, h - gap - if (look == RewindLook.SCRAP) w * 0.03f else 0f), gap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val grade = ColorMatrix().apply {
        when (look) {
            RewindLook.FILM -> { setSaturation(0.85f); postConcat(ColorMatrix(floatArrayOf(1.08f, 0f, 0f, 0f, 10f, 0f, 1.0f, 0f, 0f, 2f, 0f, 0f, 0.9f, 0f, -8f, 0f, 0f, 0f, 1f, 0f))) }
            RewindLook.NEON, RewindLook.WRAPPED -> setSaturation(1.25f)
            else -> setSaturation(1.04f)
        }
    }
    paint.colorFilter = ColorMatrixColorFilter(grade)
    tiles.forEachIndexed { i, b ->
        val r = places[i]
        val src = Rect(0, 0, b.width, b.height)
        c.save()
        when (look) {
            RewindLook.SCRAP -> {
                c.rotate(((i * 37) % 9 - 4).toFloat(), r.centerX(), r.centerY())
                val pol = RectF(r.left - 10f, r.top - 10f, r.right + 10f, r.bottom + 26f)
                c.drawRect(RectF(pol.left + 6f, pol.top + 8f, pol.right + 6f, pol.bottom + 8f), Paint().apply { color = 0x33000000 })
                c.drawRect(pol, Paint().apply { color = 0xFFFCFAF5.toInt() })
                c.drawBitmap(b, src, r, paint)
            }
            RewindLook.WRAPPED -> {
                c.drawRoundRect(RectF(r.left + 10f, r.top + 10f, r.right + 10f, r.bottom + 10f), 22f, 22f, Paint().apply { color = 0xFF141414.toInt() })
                c.save(); c.clipPath(Path().apply { addRoundRect(r, 22f, 22f, Path.Direction.CW) }); c.drawBitmap(b, src, r, paint); c.restore()
                c.drawRoundRect(r, 22f, 22f, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 8f; color = 0xFF141414.toInt() })
            }
            RewindLook.NEON -> {
                val col = intArrayOf(0xFF00FFDC.toInt(), 0xFFFF3CC8.toInt(), 0xFF7864FF.toInt())[i % 3]
                c.drawRoundRect(r, 14f, 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 10f; color = col; maskFilter = BlurMaskFilter(26f, BlurMaskFilter.Blur.NORMAL) })
                c.save(); c.clipPath(Path().apply { addRoundRect(r, 14f, 14f, Path.Direction.CW) }); c.drawBitmap(b, src, r, paint); c.restore()
                c.drawRoundRect(r, 14f, 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = col })
            }
            RewindLook.CLEAN -> {
                c.drawRoundRect(RectF(r.left, r.top + 8f, r.right, r.bottom + 8f), 36f, 36f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x30000000; maskFilter = BlurMaskFilter(22f, BlurMaskFilter.Blur.NORMAL) })
                c.save(); c.clipPath(Path().apply { addRoundRect(r, 36f, 36f, Path.Direction.CW) }); c.drawBitmap(b, src, r, paint); c.restore()
            }
            RewindLook.FILM -> {
                c.drawBitmap(b, src, r, paint)
                c.drawRect(r, Paint().apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = 0x66FFF1DC })
            }
        }
        c.restore()
    }
    if (look == RewindLook.FILM || look == RewindLook.NEON) {      // darker corners
        val v = Paint().apply { shader = RadialGradient(w / 2f, h / 2f, h * 0.75f, 0x00000000, 0xAA000000.toInt(), Shader.TileMode.CLAMP) }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), v)
    }
    return out
}

fun saveRewind(ctx: Context, bitmap: Bitmap, name: String): Uri? {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "${name}_${System.currentTimeMillis()}.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FaceOrbit")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
    ctx.contentResolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it) }
    return uri
}

private fun inkOf(look: RewindLook) = when (look) { RewindLook.WRAPPED -> 0xFF141414.toInt(); RewindLook.SCRAP -> 0xFF3C2F28.toInt(); RewindLook.CLEAN -> 0xFF23232A.toInt(); RewindLook.FILM -> 0xFFFFF1DC.toInt(); else -> 0xFFEFFAFF.toInt() }
private fun faceOf(look: RewindLook): Typeface = when (look) { RewindLook.FILM -> Typeface.create(Typeface.SERIF, Typeface.BOLD); RewindLook.SCRAP -> Typeface.create("cursive", Typeface.BOLD); RewindLook.CLEAN -> Typeface.create("sans-serif-light", Typeface.NORMAL); else -> Typeface.create("sans-serif-black", Typeface.BOLD) }
private fun background(look: RewindLook, w: Int, h: Int) = Paint().apply {
    shader = when (look) {
        RewindLook.WRAPPED -> LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), 0xFFFF5C93.toInt(), 0xFFFFD60A.toInt(), Shader.TileMode.CLAMP)
        RewindLook.FILM -> LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFF22180F.toInt(), 0xFF0C0907.toInt(), Shader.TileMode.CLAMP)
        RewindLook.SCRAP -> LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), 0xFFEFE3C8.toInt(), 0xFFE3D3B0.toInt(), Shader.TileMode.CLAMP)
        RewindLook.NEON -> LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), 0xFF0A0A22.toInt(), 0xFF1D0B33.toInt(), Shader.TileMode.CLAMP)
        RewindLook.CLEAN -> LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFFFFFFFF.toInt(), 0xFFF3F0EA.toInt(), Shader.TileMode.CLAMP)
    }
}

// ------------------------------------------------------------------ video (status / story / reels)
enum class VideoStyle(val label: String, val seconds: Float) {
    SLIDES("Slideshow", 1.9f), FULL("Full screen", 2.1f), STACK("Photo stack", 1.3f), REEL("Film reel", 1.5f), QUICK("Quick cuts", 0.7f)
}

/** A 1080x1920 video of the chosen photos: title, the photos in the chosen style, a closing poster. Photos are shown whole. */
fun makeRewindVideo(ctx: Context, keys: List<String>, year: Int, look: RewindLook, headline: String, style: VideoStyle, caption: String, onProgress: (Float) -> Unit): Uri? {
    val width = 1080; val height = 1920; val fps = 30
    val chosen = keys.take(12).mapNotNull { k -> photo(ctx, k, 1600)?.let { k to it } }
    if (chosen.size < 3) return null
    val photos = chosen.map { it.second }
    val poster = makeRewind(ctx, keys, year, look, width, height, headline) ?: return null
    val months = arrayOf("JANUARY", "FEBRUARY", "MARCH", "APRIL", "MAY", "JUNE", "JULY", "AUGUST", "SEPTEMBER", "OCTOBER", "NOVEMBER", "DECEMBER")
    val dates = chosen.map { (k, _) ->
        val ms = ctx.contentResolver.query(Gallery.keyToUri(k), arrayOf(MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getLong(0).let { if (it > 0L) it else c.getLong(1) * 1000L } else 0L } ?: 0L
        months[monthOf(ms)]
    }
    // very small copies, stretched over the screen, make a soft background
    val soft = photos.map { Bitmap.createScaledBitmap(it, 24, (24 * it.height / it.width).coerceAtLeast(1), true) }

    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, "Rewind_${year}_${System.currentTimeMillis()}.mp4")
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/FaceOrbit")
        put(MediaStore.Video.Media.IS_PENDING, 1)                  // other apps see it only when it is complete
    }
    val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null

    val bg = background(look, width, height)
    val ink = inkOf(look)
    val accent = when (look) { RewindLook.WRAPPED -> 0xFF141414.toInt(); RewindLook.NEON -> 0xFF00FFDC.toInt(); RewindLook.SCRAP -> 0xFFFCFAF5.toInt(); RewindLook.CLEAN -> 0xFFFFFFFF.toInt(); else -> 0xFFC9B48F.toInt() }
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = faceOf(look) }
    val tint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { if (look == RewindLook.FILM) { setSaturation(0.85f); postConcat(ColorMatrix(floatArrayOf(1.08f, 0f, 0f, 0f, 10f, 0f, 1f, 0f, 0f, 2f, 0f, 0f, 0.9f, 0f, -8f, 0f, 0f, 0f, 1f, 0f))) } else setSaturation(if (look == RewindLook.NEON || look == RewindLook.WRAPPED) 1.2f else 1.04f) })
    }
    val edge = Paint(Paint.ANTI_ALIAS_FLAG)
    val dim = Paint()
    fun ease(p: Float) = p.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

    fun words(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, alpha: Int = 255, spacing: Float = 0f) {
        text.textSize = size; text.letterSpacing = spacing; text.color = color; text.alpha = alpha
        val w = text.measureText(s)
        if (w > width - 90f) text.textSize = size * (width - 90f) / w
        if (color == -1) text.setShadowLayer(14f, 0f, 3f, (alpha shr 1) shl 24) else text.clearShadowLayer()
        c.drawText(s, x, y, text)
    }
    /** The whole photo inside `box`, with a frame around exactly the photo. */
    fun whole(c: Canvas, i: Int, box: RectF, scale: Float, alpha: Int, frame: Float, frameColor: Int = accent): RectF {
        val b = photos[i]
        val k = min((box.width() - frame * 2) / b.width, (box.height() - frame * 2) / b.height) * scale
        val r = RectF(box.centerX() - b.width * k / 2, box.centerY() - b.height * k / 2, box.centerX() + b.width * k / 2, box.centerY() + b.height * k / 2)
        if (frame > 0f) { edge.color = frameColor; edge.alpha = alpha; c.drawRect(r.left - frame, r.top - frame, r.right + frame, r.bottom + frame, edge) }
        tint.alpha = alpha
        c.drawBitmap(b, null, r, tint)
        return r
    }
    fun softBack(c: Canvas, i: Int, alpha: Int) {
        val b = soft[i]
        val k = maxOf(width / b.width.toFloat(), height / b.height.toFloat())
        tint.alpha = alpha
        c.drawBitmap(b, null, RectF((width - b.width * k) / 2, (height - b.height * k) / 2, (width + b.width * k) / 2, (height + b.height * k) / 2), tint)
        dim.color = ((alpha * 0.45f).toInt() shl 24); c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dim)
    }
    val intro = 2.0f; val per = style.seconds; val outro = 2.8f
    val middle = per * photos.size

    fun scene(c: Canvas, u: Float) {
        val i = (u / per).toInt().coerceIn(0, photos.size - 1)
        val p = (u / per - i).coerceIn(0f, 1f)
        val seconds = p * per
        var on = ink                                   // colour of the month under the photo
        when (style) {
            VideoStyle.SLIDES -> {
                val box = RectF(50f, 200f, width - 50f, height - 330f)
                val a = ease(seconds / 0.4f)
                if (a < 1f && i > 0) whole(c, i - 1, box, 1f, (255 * (1 - a)).toInt(), 14f)
                whole(c, i, box, 0.93f + 0.07f * p, (255 * a).toInt(), 14f)
            }
            VideoStyle.FULL -> {
                on = -1
                val box = RectF(0f, 0f, width.toFloat(), height.toFloat())
                val a = ease(seconds / 0.45f)
                if (a < 1f && i > 0) { softBack(c, i - 1, 255); whole(c, i - 1, box, 1f, 255, 0f) }
                softBack(c, i, (255 * a).toInt()); whole(c, i, box, 0.95f + 0.05f * p, (255 * a).toInt(), 0f)
            }
            VideoStyle.STACK -> {
                val box = RectF(110f, 330f, width - 110f, height - 470f)
                for (n in maxOf(0, i - 4)..i) {
                    val a = if (n == i) ease(seconds / 0.35f) else 1f
                    c.save()
                    c.rotate(((n * 53) % 13 - 6).toFloat() + (1 - a) * 8f, box.centerX(), box.centerY())
                    c.translate(((n * 31) % 60 - 30).toFloat(), (1 - a) * -260f)
                    whole(c, n, box, 1f + 0.18f * (1 - a), (255 * a).toInt(), 24f, 0xFFFCFAF5.toInt())
                    c.restore()
                }
            }
            VideoStyle.REEL -> {
                // one long strip that keeps moving and rests a moment on each photo
                val step = 1180f
                val at = i + ease((p - 0.65f) / 0.35f)
                dim.color = 0xEE0E0C0A.toInt(); c.drawRect(60f, 0f, width - 60f, height.toFloat(), dim)
                edge.color = 0xFFEDE3CF.toInt()
                var y = -((at * step) % 90f)
                while (y < height) { c.drawRoundRect(78f, y, 112f, y + 46f, 8f, 8f, edge); c.drawRoundRect(width - 112f, y, width - 78f, y + 46f, 8f, 8f, edge); y += 90f }
                for (n in maxOf(0, i - 1)..minOf(photos.size - 1, i + 2)) {
                    val cy = 870f + (n - at) * step
                    whole(c, n, RectF(140f, cy - 560f, width - 140f, cy + 560f), 1f, 255, 6f, 0xFFEDE3CF.toInt())
                }
                on = -1
            }
            VideoStyle.QUICK -> {
                on = -1
                softBack(c, i, 255)
                whole(c, i, RectF(30f, 160f, width - 30f, height - 300f), 1.08f - 0.08f * ease(seconds / 0.22f), 255, 10f, -1)
            }
        }
        val a = (255 * ease(seconds / 0.3f)).toInt()
        words(c, dates[i], width / 2f, height - 190f, 108f, on, a)
        if (caption.isNotBlank()) words(c, caption, width / 2f, height - 105f, 50f, on)
        else words(c, "${i + 1} / ${photos.size}", width / 2f, height - 105f, 46f, on, 200)
    }

    var done = false
    try {
        ctx.contentResolver.openFileDescriptor(uri, "w")!!.use { pfd ->
            val format = android.media.MediaFormat.createVideoFormat(android.media.MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(android.media.MediaFormat.KEY_COLOR_FORMAT, android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(android.media.MediaFormat.KEY_BIT_RATE, 12_000_000); setInteger(android.media.MediaFormat.KEY_FRAME_RATE, fps); setInteger(android.media.MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val codec = android.media.MediaCodec.createEncoderByType(android.media.MediaFormat.MIMETYPE_VIDEO_AVC)
            var surface: android.view.Surface? = null
            var muxer: android.media.MediaMuxer? = null
            var track = -1
            try {
                codec.configure(format, null, null, android.media.MediaCodec.CONFIGURE_FLAG_ENCODE)
                surface = codec.createInputSurface()
                codec.start()
                val out = android.media.MediaMuxer(pfd.fileDescriptor, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                muxer = out
                val info = android.media.MediaCodec.BufferInfo()
                var written = 0L
                fun drain(end: Boolean) {
                    while (true) {
                        val n = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                        if (n == android.media.MediaCodec.INFO_TRY_AGAIN_LATER) { if (!end) return else continue }
                        if (n == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = out.addTrack(codec.outputFormat); out.start(); continue }
                        if (n < 0) continue
                        if (info.size > 0 && track >= 0 && info.flags and android.media.MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            info.presentationTimeUs = written++ * 1_000_000L / fps           // evenly spaced, whatever the drawing speed
                            out.writeSampleData(track, codec.getOutputBuffer(n)!!, info)
                        }
                        codec.releaseOutputBuffer(n, false)
                        if (info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
                val total = ((intro + middle + outro) * fps).toInt()
                var posted = 0L
                for (f in 0 until total) {
                    val t = f / fps.toFloat()
                    val c = surface.lockHardwareCanvas()
                    c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bg)
                    if (t < intro) {
                        val p = ease(t / 0.8f)
                        words(c, "$year", width / 2f, height * 0.45f + (1 - p) * 80f, 330f, ink, (255 * p).toInt())
                        words(c, headline.ifBlank { "REWIND" }, width / 2f, height * 0.45f + 170f + (1 - p) * 80f, 96f, ink, (255 * p).toInt(), 0.25f)
                    } else if (t < intro + middle) scene(c, t - intro)
                    else c.drawBitmap(poster, 0f, 0f, Paint().apply { alpha = (255 * ease((t - intro - middle) / 0.6f)).toInt() })
                    surface.unlockCanvasAndPost(c)
                    drain(false)
                    // the encoder silently drops frames that arrive faster than it reads them
                    val rest = 30L - (android.os.SystemClock.uptimeMillis() - posted)
                    if (rest > 0) Thread.sleep(rest)
                    posted = android.os.SystemClock.uptimeMillis()
                    if (f % 15 == 0) onProgress(f / total.toFloat())
                }
                codec.signalEndOfInputStream()
                drain(true)
                out.stop()
                done = true
                onProgress(1f)
            } finally {
                try { codec.stop() } catch (_: Exception) { }
                codec.release(); muxer?.release(); surface?.release()
            }
        }
    } finally {
        if (done) ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        else ctx.contentResolver.delete(uri, null, null)                       // never leave a broken file
    }
    return uri
}

/** The share sheet, with read access that also reaches the chosen app's preview. */
fun shareMedia(ctx: Context, uri: Uri, type: String) {
    val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = android.content.ClipData.newUri(ctx.contentResolver, "Face Orbit", uri)
    ctx.startActivity(Intent.createChooser(send, "Share").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
}

/** Watch the video first; share it only if you like it. */
@Composable
fun VideoPreview(uri: Uri, onShare: () -> Unit, onDelete: () -> Unit, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = androidx.compose.ui.graphics.Color.Black) {
            Column(Modifier.fillMaxSize().padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 60.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    androidx.compose.ui.viewinterop.AndroidView(factory = { c ->
                        android.widget.VideoView(c).apply { setVideoURI(uri); setOnPreparedListener { it.isLooping = true; start() } }
                    })
                }
                Text("Saved in Movies/FaceOrbit", color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onDelete, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { FitText("Delete") }
                    OutlinedButton(onClose, Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 6.dp)) { FitText("Back") }
                    Button(onShare, Modifier.weight(1.3f), contentPadding = PaddingValues(horizontal = 6.dp)) { FitText("Share") }
                }
            }
        }
    }
}

/** Set to true to open the rewind screen. */
val showRewind = mutableStateOf(false)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RewindScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    androidx.activity.compose.BackHandler(onBack = onClose)
    val thisYear = remember { Calendar.getInstance().get(Calendar.YEAR) }
    var year by remember { mutableIntStateOf(thisYear) }
    var look by remember { mutableStateOf(RewindLook.WRAPPED) }
    var story by remember { mutableStateOf(false) }
    var headline by remember { mutableStateOf("REWIND") }
    var items by remember { mutableStateOf<List<Pair<String, Long>>>(emptyList()) }
    var chosen by remember { mutableStateOf<List<String>>(emptyList()) }
    var month by remember { mutableIntStateOf(-1) }
    var personId by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var onePerMonth by remember { mutableStateOf(true) }
    var onlyChosen by remember { mutableStateOf(false) }
    var people by remember { mutableStateOf<List<Person>>(emptyList()) }
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(true) }
    var note by remember { mutableStateOf("") }
    var making by remember { mutableFloatStateOf(-1f) }
    var style by remember { mutableStateOf(VideoStyle.SLIDES) }
    var caption by remember { mutableStateOf("") }
    var video by remember { mutableStateOf<Uri?>(null) }
    var picking by remember { mutableStateOf(false) }
    var looking by remember { mutableStateOf("") }
    var choosing by remember { mutableStateOf(false) }
    val seen = remember { HashSet<String>() }
    val scope = rememberCoroutineScope()
    val months = remember { listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec") }
    LaunchedEffect(Unit) { people = withContext(Dispatchers.IO) { PeopleStore(ctx).people.filter { !it.hidden }.sortedByDescending { it.matches.size } } }
    LaunchedEffect(year) {
        busy = true
        val list = withContext(Dispatchers.IO) { if (hasMedia(ctx)) rewindItems(ctx, year) else emptyList() }
        items = list
        chosen = emptyList()                                       // you choose; "Auto pick" is a button
        seen.clear()
        busy = false
    }
    LaunchedEffect(chosen, look, story, headline, year) {
        kotlinx.coroutines.delay(250)                                 // wait while the person is still tapping
        busy = true
        picture = withContext(Dispatchers.Default) { makeRewind(ctx, chosen, year, look, 1080, if (story) 1920 else 1350, headline) }
        note = if (picture == null) (if (!hasMedia(ctx)) "Allow photo access first (Scan tab)." else if (items.isEmpty()) "No photos from $year." else "Choose at least 3 photos.") else ""
        busy = false
    }
    val pool = remember(items, month, personId, query, people) { rewindPool(items, people, personId, query, month) }
    val shown = remember(pool, onlyChosen, chosen) { pool.asReversed().filter { !onlyChosen || it.first in chosen } }
    val person = people.firstOrNull { it.id == personId }
    val dateOf = remember(items) { items.toMap() }
    fun toggle(k: String) {
        chosen = if (k in chosen) chosen - k else {
            val m = monthOf(dateOf[k] ?: 0L)
            val base = if (onePerMonth) chosen.filter { monthOf(dateOf[it] ?: 0L) != m } else chosen
            if (base.size >= 12) { android.widget.Toast.makeText(ctx, "12 photos at most", android.widget.Toast.LENGTH_SHORT).show(); chosen } else (base + k).sortedBy { dateOf[it] ?: 0L }
        }
    }
    video?.let { u -> VideoPreview(u, onShare = { shareMedia(ctx, u, "video/mp4") },
        onDelete = { try { ctx.contentResolver.delete(u, null, null) } catch (_: Exception) { }; video = null }, onClose = { video = null }) }
    if (choosing) PickPhotos(pool.map { it.first }, "${person?.name ?: query.trim().ifEmpty { "Everyone" }} $year" + if (month >= 0) " ${months[month]}" else "") { choosing = false }
    Scaffold(
        topBar = { TopAppBar(title = { Text("Year rewind") }, navigationIcon = { IconButton(onClick = onClose) { Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) },
        bottomBar = {
            Surface(tonalElevation = 3.dp, shadowElevation = 6.dp) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val p = picture
                    Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                        Text("${chosen.size}/12", Modifier.padding(horizontal = 10.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
                    }
                    Button(enabled = p != null && !busy, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp), onClick = {
                        val u = saveRewind(ctx, p!!, "Rewind_$year"); android.widget.Toast.makeText(ctx, if (u != null) "Saved in Pictures/FaceOrbit" else "Could not save", android.widget.Toast.LENGTH_SHORT).show()
                    }) { FitText("Save") }
                    FilledTonalButton(enabled = p != null && !busy && making < 0f, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp), onClick = {
                        val u = saveRewind(ctx, p!!, "Rewind_$year")
                        if (u != null) shareMedia(ctx, u, "image/jpeg")
                    }) { FitText("Share") }
                    Button(enabled = p != null && !busy && making < 0f, modifier = Modifier.weight(1.15f), contentPadding = PaddingValues(horizontal = 8.dp), onClick = {
                        making = 0f
                        scope.launch {
                            val u = try { withContext(Dispatchers.Default) { makeRewindVideo(ctx, chosen, year, look, headline, style, caption) { making = it } } } catch (e: Throwable) { null }
                            making = -1f
                            if (u == null) android.widget.Toast.makeText(ctx, "Could not make the video on this phone", android.widget.Toast.LENGTH_LONG).show()
                            else video = u
                        }
                    }) { FitText(if (making >= 0f) "${(making * 100).toInt()}%" else "Video") }
                }
            }
        },
    ) { pad ->
        val full: androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> androidx.compose.foundation.lazy.grid.GridItemSpan = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(androidx.compose.foundation.lazy.grid.GridCells.Fixed(3), Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item(span = full) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                    ElevatedCard(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp)))
                            picture?.let {
                                Image(it.asImageBitmap(), "Preview",
                                    Modifier.fillMaxWidth().heightIn(max = 380.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)),
                                    contentScale = ContentScale.Fit)
                            }
                            if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Segmented(listOf(thisYear to "$thisYear", thisYear - 1 to "${thisYear - 1}", thisYear - 2 to "${thisYear - 2}"), year, { year = it })
                            Text("Style & format", style = MaterialTheme.typography.labelLarge)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                RewindLook.entries.forEach { l -> FilterChip(look == l, { look = l }, { Text(l.label) }) }
                            }
                            Segmented(listOf(false to "Post 4:5", true to "Story 9:16"), story, { story = it })
                            Text("Title", style = MaterialTheme.typography.labelLarge)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("REWIND", "WRAPPED", "BEST OF", "MY YEAR", "MEMORIES").forEach { t -> FilterChip(headline == t, { headline = t }, { Text(t) }) }
                            }
                            OutlinedTextField(headline, { headline = it.uppercase().take(14) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Your own words") })
                            Text("Video style", style = MaterialTheme.typography.labelLarge)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                VideoStyle.entries.forEach { v -> FilterChip(style == v, { style = v }, { Text(v.label) }) }
                            }
                            OutlinedTextField(caption, { caption = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("A line on the video (optional)") })
                        }
                    }

                    OutlinedCard(Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Choose your photos (${shown.size} available)", style = MaterialTheme.typography.titleSmall)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(personId == null, { personId = null }, { Text("Everyone") })
                                val list = people.filter { query.isBlank() || it.name.contains(query.trim(), true) }.take(30)
                                list.forEach { p -> FilterChip(personId == p.id, { personId = p.id }, { Text(p.name) }) }
                            }
                            if (people.size > 6) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Search a person") })
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(onlyChosen, { onlyChosen = !onlyChosen }, { Text("Selected (${chosen.size})") })
                                FilterChip(month < 0, { month = -1 }, { Text("All months") })
                                months.forEachIndexed { i, m -> FilterChip(month == i, { month = i }, { Text(m) }) }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("One photo per month", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Switch(onePerMonth, { onePerMonth = it })
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(onClick = { val from = pool; scope.launch {
                                    val one = onePerMonth
                                    seen.clear(); picking = true
                                    chosen = withContext(Dispatchers.IO) { rewindAuto(ctx, from, one) { i, n -> looking = " ${i + 1} of $n" } }
                                    picking = false; looking = ""
                                    if (from.isEmpty()) android.widget.Toast.makeText(ctx, "No photos of this person in $year", android.widget.Toast.LENGTH_SHORT).show()
                                } }, modifier = Modifier.weight(1f)) { Text("Auto pick") }
                                OutlinedButton(onClick = { chosen = emptyList(); seen.clear() }, modifier = Modifier.weight(1f)) { Text("Clear") }
                            }
                            FilledTonalButton(enabled = pool.isNotEmpty(), modifier = Modifier.fillMaxWidth(), onClick = { choosing = true }) {
                                FitText("Select, share or save (${pool.size})")
                            }
                            if (picking) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Looking at each month\u2019s photos\u2026$looking", style = MaterialTheme.typography.bodySmall) }
                            if (chosen.isNotEmpty()) {
                                Text("Month by month", style = MaterialTheme.typography.titleSmall)
                                // every pick under its month; a month whose pick was removed can be filled again
                                val have = chosen.map { monthOf(dateOf[it] ?: 0L) }.toSet()
                                val gaps = if (onePerMonth) pool.map { monthOf(it.second) }.toSortedSet().filter { it !in have } else emptyList()
                                val cells: List<Pair<Int, String?>> = (chosen.map { monthOf(dateOf[it] ?: 0L) to (it as String?) } + gaps.map { it to (null as String?) }).sortedBy { it.first }
                                fun pickFor(month: Int, old: String?) {
                                    if (picking) return
                                    val from = pool; val had = chosen
                                    picking = true
                                    scope.launch {
                                        val next = withContext(Dispatchers.IO) { rewindNext(ctx, from, month, had, seen) }
                                        if (next == null) android.widget.Toast.makeText(ctx, "No other photo in ${months[month]}", android.widget.Toast.LENGTH_SHORT).show()
                                        else chosen = ((if (old == null) had else had - old) + next).take(12).sortedBy { dateOf[it] ?: 0L }
                                        picking = false
                                    }
                                }
                                cells.chunked(3).forEach { line ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        line.forEach { (m, k) ->
                                            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text(months[m], style = MaterialTheme.typography.labelLarge)
                                                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                                                    .background(MaterialTheme.colorScheme.surfaceVariant).clickable(enabled = k == null) { pickFor(m, null) }, contentAlignment = Alignment.Center) {
                                                    if (k == null) Text("+ Add", style = MaterialTheme.typography.labelLarge)
                                                    else androidx.compose.runtime.key(k) {
                                                        val model = remember { coil.request.ImageRequest.Builder(ctx).data(Gallery.keyToUri(k)).size(300).build() }
                                                        coil.compose.AsyncImage(model, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                                    }
                                                }
                                                if (k != null) {
                                                    TextButton(onClick = { pickFor(m, k) }, Modifier.fillMaxWidth(), contentPadding = PaddingValues(2.dp)) { FitText("Change") }
                                                    TextButton(onClick = { chosen = chosen - k }, Modifier.fillMaxWidth(), contentPadding = PaddingValues(2.dp)) { FitText("Remove") }
                                                }
                                            }
                                        }
                                        repeat(3 - line.size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            gridItems(shown, key = { it.first }) { (k, _) ->
                val on = k in chosen
                val model = remember(k) { coil.request.ImageRequest.Builder(ctx).data(Gallery.keyToUri(k)).size(300).build() }
                Box(Modifier.aspectRatio(1f).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp)).clickable { toggle(k) }) {
                    coil.compose.AsyncImage(model, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    if (on) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)))
                        Text("${chosen.indexOf(k) + 1}", Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp).background(MaterialTheme.colorScheme.primary, androidx.compose.foundation.shape.CircleShape).wrapContentSize(Alignment.Center),
                            color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}
