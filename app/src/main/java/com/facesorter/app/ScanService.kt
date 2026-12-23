package com.facesorter.app

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.PowerManager
import com.facesorter.core.FaceEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow

data class ScanUi(
    val running: Boolean = false,
    val phase: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val perPerson: Map<String, Int> = emptyMap(),
    val message: String = "",
    val recent: List<String> = emptyList(),   // last scanned photo keys, for the orbit animation
)

object ScanState {
    val ui = MutableStateFlow(ScanUi())
    @Volatile var pickedUris: List<Uri> = emptyList()
    @Volatile var pickedKeys: List<String> = emptyList()      // gallery keys of pickedUris, when known
    @Volatile var cancel = false
}

object Engines {
    private var engine: FaceEngine? = null
    private var big: FaceEngine? = null
    private fun asset(ctx: Context, n: String) = ctx.assets.open(n).use { it.readBytes() }
    private fun threads() = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

    /** The small model inside the app. Groups always use this one. */
    @Synchronized fun fast(ctx: Context): FaceEngine =
        engine ?: FaceEngine(asset(ctx, if (BuildConfig.PLAY) "yunet.onnx" else "det_500m.onnx"),
            asset(ctx, if (BuildConfig.PLAY) "sface.onnx" else "w600k_mbf.onnx"), threads = threads()).also { engine = it }

    /** Whichever the person chose, for their own albums. */
    @Synchronized fun get(ctx: Context): FaceEngine {
        if (!FaceModel.accurate(ctx)) return fast(ctx)
        big?.let { return it }
        return try {
            FaceEngine(asset(ctx, "det_500m.onnx"), ByteArray(0), threads(), FaceModel.model(ctx).absolutePath).also { big = it }
        } catch (_: Throwable) {
            // The big model would not load (memory, damaged file). Never write the small model's numbers into the Accurate albums:
            // go back to Fast for good, so albums and scan memory stay consistent, and say so.
            FaceModel.fallBack(ctx)
            fallenBack = true
            fast(ctx)
        }
    }
    @Volatile var fallenBack = false
    @Synchronized fun reset() { big = null }
}

/** Run one ONNX inference worker at a time while IO pre-decodes images, avoiding concurrent OrtSession / OOM spikes. */
private fun readerCount(ctx: Context): Int = 1

private class Item(val key: String, val uri: Uri, val name: String, val mime: String)
private class Loaded(val item: Item, val rgb: com.facesorter.core.Rgb?)

