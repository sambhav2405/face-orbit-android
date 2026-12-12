package com.facesorter.app

import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.provider.MediaStore
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.facesorter.core.Box as FaceBox
import com.facesorter.core.Crop
import com.facesorter.core.FaceEngine
import com.facesorter.core.SmartCrop
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class Use(val title: String, val note: String, val ratio: Float, val outW: Int, val outH: Int) {
    DP("Profile photo (DP)", "Square, face in the middle. For WhatsApp or Instagram.", 1f, 1080, 1080),
    STATUS("Status and Story", "Full screen 9:16 for WhatsApp Status or Instagram Story.", 9f / 16f, 1080, 1920),
    POST("Instagram post", "4:5 portrait, the largest size in the feed.", 4f / 5f, 1080, 1350),
}

/** Best candidates for a use, optionally only photos of one person. */
fun suggestions(use: Use, attrs: Map<String, Attr>, order: List<String>, person: Person?): List<String> {
    val base = order.filter { k ->
        val a = attrs[k] ?: return@filter false
        !a.screenshot && !isDocument(a) && (a.faces >= 1 || person != null) && (a.eyes < 0 || a.eyes > 0.4f) &&
            (person == null || k in person.matches) &&
            (use != Use.DP || person != null || (a.faces == 1 && a.faceFrac >= 0.12f))
    }
    val score = scorer(attrs, order)
    val sorted = base.sortedByDescending { k ->
        val a = attrs[k]!!
        score(a) + when (use) {
            Use.DP -> (if (a.faces == 1) 0.15f else 0f) + min(0.12f, a.faceFrac * 0.4f)
            Use.STATUS -> if (a.aspect < 0.9f) 0.15f else 0f
            Use.POST -> if (a.aspect < 1.05f) 0.08f else 0f
        }
    }
    val picked = ArrayList<String>()
    for (k in sorted) {
        if (picked.none { java.lang.Long.bitCount(attrs[it]!!.hash xor attrs[k]!!.hash) <= 10 }) picked.add(k)
        if (picked.size == 30) break
    }
    return picked
}

// ------------------------------------------------------------------ making the picture
internal fun mlFaces(bmp: Bitmap): List<FaceBox> {
    val detector = FaceDetection.getClient(FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE).setMinFaceSize(0.05f).build())
    return try {
        Tasks.await(detector.process(InputImage.fromBitmap(bmp, 0))).map {
            val r = it.boundingBox
            FaceBox(max(0, r.left).toFloat(), max(0, r.top).toFloat(), min(bmp.width, r.right).toFloat(), min(bmp.height, r.bottom).toFloat())
        }
    } finally { detector.close() }
}

/** The chosen person's own face (for a DP out of a group photo). */
private fun personFace(ctx: Context, bmp: Bitmap, person: Person): FaceBox? {
    val s = min(1f, 1280f / max(bmp.width, bmp.height))
    val small = if (s < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true) else bmp
    val best = Engines.get(ctx).facesWithEmbeddings(ImageIO.toRgb(small)).maxByOrNull { person.sim(it.emb) } ?: return null
    if (person.sim(best.emb) < 0.3f) return null
    val f = best.face
    return FaceBox(max(0f, f.x1 / s), max(0f, f.y1 / s), min(bmp.width.toFloat(), f.x2 / s), min(bmp.height.toFloat(), f.y2 / s))
}

private fun enhancePaint(src: Bitmap): Paint {
    val tiny = Bitmap.createScaledBitmap(src, 24, 24, true)
    var sum = 0f
    for (y in 0 until 24) for (x in 0 until 24) {
        val c = tiny.getPixel(x, y)
        sum += 0.3f * ((c shr 16) and 0xFF) + 0.59f * ((c shr 8) and 0xFF) + 0.11f * (c and 0xFF)
    }
    val lift = ((122f - sum / 576f) * 0.25f).coerceIn(-12f, 16f)
    val k = 1.06f
    val t = (1 - k) * 128f + lift
    val m = ColorMatrix().apply { setSaturation(1.1f) }
    m.postConcat(ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, t, 0f, k, 0f, 0f, t, 0f, 0f, k, 0f, t, 0f, 0f, 0f, 1f, 0f)))
    return Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(m) }
}

