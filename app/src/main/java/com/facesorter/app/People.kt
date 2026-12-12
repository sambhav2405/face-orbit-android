package com.facesorter.app

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.facesorter.core.FaceEngine
import com.facesorter.core.Tidy
import org.json.JSONArray
import java.io.File

// ------------------------------------------------------------------ the user's own corrections
fun movePhotos(store: PeopleStore, from: Person, to: Person?, keys: Set<String>) {
    from.matches.removeAll(keys); from.added.removeAll(keys); from.removed.addAll(keys)
    to?.let { it.removed.removeAll(keys); it.added.addAll(keys); it.matches.addAll(keys) }
    store.save()
}

/**
 * Breaks a mixed album (often children, who look alike to the model) into tighter ones.
 * Returns how many albums were made. Photos that fit none of them stay where they were.
 */
fun splitAlbum(ctx: Context, store: PeopleStore, p: Person): Int {
    val cache = EmbCache(ctx)
    val grouper = com.facesorter.core.FaceGrouper(0.55f)
    for (key in p.matches.toList()) {
        if (key in p.added) continue
        val face = cache.map[key]?.maxByOrNull { p.sim(it.emb) } ?: continue
        grouper.newPhoto()
        grouper.add(key, face.emb, face.widthFrac * face.score)
    }
    val groups = grouper.groups.filter { it.keys.size >= 2 }.sortedByDescending { it.keys.size }
    if (groups.size < 2) return 0
    var number = store.people.mapNotNull { it.name.removePrefix("Person ").toIntOrNull() }.maxOrNull() ?: 0
    var made = 0
    val engine = Engines.get(ctx)
    for (g in groups) {
        val img = ImageIO.load(ctx, Gallery.keyToUri(g.bestKey), 1280) ?: continue
        val c = g.centroid
        val face = engine.facesWithEmbeddings(img).maxByOrNull { FaceEngine.dot(it.emb, c) } ?: continue
        val id = java.util.UUID.randomUUID().toString()
        val thumb = File(ctx.filesDir, "thumb_$id.jpg")
        ImageIO.saveBitmap(ImageIO.faceBitmap(img, face.face, 192), thumb)
        val part = Person(id, "Person ${++number}", c, thumb.absolutePath)
        part.strict = 0.55f
        part.matches.addAll(g.keys); part.added.addAll(g.keys)
        store.people.add(part)
        p.matches.removeAll(g.keys); p.removed.addAll(g.keys)
        made++
    }
    p.strict = 0.55f
    if (made > 0 && p.matches.isEmpty()) store.remove(p) else store.save()
    return made
}

// ------------------------------------------------------------------ keeping one album per person
private val autoName = Regex("Person \\d+")
val Person.isNamed: Boolean get() = !autoName.matches(name)

/** `other` joins `keep`. Its face examples are kept, so angles it knew are still recognised. */
fun absorb(keep: Person, other: Person) {
    keep.matches.addAll(other.matches)
    keep.added.addAll(other.added)
    keep.removed.addAll(other.removed)
    keep.removed.removeAll(keep.matches)
    for (e in listOf(other.emb) + other.more) if (keep.more.size < 16 && keep.sim(e) < 0.92f) keep.more.add(e)
}

private fun keeperFirst(list: List<Person>) = list.sortedWith(compareByDescending<Person> { it.isNamed }.thenByDescending { it.matches.size })

/** Merge the albums the user selected. */
fun mergeMany(store: PeopleStore, ids: Collection<String>) {
    val chosen = keeperFirst(store.people.filter { it.id in ids })
    if (chosen.size < 2) return
    for (other in chosen.drop(1)) { absorb(chosen[0], other); store.people.remove(other); File(other.thumb).delete() }
    store.save()
}

/** The "same person?" questions and the "no" answers. */
object SameAsk {
    private fun file(ctx: Context) = FaceModel.file(ctx, "same.json")
    private fun noFile(ctx: Context) = FaceModel.file(ctx, "notsame.txt")
    private fun pairKey(a: String, b: String) = if (a < b) "$a|$b" else "$b|$a"

    fun load(ctx: Context, people: List<Person>): List<Pair<Person, Person>> = try {
        val byId = people.associateBy { it.id }
        val no = rejected(ctx)
        val arr = JSONArray(file(ctx).readText())
        (0 until arr.length()).mapNotNull { i ->
            val p = arr.getJSONArray(i)
            val a = byId[p.getString(0)]; val b = byId[p.getString(1)]
            if (a == null || b == null || pairKey(a.id, b.id) in no) null else a to b
        }
    } catch (_: Exception) { emptyList() }

