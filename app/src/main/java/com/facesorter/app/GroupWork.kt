package com.facesorter.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import com.facesorter.core.AccountKeys
import com.facesorter.core.FaceEngine
import com.facesorter.core.GroupApi
import com.facesorter.core.GroupError
import com.facesorter.core.RemotePhoto
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

/** Address of the group server. Empty = group sharing is not switched on in this build. */
const val GROUP_SERVER = "https://faceorbit-groups.jainsambhav877.workers.dev"

/** A group this phone belongs to. The token and key never leave the app's private storage (backup is off). */
class Membership(val groupId: String, var name: String, val memberId: String, val token: String, val key: ByteArray, val admin: Boolean) {
    fun api() = GroupApi(GROUP_SERVER, token)
}

/** The signed-in account. Only the keys made from the password are kept, in the app's private storage. */
object Account {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("account", Context.MODE_PRIVATE)

    fun load(ctx: Context): AccountKeys? {
        val p = prefs(ctx)
        val user = p.getString("user", null) ?: return null
        return AccountKeys(user, p.getString("auth", "")!!, android.util.Base64.decode(p.getString("vault", "")!!, android.util.Base64.NO_WRAP))
    }

    private fun keep(ctx: Context, a: AccountKeys) = prefs(ctx).edit().putString("user", a.user).putString("auth", a.auth)
        .putString("vault", android.util.Base64.encodeToString(a.vault, android.util.Base64.NO_WRAP)).apply()

    fun signUp(ctx: Context, user: String, password: String) {
        val a = AccountKeys.from(user, password)
        GroupApi(GROUP_SERVER).signUp(a)
        keep(ctx, a)
        sync(ctx)
    }

    /** Groups saved by this account come back to this phone; groups already here are kept. */
    fun logIn(ctx: Context, user: String, password: String) {
        val a = AccountKeys.from(user, password)
        val saved = GroupApi(GROUP_SERVER).logIn(a)
        keep(ctx, a)
        if (saved != null) Memberships.parse(saved).forEach { m ->
            if (Memberships.load(ctx).none { it.groupId == m.groupId }) Memberships.add(ctx, m, sync = false)
        }
        sync(ctx)
    }

    /** Saves the group list with the account, keeping groups made meanwhile on the laptop. `removed` stays removed. */
    fun sync(ctx: Context, removed: String? = null) {
        val a = load(ctx) ?: return
        Thread {
            try {
                val api = GroupApi(GROUP_SERVER)
                val saved = api.logIn(a)?.let { Memberships.parse(it) } ?: emptyList()
                api.saveVault(a, Memberships.text(Memberships.merge(ctx, saved.filter { it.groupId != removed })))
            } catch (_: Exception) { /* saved again at the next change */ }
        }.start()
    }

    fun signOut(ctx: Context) { prefs(ctx).edit().clear().apply(); Memberships.clear(ctx) }
}

object Memberships {
    private fun file(ctx: Context) = File(ctx.filesDir, "groups.json")

    @Synchronized fun load(ctx: Context): List<Membership> = try {
        parse(file(ctx).readText())
    } catch (_: Exception) { emptyList() }