class ScanService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") { ScanState.cancel = true; return START_NOT_STICKY }
        if (job?.isActive == true) return START_NOT_STICKY
        val mode = intent?.getStringExtra("mode") ?: "gallery"
        val album = intent?.getStringExtra("album")
        val thr = intent?.getFloatExtra("thr", 0.40f) ?: 0.40f
        val everyone = intent?.getBooleanExtra("everyone", true) ?: true
        val fromMs = intent?.getLongExtra("fromMs", 0L) ?: 0L
        val toMs = intent?.getLongExtra("toMs", 0L) ?: 0L

        val ch = "scan"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(ch, "Scanning photos", NotificationManager.IMPORTANCE_LOW))
        fun notif(text: String, done: Int = 0, total: Int = 0): Notification =
            Notification.Builder(this, ch).setSmallIcon(R.drawable.ic_stat_orbit).setContentTitle("Face Orbit")
                .setContentText(text).setOngoing(true).setProgress(total, done, total == 0).build()
        startForeground(1, notif("Starting…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        wake = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "facesorter:scan").apply { acquire(6 * 60 * 60 * 1000L) }

        ScanState.cancel = false
        job = scope.launch {
            try {
                if (mode == "analyse") analyse { t, d, tot -> nm.notify(1, notif(t, d, tot)) }
                else if (mode == "tidy") tidy { t, d, tot -> nm.notify(1, notif(t, d, tot)) }
                else if (mode == "drive" || mode == "drivesave") {
                    val report = { what: String, d: Int, tot: Int ->
                        ScanState.ui.value = ScanUi(running = true, phase = what, done = d, total = tot)
                        if (d % 5 == 0) nm.notify(1, notif(if (tot > 0) "$what $d / $tot" else what, d, tot))
                    }
                    ScanState.ui.value = ScanUi(running = true, phase = "Starting")
                    val message = if (mode == "drive") driveScan(applicationContext, report) else driveSave(applicationContext, report)
                    ScanState.ui.value = ScanUi(phase = "Done", message = message)
                }
                else if (mode == "text") {
                    ScanState.ui.value = ScanUi(running = true, phase = "Starting")
                    val message = TextIndex.scan(applicationContext, intent?.getBooleanExtra("screenshots", true) ?: true) { what, d, tot ->
                        ScanState.ui.value = ScanUi(running = true, phase = what, done = d, total = tot)
                        if (d % 5 == 0) nm.notify(1, notif("$what $d / $tot", d, tot))
                    }
                    ScanState.ui.value = ScanUi(phase = "Done", message = message)
                }
                else if (mode == "gupload" || mode == "gsave") group(mode, intent?.getStringExtra("group"), intent?.getBooleanExtra("onlyMine", true) ?: true) { t, d, tot -> nm.notify(1, notif(t, d, tot)) }
                else run(mode, album, thr, everyone, fromMs, toMs) { t, d, tot -> nm.notify(1, notif(t, d, tot)) }
            } catch (e: Throwable) {
                ScanState.ui.value = ScanState.ui.value.copy(running = false, message = "Error: ${e.message}")
            } finally {
                wake?.let { if (it.isHeld) it.release() }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun run(mode: String, album: String?, thr: Float, everyone: Boolean, fromMs: Long, toMs: Long, notify: (String, Int, Int) -> Unit) {
        val ctx = applicationContext
        Engines.fallenBack = false
        val engine = Engines.get(ctx)                   // first: if Accurate cannot load, the files below must already be the Fast ones
        val store = PeopleStore(ctx)
        if (store.people.isEmpty() && !everyone) { ScanState.ui.value = ScanUi(message = "Add at least one person first"); return }
        val cache = EmbCache(ctx)

        ScanState.ui.value = ScanUi(running = true, phase = "Listing photos…")
        val items: List<Item> = if (mode == "picked") {
            ScanState.pickedUris.map { u -> Gallery.nameAndMime(ctx, u).let { Item("u:$u", u, it.first, it.second) } }
        } else {
            Gallery.images(ctx, if (mode == "album") album else null, fromMs, toMs).map { Item(it.key, it.uri, it.name, it.mime) }
        }
        val todo = items.filter { it.key !in cache.map }
        var done = 0
        val total = todo.size
        ScanState.ui.value = ScanUi(running = true, phase = "Reading faces (${items.size - total} already done)", done = 0, total = total)

        // decode on IO threads; one or two readers run the neural nets, depending on the phone
        val recent = ArrayDeque<String>()
        val sharp = HashMap<String, Float>()
        val readers = readerCount(ctx)
        val ch = Channel<Loaded>(2)
        val lock = Any()
        coroutineScope {
            launch(Dispatchers.IO) {
                todo.chunked(readers + 1).forEach { part ->
                    if (ScanState.cancel) return@forEach
                    part.map { async { Loaded(it, ImageIO.load(ctx, it.uri, 1280)) } }.awaitAll().forEach { ch.send(it) }
                }
                ch.close()
            }
            repeat(readers) {
                launch(Dispatchers.Default) {
                    while (true) {
                        val l = ch.receiveCatching().getOrNull() ?: break
                        if (ScanState.cancel) continue
                        val faces = l.rgb?.let { img ->
                            try {
                                engine.facesWithEmbeddings(img).map { CachedFace(it.face.score, it.face.width / img.w, it.emb) }
                            } catch (e: Throwable) { emptyList() }
                        } ?: emptyList()
                        if (ScanState.cancel) continue
                        cache.put(l.item.key, faces)
                        val quality = l.rgb?.let { if (faces.isNotEmpty()) Quality.of(it) else null }
                        synchronized(lock) {
                            quality?.let { sharp[l.item.key] = it }
                            done++
                            if (l.rgb != null) { recent.addLast(l.item.key); while (recent.size > 18) recent.removeFirst() }
                            if (done % 10 == 0 || (done <= 18 && done % 3 == 0)) {
                                cache.flush()
                                ScanState.ui.value = ScanState.ui.value.copy(phase = "Reading faces", done = done, recent = recent.toList())
                                notify("Reading faces $done / $total", done, total)
                            }
                        }
                    }
                }
            }
        }
        cache.flush()
        Quality.save(ctx, sharp)
        if (ScanState.cancel) {
            ScanState.ui.value = ScanState.ui.value.copy(running = false, message = "Stopped. Progress is saved; press Start again to continue.")
            return
        }

        // match only: nothing is copied. Each person keeps the list of photo keys where they were found.
        ScanState.ui.value = ScanState.ui.value.copy(phase = "Finding people…", done = 0)
        val counts = LinkedHashMap<String, Int>()
        val scannedKeys = items.map { it.key }.toSet()
        for (p in store.people) {
            val found = items.filter { it.key in cache.map && cache.map[it.key]!!.any { f -> f.widthFrac >= 0.03f && p.sim(f.emb) >= maxOf(thr, p.strict) } }
                .map { it.key }.filter { it !in p.removed }
            p.matches.removeAll(scannedKeys)        // re-evaluate everything in this scan with the current strictness
            p.matches.addAll(found)
            p.matches.addAll(p.added)               // the user's own choices always win
            counts[p.name] = p.matches.size
        }
        store.save()
        if (everyone) {
            ScanState.ui.value = ScanState.ui.value.copy(phase = "Finding everyone…")
            notify("Finding everyone…", 0, 0)
            findEveryone(ctx, store, cache, items.map { it.key }.filter { it in cache.map }, thr, engine) { what, n, all ->
                ScanState.ui.value = ScanState.ui.value.copy(phase = what, done = n, total = all)
                if (n % 5 == 0) notify("$what $n / $all", n, all)
            }
            if (!ScanState.cancel) {
                ScanState.ui.value = ScanState.ui.value.copy(phase = "Joining albums of the same person…", total = 0)
                notify("Joining albums of the same person…", 0, 0)
                tidyPeople(ctx, store, cache)
            }
            counts.clear()
            store.people.forEach { counts[it.name] = it.matches.size }
        }
        // number of faces per found photo (for the Single / Group filters)
        FaceCounts.save(ctx, store.people.flatMap { it.matches }.toSet().associateWith { cache.map[it]?.size ?: 0 })
        ScanState.ui.value = ScanUi(running = false, phase = "Done", done = total, total = total, perPerson = counts,
            message = if (Engines.fallenBack) "Done with Fast recognition: the Accurate model could not start on this phone."
                else "Done. Open People to see everyone.")
    }

    /** Group sharing: send photos to a group, or save a group's photos to this phone. */
    private suspend fun group(mode: String, groupId: String?, onlyMine: Boolean, notify: (String, Int, Int) -> Unit) {
        val ctx = applicationContext
        val group = Memberships.load(ctx).firstOrNull { it.groupId == groupId } ?: return
        val what = if (mode == "gupload") "Adding photos" else "Saving photos"
        ScanState.ui.value = ScanUi(running = true, phase = what)
        notify(what, 0, 0)
        val progress = { done: Int, total: Int, _: Int ->
            ScanState.ui.value = ScanUi(running = true, phase = what, done = done, total = total)
            notify("$what $done / $total", done, total)
        }
        val message = if (mode == "gupload") {
            val uris = ScanState.pickedUris
            val keys = ScanState.pickedKeys
            uploadToGroup(ctx, group, uris.mapIndexed { i, u -> (keys.getOrNull(i) ?: "u:$u") to u }, progress)
        } else downloadGroup(ctx, group, onlyMine, progress)
        ScanState.ui.value = ScanUi(phase = "Done", message = message)
    }

    /** Join duplicate albums using the faces already read. */
    private fun tidy(notify: (String, Int, Int) -> Unit) {
        val ctx = applicationContext
        ScanState.ui.value = ScanUi(running = true, phase = "Joining albums of the same person…")
        notify("Joining albums of the same person…", 0, 0)
        val store = PeopleStore(ctx)
        val removed = tidyPeople(ctx, store, EmbCache(ctx)) { n, all ->
            ScanState.ui.value = ScanState.ui.value.copy(done = n, total = all)
        }
        val ask = SameAsk.load(ctx, store.people).size
        ScanState.ui.value = ScanUi(phase = "Done", message = "$removed duplicate albums joined. $ask pairs need your yes or no (People tab).")
    }

    /** "Best & clean": looks at every photo not checked yet. */
    private suspend fun analyse(notify: (String, Int, Int) -> Unit) {
        val ctx = applicationContext
        ScanState.ui.value = ScanUi(running = true, phase = "Listing photos…")
        val images = Gallery.images(ctx, null)
        val attrs = Attrs.load(ctx)
        val todo = images.filter { it.key !in attrs }
        var done = 0
        Analyzer(ctx).use { a ->
            for (img in todo) {
                if (ScanState.cancel) break
                val shot = img.name.contains("screenshot", true) || img.bucket.contains("screenshot", true)
                a.analyze(ctx, img.key, shot)?.let { attrs[img.key] = it }
                done++
                if (done % 10 == 0 || done == todo.size) {
                    ScanState.ui.value = ScanUi(running = true, phase = "Checking photos", done = done, total = todo.size)
                    notify("Checking photos $done / ${todo.size}", done, todo.size)
                }
                if (done % 200 == 0) Attrs.save(ctx, attrs)
            }
        }
        Attrs.save(ctx, attrs)
        ScanState.ui.value = ScanUi()
    }

    /** Android 15+ gives this kind of background work 6 hours a day; stop cleanly instead of being crashed. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        ScanState.cancel = true
        ScanState.ui.value = ScanState.ui.value.copy(running = false,
            message = "Android paused the scan after 6 hours. Progress is saved: press Start to continue.")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