    fun save(ctx: Context, list: List<Tidy.Ask>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONArray().put(it.a).put(it.b)) }
        file(ctx).writeText(arr.toString())
    }

    fun rejected(ctx: Context): Set<String> = try { noFile(ctx).readLines().toSet() } catch (_: Exception) { emptySet() }
    fun reject(ctx: Context, a: String, b: String) = noFile(ctx).appendText(pairKey(a, b) + "\n")
    fun isRejected(no: Set<String>, a: String, b: String) = pairKey(a, b) in no
}

/** Backup taken before the automatic merge, so it can be undone. */
object TidyUndo {
    private fun file(ctx: Context) = FaceModel.file(ctx, "people.before_tidy.json")
    fun keep(ctx: Context) { FaceModel.file(ctx, "people.json").takeIf { it.exists() }?.copyTo(file(ctx), overwrite = true) }
    fun available(ctx: Context) = file(ctx).exists()
    fun restore(ctx: Context) {
        if (!file(ctx).exists()) return
        file(ctx).copyTo(FaceModel.file(ctx, "people.json"), overwrite = true)
        file(ctx).delete()
    }
}

/** Joins albums of the same person using the faces already read (photos are not read again). Returns albums removed. */
fun tidyPeople(ctx: Context, store: PeopleStore, cache: EmbCache, progress: (Int, Int) -> Unit = { _, _ -> }): Int {
    if (store.people.size < 2) { SameAsk.save(ctx, emptyList()); return 0 }
    fun faceIn(p: Person, key: String): CachedFace? {
        var best: CachedFace? = null
        var s = 0.40f
        for (f in cache.map[key] ?: return null) { val v = p.sim(f.emb); if (v >= s) { s = v; best = f } }
        return best
    }
    val byId = store.people.associateBy { it.id }
    val infos = store.people.mapIndexed { n, p ->
        if (n % 10 == 0) progress(n, store.people.size)
        val sum = FloatArray(512)
        var found = 0
        for (k in p.matches) faceIn(p, k)?.let { f -> for (i in 0 until 512) sum[i] += f.emb[i]; found++ }
        Tidy.Info(p.id, if (found > 0) FaceEngine.l2(sum) else p.emb, listOf(p.emb) + p.more, p.matches.size,
            (if (p.isNamed) 10_000_000 else 0) + p.matches.size)
    }
    val no = SameAsk.rejected(ctx)
    val result = Tidy.plan(infos, blocked = block@{ x, y ->
        val a = byId.getValue(x); val b = byId.getValue(y)
        if (SameAsk.isRejected(no, x, y) || a.strict > 0f || b.strict > 0f || (a.isNamed && b.isNamed && !a.name.equals(b.name, true))) return@block true
        // two different faces in one photo = two different people
        val (small, large) = if (a.matches.size <= b.matches.size) a to b else b to a
        val limit = maxOf(1, small.matches.size * 3 / 100)
        var clash = 0
        for (k in small.matches) {
            if (k !in large.matches) continue
            val f = faceIn(small, k) ?: continue
            val g = faceIn(large, k) ?: continue
            if (f !== g && ++clash > limit) return@block true
        }
        false
    })
    var removed = 0
    if (result.merges.isNotEmpty()) {
        TidyUndo.keep(ctx)
        for (group in result.merges) {
            val keep = byId.getValue(group.first())
            for (id in group.drop(1)) { val other = byId.getValue(id); absorb(keep, other); store.people.remove(other); removed++ }
        }
        store.save()
    }
    SameAsk.save(ctx, result.ask)
    return removed
}

/** Asks about one uncertain pair at a time. */
@Composable
fun SamePersonDialog(pairs: List<Pair<Person, Person>>, onYes: (Person, Person) -> Unit, onNo: (Person, Person) -> Unit, onClose: () -> Unit) {
    val (a, b) = pairs.firstOrNull() ?: return
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Same person?") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    for (p in listOf(a, b)) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        AsyncImage(File(p.thumb), p.name, Modifier.size(104.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                        Text(p.name, style = MaterialTheme.typography.titleSmall)
                        Text("${p.matches.size} photos", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Spacer(Modifier.height(8.dp))
                for (p in listOf(a, b)) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
                    p.matches.take(4).forEach { k -> AsyncImage(Gallery.keyToUri(k), null, Modifier.size(56.dp), contentScale = ContentScale.Crop) }
                }
                Text("${pairs.size} to check", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = { Button(onClick = { onYes(a, b) }) { Text("Yes, join") } },
        dismissButton = {
            Row {
                TextButton(onClick = onClose) { Text("Later") }
                OutlinedButton(onClick = { onNo(a, b) }) { Text("No") }
            }
        },
    )
}