    fun parse(text: String): List<Membership> {
        val a = JSONArray(text)
        return        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Membership(o.getString("groupId"), o.getString("name"), o.getString("memberId"), o.getString("token"),
                com.facesorter.core.GroupCrypto.keyFrom(o.getString("key")), o.getBoolean("admin"))
        }
    }

    fun text(list: List<Membership>): String {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("groupId", it.groupId).put("name", it.name).put("memberId", it.memberId).put("token", it.token)
                .put("key", com.facesorter.core.GroupCrypto.keyText(it.key)).put("admin", it.admin))
        }
        return a.toString()
    }

    @Synchronized private fun save(ctx: Context, list: List<Membership>) {
        val tmp = File(ctx.filesDir, "groups.tmp")
        tmp.writeText(text(list))
        if (!tmp.renameTo(file(ctx))) { tmp.copyTo(file(ctx), overwrite = true); tmp.delete() }
    }

    fun add(ctx: Context, m: Membership, sync: Boolean = true) {
        save(ctx, load(ctx).filter { it.groupId != m.groupId } + m)
        if (sync) Account.sync(ctx)
    }
    fun remove(ctx: Context, groupId: String) { save(ctx, load(ctx).filter { it.groupId != groupId }); Account.sync(ctx, groupId) }

    /** Adds groups this phone does not have. For the same group the admin's entry wins over a member's. */
    @Synchronized fun merge(ctx: Context, saved: List<Membership>): List<Membership> {
        val byId = LinkedHashMap<String, Membership>()
        load(ctx).forEach { byId[it.groupId] = it }
        saved.forEach { val here = byId[it.groupId]; if (here == null || (it.admin && !here.admin)) byId[it.groupId] = it }
        return byId.values.toList().also { save(ctx, it) }
    }
    fun clear(ctx: Context) { file(ctx).delete() }

    private const val LINK = "faceorbit-admin:"
    /** Everything needed to run this group from another phone or the laptop. Whoever has it controls the group. */
    fun adminLink(m: Membership): String = LINK + android.util.Base64.encodeToString(text(listOf(m)).toByteArray(),
        android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
    fun fromLink(link: String): Membership? = try {
        val body = link.trim().substringAfter(LINK, "")
        if (body.isEmpty()) null else parse(String(android.util.Base64.decode(body, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING))).firstOrNull()
    } catch (_: Exception) { null }
}

/** Re-encoding from a bitmap leaves location and camera details behind. */
fun jpegBytes(b: Bitmap, quality: Int): ByteArray = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()

fun shrink(b: Bitmap, side: Int): Bitmap {
    val big = max(b.width, b.height)
    if (big <= side) return b
    val s = side.toFloat() / big
    return Bitmap.createScaledBitmap(b, (b.width * s).toInt().coerceAtLeast(1), (b.height * s).toInt().coerceAtLeast(1), true)
}

/** Three views of the same live face: front and both sides. */
class Selfie(val crops: List<ByteArray>, val faces: List<FloatArray>, val preview: Bitmap, private val chosenModel: Boolean = false) {
    /** Face numbers in the model the person's own albums use. */
    fun searchFaces(ctx: Context): List<FloatArray> =
        if (chosenModel || !FaceModel.accurate(ctx)) faces else facesFromCrops(ctx, crops, Engines.get(ctx)) ?: emptyList()

    /** What the admin gets to see: the small face pictures in one block (encrypted before upload). */
    fun packed(): ByteArray = JSONArray().also { a -> crops.forEach { a.put(android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP)) } }
        .toString().toByteArray()
}

fun unpackSelfie(packed: ByteArray): List<ByteArray> = try {
    val a = JSONArray(String(packed))
    (0 until a.length()).map { android.util.Base64.decode(a.getString(it), android.util.Base64.NO_WRAP) }
} catch (_: Exception) { emptyList() }

private fun samePerson(faces: List<FloatArray>) = faces.drop(1).all { FaceEngine.dot(faces[0], it) >= 0.30f }

/** From the camera pictures taken during the live check (front first). */
fun makeSelfie(ctx: Context, shots: List<Bitmap>): Pair<Selfie?, String> {
    val engine = Engines.fast(ctx)
    val crops = ArrayList<ByteArray>()
    val faces = ArrayList<FloatArray>()
    var preview: Bitmap? = null
    for (shot in shots) {
        val rgb = ImageIO.toRgb(shrink(shot, 1280))
        val face = engine.facesWithEmbeddings(rgb).maxByOrNull { it.face.width } ?: return null to "The face was not clear. Try again in good light."
        val crop = ImageIO.faceBitmap(rgb, face.face, 256)
        if (preview == null) preview = crop
        crops.add(jpegBytes(crop, 80))
        faces.add(face.emb)
    }
    if (preview == null || !samePerson(faces)) return null to "The pictures do not look like one person. Try again."
    return Selfie(crops, faces, preview) to ""
}