fun renderSuggestion(ctx: Context, key: String, use: Use, person: Person?, enhance: Boolean): Bitmap? {
    val loaded = ctx.contentResolver.loadThumbnail(Gallery.keyToUri(key), Size(2200, 2200), null)
    val bmp = if (loaded.config == Bitmap.Config.ARGB_8888) loaded else loaded.copy(Bitmap.Config.ARGB_8888, false)
    val crop: Crop? = if (use == Use.DP) {
        val face = if (person != null) personFace(ctx, bmp, person) else mlFaces(bmp).maxByOrNull { it.r - it.l }
        if (face == null) return null
        SmartCrop.portrait(bmp.width, bmp.height, face)
    } else SmartCrop.frame(bmp.width, bmp.height, SmartCrop.mainFaces(mlFaces(bmp)), use.ratio)

    val outW = if (use == Use.DP) (crop!!.w).coerceIn(640, use.outW) else use.outW
    val outH = if (use == Use.DP) outW else use.outH
    val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val plain = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val paint = if (enhance) enhancePaint(bmp) else plain
    val dst = RectF(0f, 0f, outW.toFloat(), outH.toFloat())
    if (crop != null) {
        canvas.drawBitmap(bmp, Rect(crop.l, crop.t, crop.l + crop.w, crop.t + crop.h), dst, paint)
    } else {                                    // nobody gets cut: whole photo on a soft, dimmed copy of itself
        val tiny = Bitmap.createScaledBitmap(bmp, 36, max(1, (36f * bmp.height / bmp.width).roundToInt()), true)
        val cover = max(outW.toFloat() / tiny.width, outH.toFloat() / tiny.height)
        val bw = tiny.width * cover; val bh = tiny.height * cover
        canvas.drawBitmap(tiny, null, RectF((outW - bw) / 2, (outH - bh) / 2, (outW + bw) / 2, (outH + bh) / 2), plain)
        canvas.drawColor(0x88000000.toInt())
        val fit = min(outW.toFloat() / bmp.width, outH.toFloat() / bmp.height)
        val fw = bmp.width * fit; val fh = bmp.height * fit
        canvas.drawBitmap(bmp, null, RectF((outW - fw) / 2, (outH - fh) / 2, (outW + fw) / 2, (outH + fh) / 2), paint)
    }
    return out
}

private fun savePicture(ctx: Context, bmp: Bitmap, use: Use): Uri? {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "${use.name}_${System.currentTimeMillis()}.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FaceOrbit")
    }
    val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
    ctx.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 94, it) }
    return uri
}

private fun send(ctx: Context, uri: Uri, pkg: String?) {
    val i = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    if (pkg != null) {
        try { ctx.startActivity(Intent(i).setPackage(pkg)); return }
        catch (_: ActivityNotFoundException) { Toast.makeText(ctx, "App not found, choose another", Toast.LENGTH_SHORT).show() }
    }
    ctx.startActivity(Intent.createChooser(i, "Share"))
}