/** Face numbers from a member's selfie pictures, worked out on the admin's phone. */
fun facesFromCrops(ctx: Context, crops: List<ByteArray>, engine: FaceEngine = Engines.fast(ctx)): List<FloatArray>? {
    fun read(jpeg: ByteArray): FloatArray? {
        val crop = android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        // room around the face: a face that fills the whole picture is easy to miss
        val wide = Bitmap.createBitmap(crop.width * 2, crop.height * 2, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(wide).apply { drawColor(android.graphics.Color.GRAY); drawBitmap(crop, crop.width / 2f, crop.height / 2f, null) }
        return engine.facesWithEmbeddings(ImageIO.toRgb(wide)).maxByOrNull { it.face.width }?.emb
    }
    val front = read(crops.firstOrNull() ?: return null) ?: return null       // the front view is a must
    val sides = crops.drop(1).take(2).mapNotNull { read(it) }.filter { FaceEngine.dot(front, it) >= 0.30f }
    return listOf(front) + sides
}

data class PhotoSearchResult(val people: List<Person>, val togetherCount: Int, val hasCache: Boolean)

private fun bestMatchKeys(
    ctx: Context,
    cache: EmbCache,
    existing: Set<String>?,
    targets: List<Person>,
    singleExpand: Boolean,
) {
    if (targets.size == 1) {
        val me = targets[0]
        if (singleExpand) {
            me.more.addAll(
                cache.map.filterKeys { existing == null || !it.startsWith("m:") || it in existing }
                    .values.flatten().filter { it.widthFrac >= 0.04f && me.sim(it.emb) >= 0.56f }
                    .sortedByDescending { me.sim(it.emb) }.take(4).map { it.emb }
            )
        }
        me.matches.addAll(
            cache.map.filter { (key, faces) ->
                (existing == null || !key.startsWith("m:") || key in existing) &&
                    faces.any { it.widthFrac >= 0.03f && me.sim(it.emb) >= 0.38f }
            }.keys.sortedByDescending { it.removePrefix("m:").toLongOrNull() ?: 0L }
        )
        return
    }
    // Multi-person query: assign each face in a photo to at most one searched person so 1 face never satisfies 2 look-alikes.
    val perTarget = Array(targets.size) { ArrayList<String>() }
    val keys = cache.map.keys.filter { existing == null || !it.startsWith("m:") || it in existing }
        .sortedByDescending { it.removePrefix("m:").toLongOrNull() ?: 0L }
    for (key in keys) {
        val faces = cache.map[key].orEmpty().filter { it.widthFrac >= 0.03f }
        if (faces.isEmpty()) continue
        val pairs = ArrayList<Triple<Float, Int, Int>>()
        for (ti in targets.indices) for (fi in faces.indices) {
            val s = targets[ti].sim(faces[fi].emb)
            if (s >= 0.38f) pairs.add(Triple(s, ti, fi))
        }
        if (pairs.isEmpty()) continue
        pairs.sortByDescending { it.first }
        val usedT = BooleanArray(targets.size)
        val usedF = BooleanArray(faces.size)
        for ((_, ti, fi) in pairs) {
            if (!usedT[ti] && !usedF[fi]) {
                usedT[ti] = true
                usedF[fi] = true
                perTarget[ti].add(key)
            }
        }
    }
    targets.forEachIndexed { idx, p -> p.matches.addAll(perTarget[idx]) }
}

/** My own album, from a selfie: looks through the faces already read on this phone (nothing leaves the phone). */
fun findMe(ctx: Context, store: PeopleStore, selfie: Selfie, name: String = "Me"): Person {
    store.load()
    store.people.filter { it.name == name }.forEach { store.remove(it) }
    val id = java.util.UUID.randomUUID().toString()
    val thumb = File(ctx.filesDir, "thumb_$id.jpg")
    ImageIO.saveBitmap(selfie.preview, thumb)
    val own = selfie.searchFaces(ctx)
    val me = Person(id, name, own.firstOrNull() ?: FloatArray(512), thumb.absolutePath)
    me.more.addAll(own.drop(1))
    val cache = EmbCache(ctx)
    val existing = if (hasMedia(ctx)) Gallery.images(ctx, null).map { it.key }.toSet() else null
    bestMatchKeys(ctx, cache, existing, listOf(me), singleExpand = selfie.faces.size == 1)
    store.add(me)
    return me
}

/** Find 1 or more people from a picked photo, matching either together or separately against scanned faces. */
fun findFromPhoto(ctx: Context, store: PeopleStore, query: PhotoFaceQuery): PhotoSearchResult {
    store.load()
    store.people.filter { it.name == "Searched person" || it.name.startsWith("Search ") || it.name.startsWith("Search: ") }
        .forEach { store.remove(it) }
    val known = store.people.filter { it.name != "Me" }
    val created = query.selfies.mapIndexed { idx, selfie ->
        val id = java.util.UUID.randomUUID().toString()
        val thumb = File(ctx.filesDir, "thumb_$id.jpg")
        ImageIO.saveBitmap(selfie.preview, thumb)
        val own = selfie.searchFaces(ctx)
        val firstEmb = own.firstOrNull() ?: FloatArray(512)
        val existingMatch = known.maxByOrNull { it.sim(firstEmb) }?.takeIf { it.sim(firstEmb) >= 0.52f }
        val label = when {
            query.selfies.size == 1 -> existingMatch?.let { "Search: ${it.name}" } ?: "Searched person"
            existingMatch != null -> "Search: ${existingMatch.name}"
            else -> "Search ${idx + 1}"
        }
        Person(id, label, firstEmb, thumb.absolutePath).also { it.more.addAll(own.drop(1)) }
    }
    val cache = EmbCache(ctx)
    val existing = if (hasMedia(ctx)) Gallery.images(ctx, null).map { it.key }.toSet() else null
    bestMatchKeys(ctx, cache, existing, created, singleExpand = created.size == 1 && query.selfies[0].faces.size == 1)
    created.forEach { store.add(it) }
    val togetherCount = if (created.size >= 2) {
        created[0].matches.count { k -> created.drop(1).all { k in it.matches } }
    } else created.firstOrNull()?.matches?.size ?: 0
    return PhotoSearchResult(created, togetherCount, cache.map.isNotEmpty())
}

/** Sends photos to a group: faces are read here once, so the server and the other phones do no heavy work. */
suspend fun uploadToGroup(ctx: Context, group: Membership, uris: List<Pair<String, Uri>>, progress: (Int, Int, Int) -> Unit): String {
    val api = group.api()
    val cache = EmbCache(ctx, fast = true)
    val engine = Engines.fast(ctx)
    val sent = AtomicInteger(); val had = AtomicInteger(); val failed = AtomicInteger(); val done = AtomicInteger()
    var stop: String? = null
    val queue = Channel<Pair<String, Uri>>(Channel.UNLIMITED)
    uris.forEach { queue.trySend(it) }
    queue.close()
    coroutineScope {
        repeat(2) {
            launch(Dispatchers.IO) {
                for ((key, uri) in queue) {
                    if (ScanState.cancel || stop != null) break
                    try {
                        if (isVideo(ctx, uri)) {
                            if (uploadVideo(ctx, group, uri)) sent.incrementAndGet() else had.incrementAndGet()
                            progress(done.incrementAndGet(), uris.size, failed.get())
                            continue
                        }
                        val original = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("unreadable")
                        val bmp = ImageIO.bitmap(ctx, uri, 2048) ?: throw IOException("unreadable")
                        val faces = cache.map[key]?.filter { it.widthFrac >= 0.03f }?.map { it.emb }
                            ?: ImageIO.toRgb(shrink(bmp, 1280)).let { rgb ->
                                engine.facesWithEmbeddings(rgb).filter { it.face.width >= rgb.w * 0.03f }.map { it.emb }
                            }
                        val jpeg = jpegBytes(bmp, 82)
                        val thumb = jpegBytes(shrink(bmp, 320), 70)
                        var tries = 0
                        while (true) {
                            try {
                                if (api.upload(group.key, original, jpeg, thumb, faces).duplicate) had.incrementAndGet() else sent.incrementAndGet()
                                break
                            } catch (e: GroupError) { throw e }
                            catch (e: IOException) { if (++tries >= 3) throw e; delay(3000L * tries) }
                        }
                    } catch (e: GroupError) {
                        if (e.status in listOf(401, 403, 410, 429, 507)) stop = e.message
                        failed.incrementAndGet()
                    } catch (e: Exception) {
                        failed.incrementAndGet()
                    }
                    progress(done.incrementAndGet(), uris.size, failed.get())
                }
            }
        }
    }
    return buildString {
        append("${sent.get()} added")
        if (had.get() > 0) append(", ${had.get()} were already there")
        if (failed.get() > 0) append(", ${failed.get()} failed")
        stop?.let { append(". $it") }
        if (ScanState.cancel) append(". Stopped.")
    }
}

/** Every photo of one list (all pages). */
fun allPhotos(group: Membership, onlyMine: Boolean): List<RemotePhoto> {
    val api = group.api()
    val out = ArrayList<RemotePhoto>()
    var next: String? = null
    do { val page = api.photos(group.key, onlyMine, next); out.addAll(page.photos); next = page.next } while (next != null)
    return out
}

fun saveToGallery(ctx: Context, group: Membership, photoId: String, jpeg: ByteArray): Uri {
    val folder = "Pictures/FaceOrbit/" + group.name.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().ifEmpty { "Group" }
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "fo_$photoId.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, folder)
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val cr = ctx.contentResolver
    val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Cannot save")
    cr.openOutputStream(uri)!!.use { it.write(jpeg) }
    cr.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
    ctx.getSharedPreferences("saved", Context.MODE_PRIVATE).edit().putBoolean(photoId, true).apply()
    return uri
}

/** Downloads four at a time; photos saved before are skipped. */
suspend fun downloadGroup(ctx: Context, group: Membership, onlyMine: Boolean, progress: (Int, Int, Int) -> Unit): String {
    val api = group.api()
    val prefs = ctx.getSharedPreferences("saved", Context.MODE_PRIVATE)
    val todo = withContext(Dispatchers.IO) { allPhotos(group, onlyMine) }.filter { !prefs.contains(it.id) }
    val videos = todo.filter { it.video > 0 }
    val queue = Channel<String>(Channel.UNLIMITED)
    todo.filter { it.video == 0 }.forEach { queue.trySend(it.id) }
    queue.close()
    val done = AtomicInteger(); val failed = AtomicInteger()
    withContext(Dispatchers.IO) {                  // videos one at a time: they are big
        for (v in videos) {
            if (ScanState.cancel) break
            try { saveVideoToGallery(ctx, group, v.id) { out -> fetchVideo(group, v.id, v.video, out) } }
            catch (_: Exception) { failed.incrementAndGet() }
            progress(done.incrementAndGet(), todo.size, failed.get())
        }
    }
    coroutineScope {
        repeat(4) {
            launch(Dispatchers.IO) {
                for (id in queue) {
                    if (ScanState.cancel) break
                    try { saveToGallery(ctx, group, id, api.photo(group.key, id)) } catch (_: Exception) { failed.incrementAndGet() }
                    progress(done.incrementAndGet(), todo.size, failed.get())
                }
            }
        }
    }
    return if (todo.isEmpty()) "Nothing new to save" else "${done.get() - failed.get()} photos saved in Pictures/FaceOrbit" +
        if (failed.get() > 0) ", ${failed.get()} failed" else ""
}