// ------------------------------------------------------------------ screens
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SuggestScreen(use: Use, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var attrs by remember { mutableStateOf<Map<String, Attr>?>(null) }
    var order by remember { mutableStateOf<List<String>>(emptyList()) }
    val people = remember { PeopleStore(ctx).people.toList() }
    var person by remember { mutableStateOf<Person?>(null) }
    var open by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { Attrs.load(ctx) to Gallery.images(ctx, null).map { it.key } }.let { order = it.second; attrs = it.first }
    }
    var list by remember { mutableStateOf<List<String>>(emptyList()) }
    var looking by remember { mutableStateOf("") }
    LaunchedEffect(attrs, order, person) {
        val a = attrs ?: return@LaunchedEffect
        list = emptyList()
        looking = "Choosing…"
        val first = withContext(Dispatchers.Default) { suggestions(use, a, order, person) }
        list = first
        list = withContext(Dispatchers.Default) {
            val score = scorer(a, order)
            DeepLook.rerank(ctx, first, { score(a[it]!!) }) { n, all -> looking = "Looking closer $n / $all" }
        }
        looking = ""
    }
    BackHandler { if (open != null) open = null else onBack() }

    Box(Modifier.fillMaxSize()) {
        Scaffold(topBar = {
            TopAppBar(title = { Text(use.title) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
        }) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                Text(use.note, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                if (people.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = person == null, onClick = { person = null }, label = { Text("Everyone") })
                    people.sortedByDescending { it.matches.size }.take(20).forEach { p -> FilterChip(selected = person?.id == p.id, onClick = { person = p }, label = { Text(p.name) }) }
                }
                if (looking.isNotEmpty() && list.isNotEmpty()) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(looking, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall) }
                when {
                    attrs == null || (list.isEmpty() && looking.isNotEmpty()) -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    list.isEmpty() -> Text("No suggestions yet. Run \"Check my photos\" first, or choose another person.", Modifier.padding(24.dp))
                    else -> LazyVerticalGrid(GridCells.Adaptive(120.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(list, key = { it }) { k ->
                            AsyncImage(Gallery.keyToUri(k), "Suggestion", Modifier.aspectRatio(use.ratio).clickable { open = k }, contentScale = ContentScale.Crop)
                        }
                    }
                }
            }
        }
        open?.let { key -> Preview(key, use, person) { open = null } }
    }
}

@Composable
private fun Preview(key: String, use: Use, person: Person?, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var enhance by remember { mutableStateOf(true) }
    var picture by remember { mutableStateOf<Bitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<Uri?>(null) }
    LaunchedEffect(key, enhance) {
        picture = null; failed = false; saved = null
        picture = withContext(Dispatchers.Default) { try { renderSuggestion(ctx, key, use, person, enhance) } catch (e: Throwable) { null } }
        failed = picture == null
    }
    fun withSaved(action: (Uri) -> Unit) {
        val bmp = picture ?: return
        scope.launch {
            val uri = saved ?: withContext(Dispatchers.IO) { try { savePicture(ctx, bmp, use) } catch (e: Throwable) { null } }
            if (uri == null) Toast.makeText(ctx, "Could not save", Toast.LENGTH_SHORT).show() else { saved = uri; action(uri) }
        }
    }
    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close", tint = Color.White) }
            Text(use.title, color = Color.White, modifier = Modifier.weight(1f))
            Text("Enhance", color = Color.White, style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.width(6.dp))
            Switch(enhance, { enhance = it })
            Spacer(Modifier.width(8.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            val bmp = picture
            if (bmp != null) Image(bmp.asImageBitmap(), "Preview", Modifier.fillMaxSize().padding(8.dp), contentScale = ContentScale.Fit)
            else if (failed) Text("No clear face found for this. Try another photo.", color = Color.White, modifier = Modifier.padding(24.dp))
            else CircularProgressIndicator()
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(enabled = picture != null, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1FA855), contentColor = Color.White),
                onClick = { withSaved { send(ctx, it, "com.whatsapp") } }) { Text("WhatsApp") }
            Button(enabled = picture != null, onClick = { withSaved { send(ctx, it, "com.instagram.android") } }) { Text("Instagram") }
            OutlinedButton(enabled = picture != null, onClick = { withSaved { Toast.makeText(ctx, "Saved in Pictures/FaceOrbit", Toast.LENGTH_SHORT).show() } }) { Text("Save") }
            OutlinedButton(enabled = picture != null, onClick = { withSaved { send(ctx, it, null) } }) { Text("Other") }
        }
    }
}
