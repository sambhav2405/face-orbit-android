package com.facesorter.app

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PersonScreen(
    p: Person,
    people: List<Person>,
    store: PeopleStore,
    onChanged: () -> Unit,
    onBack: () -> Unit,
    initialWithIds: Set<String> = emptySet(),
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var filter by remember { mutableStateOf("All") }
    var month by remember { mutableStateOf<String?>(null) }
    var withIds by remember(p.id, initialWithIds) { mutableStateOf(initialWithIds) }
    var withQuery by remember { mutableStateOf("") }
    var showWithSearch by remember { mutableStateOf(false) }
    var showPeoplePicker by remember { mutableStateOf(false) }
    var pickerSearch by remember { mutableStateOf("") }
    var counts by remember { mutableStateOf(emptyMap<String, Int>()) }
    var quality by remember { mutableStateOf(emptyMap<String, Float>()) }
    var months by remember { mutableStateOf(emptyMap<String, String>()) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { Triple(FaceCounts.load(ctx), Quality.load(ctx), photoMonths(ctx)) }.let { counts = it.first; quality = it.second; months = it.third }
    }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var viewing by remember { mutableStateOf<Int?>(null) }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var merging by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var splitting by remember { mutableStateOf(false) }

    val baseWithKeys = remember(p.matches.size, people, withIds) {
        val others = people.filter { it.id in withIds }.map { it.matches.toHashSet() }
        p.matches.filter { k -> others.all { k in it } }.toHashSet()
    }
    val coPeople = remember(p.id, people, withIds, baseWithKeys) {
        people.filter { it.id != p.id }
            .map { o ->
                val sharedNow = o.matches.count { it in baseWithKeys }
                Triple(o, sharedNow, o.id in withIds)
            }
            .sortedWith(compareByDescending<Triple<Person, Int, Boolean>> { it.third }.thenByDescending { it.second }.thenByDescending { it.first.matches.size })
    }
    val keys = remember(p.matches.size, filter, month, withIds, counts, quality, months) {
        val others = people.filter { it.id in withIds }
        val base = p.matches.toList().reversed().filter { k ->
            others.all { k in it.matches } && (month == null || months[k] == month) &&
                when (filter) { "Single" -> counts[k] == 1; "Group" -> (counts[k] ?: 0) >= 3; else -> true }
        }
        if (filter == "Best") base.sortedByDescending { quality[it] ?: 0f }.take(20) else base
    }
    val monthList = remember(p.matches.size, months) { p.matches.mapNotNull { months[it] }.distinct() }
    LaunchedEffect(keys) { selected = selected.intersect(keys.toSet()) }
    val selecting = selected.isNotEmpty()
    BackHandler(enabled = selecting) { selected = emptySet() }
    val targets = { if (selecting) keys.filter { it in selected } else keys }

    Box(Modifier.fillMaxSize()) {
        Scaffold(topBar = {
            TopAppBar(
                title = { Text(if (selecting) "${selected.size} selected" else "${p.name} · ${keys.size}") },
                navigationIcon = { IconButton(onClick = { if (selecting) selected = emptySet() else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (selecting) IconButton(onClick = {
                        val list = targets()
                        if (list.size > 100) Toast.makeText(ctx, "Sharing first 100 selected photos", Toast.LENGTH_SHORT).show()
                        shareImages(ctx, list.take(100), whatsapp = false)
                    }) { Icon(Icons.Default.Share, "Share selected photos") }
                    if (people.size > 1) IconButton(onClick = { pickerSearch = ""; showPeoplePicker = true }) {
                        Icon(Icons.Default.People, "Photos with other people")
                    }
                    if (keys.isNotEmpty()) IconButton(onClick = { selected = if (selected.size == keys.size) emptySet() else keys.toSet() }) { Icon(Icons.Default.SelectAll, "Select all") }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { menu = false; renaming = true })
                        DropdownMenuItem(text = { Text("Merge another person into this") }, enabled = people.size > 1, onClick = { menu = false; merging = true })
                        DropdownMenuItem(text = { Text("Split mixed album") }, enabled = p.matches.size > 3 && !busy, onClick = { menu = false; splitting = true })
                        DropdownMenuItem(text = { Text("Share as PDF album (up to 60)") }, enabled = keys.isNotEmpty() && !busy, onClick = {
                            menu = false; busy = true
                            val list = targets()
                            scope.launch {
                                try { val f = withContext(Dispatchers.Default) { makeAlbum(ctx, p.name, list) }; sharePdf(ctx, f) }
                                catch (e: Throwable) { Toast.makeText(ctx, "Could not make the album", Toast.LENGTH_LONG).show() }
                                busy = false
                            }
                        })
                    }
                },
            )
        }, bottomBar = {
            AnimatedVisibility(selecting, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                Column {
                    Surface(tonalElevation = 6.dp) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            FilledTonalButton(modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp), enabled = people.size > 1, onClick = { moving = true }) { FitText("Move to person") }
                            OutlinedButton(modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp), onClick = {
                                movePhotos(store, p, null, selected); selected = emptySet(); onChanged()
                            }) { FitText("Not this person") }
                        }
                    }
                    PhotoActions(targets()) { gone -> p.matches.removeAll(gone); p.added.removeAll(gone); store.save(); selected = emptySet(); onChanged() }
                }
            }
        }) { pad ->
            Column(Modifier.padding(pad).fillMaxSize()) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (f in listOf("All", "Best", "Single", "Group")) FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f) })
                    if (people.size > 1) {
                        FilterChip(
                            selected = withIds.isNotEmpty(),
                            onClick = { pickerSearch = ""; showPeoplePicker = true },
                            leadingIcon = { Icon(Icons.Default.People, null, Modifier.size(18.dp)) },
                            label = { Text(if (withIds.isEmpty()) "Together with..." else "Together (${withIds.size})") },
                        )
                        FilterChip(
                            selected = showWithSearch,
                            onClick = { showWithSearch = !showWithSearch; if (!showWithSearch) withQuery = "" },
                            leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(18.dp)) },
                            label = { Text("Search person") },
                        )
                    }
                    val chipList = remember(coPeople, withQuery) {
                        val q = withQuery.trim()
                        val filtered = if (q.isEmpty()) coPeople.filter { it.third || it.second > 0 }.ifEmpty { coPeople }
                        else coPeople.filter { it.first.name.contains(q, ignoreCase = true) }
                        filtered.take(25)
                    }
                    chipList.forEach { (o, shared, on) ->
                        FilterChip(
                            selected = on,
                            onClick = { withIds = if (on) withIds - o.id else withIds + o.id },
                            leadingIcon = {
                                AsyncImage(
                                    java.io.File(o.thumb), null,
                                    Modifier.size(20.dp).clip(CircleShape),
                                    contentScale = ContentScale.Crop,
                                )
                            },
                            label = { Text(if (shared > 0) "With ${o.name} ($shared)" else "With ${o.name}") },
                        )
                    }
                }
                if (showWithSearch && people.size > 1) {
                    Box(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                        SearchField(withQuery, { withQuery = it }, "Type person name or number")
                    }
                }
                if (monthList.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    monthList.forEach { m -> FilterChip(selected = month == m, onClick = { month = if (month == m) null else m }, label = { Text(m) }) }
                }
                if (keys.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(if (p.matches.isEmpty()) "No photos found yet.\nGo to Scan photos and press Start." else "No photos match this filter.", Modifier.padding(32.dp))
                    }
                } else LazyVerticalGrid(GridCells.Adaptive(112.dp), Modifier.weight(1f), contentPadding = PaddingValues(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    items(keys, key = { it }) { k ->
                        val isSel = k in selected
                        val scale by animateFloatAsState(if (isSel) 0.84f else 1f, spring(Spring.DampingRatioMediumBouncy), label = "sel")
                        val uri = remember(k) { Gallery.keyToUri(k) }
                        Box(
                            Modifier.animateItem().aspectRatio(1f).graphicsLayer { scaleX = scale; scaleY = scale }
                                .clip(RoundedCornerShape(if (isSel) 12.dp else 2.dp))
                                .combinedClickable(
                                    onClick = { if (selecting) selected = if (isSel) selected - k else selected + k else viewing = keys.indexOf(k) },
                                    onLongClick = { selected = if (isSel) selected - k else selected + k },
                                ),
                        ) {
                            AsyncImage(uri, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            if (isSel) Box(Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Check, "Selected", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
        viewing?.let { start -> Viewer(keys, start) { viewing = null } }
    }

    if (moving) AlertDialog(onDismissRequest = { moving = false }, title = { Text("Move ${selected.size} photo(s) to") },
        text = {
            val others = remember { people.filter { it.id != p.id }.sortedWith(compareByDescending<Person> { it.isNamed }.thenByDescending { it.matches.size }) }
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 380.dp)) {
                items(others.size) { i ->
                    val o = others[i]
                    TextButton(modifier = Modifier.fillMaxWidth(), onClick = {
                        movePhotos(store, p, o, selected)
                        Toast.makeText(ctx, "Moved to ${o.name}", Toast.LENGTH_SHORT).show()
                        selected = emptySet(); moving = false; onChanged()
                    }) {
                        AsyncImage(java.io.File(o.thumb), null, Modifier.size(40.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                        Spacer(Modifier.width(12.dp)); Text("${o.name} (${o.matches.size})", Modifier.weight(1f))
                    }
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onClick = { moving = false }) { Text("Cancel") } })
    if (splitting) AlertDialog(onDismissRequest = { splitting = false }, title = { Text("Split ${p.name}?") },
        text = { Text("Faces that are very close stay together; the rest go into new albums. Use it when one album holds different people. Your photos are not touched, but this cannot be undone.") },
        confirmButton = {
            TextButton(onClick = {
                splitting = false; busy = true
                scope.launch {
                    val made = withContext(Dispatchers.Default) { splitAlbum(ctx, store, p) }
                    busy = false
                    Toast.makeText(ctx, if (made > 0) "Made $made albums" else "Could not split it. Select photos and move them by hand.", Toast.LENGTH_LONG).show()
                    onChanged()
                }
            }) { Text("Split") }
        },
        dismissButton = { TextButton(onClick = { splitting = false }) { Text("Cancel") } })

    if (renaming) {
        var name by remember { mutableStateOf(p.name) }
        AlertDialog(onDismissRequest = { renaming = false }, title = { Text("Name this person") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { renamePerson(store, p.id, name); renaming = false; onChanged() }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } })
    }
    if (merging) AlertDialog(onDismissRequest = { merging = false }, title = { Text("Merge into ${p.name}") },
        text = {
            Column(Modifier.heightIn(max = 360.dp)) {
                androidx.compose.foundation.lazy.LazyColumn {
                    items(people.filter { it.id != p.id }.size) { i ->
                        val o = people.filter { it.id != p.id }[i]
                        TextButton(onClick = { mergePeople(store, p.id, o.id); merging = false; onChanged() }) {
                            AsyncImage(java.io.File(o.thumb), null, Modifier.size(40.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                            Spacer(Modifier.width(12.dp)); Text("${o.name} (${o.matches.size} photos)")
                        }
                    }
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onClick = { merging = false }) { Text("Cancel") } })

    if (showPeoplePicker) Dialog(
        onDismissRequest = { showPeoplePicker = false },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val visiblePeople = remember(coPeople, pickerSearch) {
            val q = pickerSearch.trim()
            if (q.isEmpty()) coPeople else coPeople.filter { it.first.name.contains(q, ignoreCase = true) }
        }
        Surface(
            Modifier.fillMaxWidth(0.95f).fillMaxHeight(0.90f),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.background,
            tonalElevation = 8.dp,
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { showPeoplePicker = false }) { Icon(Icons.Default.Close, "Close") }
                    Column(Modifier.weight(1f)) {
                        Text("Photos of ${p.name} with…", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (withIds.isEmpty()) "Tap one or more faces below" else "${keys.size} combined photos (${withIds.size} selected)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (withIds.isNotEmpty()) TextButton(onClick = { withIds = emptySet() }) { Text("Clear") }
                }
                Box(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    SearchField(pickerSearch, { pickerSearch = it }, "Search person by name or number")
                }
                if (visiblePeople.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("No matching people found", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    LazyVerticalGrid(
                        GridCells.Adaptive(96.dp),
                        Modifier.weight(1f).fillMaxWidth(),
                        contentPadding = PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        items(visiblePeople, key = { it.first.id }) { (o, shared, on) ->
                            Column(
                                Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                    .clickable { withIds = if (on) withIds - o.id else withIds + o.id }
                                    .padding(6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box {
                                    AsyncImage(
                                        java.io.File(o.thumb), null,
                                        Modifier.fillMaxWidth().aspectRatio(1f).clip(CircleShape)
                                            .then(if (on) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier)
                                            .background(MaterialTheme.colorScheme.surfaceVariant),
                                        contentScale = ContentScale.Crop,
                                    )
                                    if (on) {
                                        Box(
                                            Modifier.align(Alignment.BottomEnd).padding(4.dp).size(22.dp)
                                                .clip(CircleShape).background(MaterialTheme.colorScheme.primary),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(Icons.Default.Check, "Selected", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(14.dp))
                                        }
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(o.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                                Text(
                                    if (shared > 0) "$shared together" else "${o.matches.size} photos",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (shared > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (shared > 0) FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                }
                Surface(tonalElevation = 4.dp) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (withIds.isNotEmpty()) {
                            Button(onClick = { showPeoplePicker = false }, modifier = Modifier.fillMaxWidth()) {
                                Text("Show ${keys.size} combined photos")
                            }
                        } else {
                            OutlinedButton(onClick = { showPeoplePicker = false }, modifier = Modifier.fillMaxWidth()) {
                                Text("Done")
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Opens the phone's gallery app straight away; Android only asks "which app" if none of the usual ones is there. */
fun openInGallery(ctx: android.content.Context, uri: android.net.Uri) {
    val view = android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, "image/*")
        .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    for (app in listOf("com.google.android.apps.photos", "com.sec.android.gallery3d", "com.miui.gallery",
        "com.coloros.gallery3d", "com.oneplus.gallery", "com.vivo.gallery", "com.android.gallery3d")) {
        try { ctx.startActivity(android.content.Intent(view).setPackage(app)); return }
        catch (_: android.content.ActivityNotFoundException) { }
        catch (_: SecurityException) { }
    }
    try { ctx.startActivity(view) } catch (_: Exception) { android.widget.Toast.makeText(ctx, "No gallery app found", android.widget.Toast.LENGTH_SHORT).show() }
}

/** Full screen, swipe left/right, pinch to zoom. */
@Composable
fun Viewer(keys: List<String>, start: Int, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val pager = rememberPagerState(initialPage = start.coerceIn(0, (keys.size - 1).coerceAtLeast(0))) { keys.size }
    var zoom by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(pager.currentPage) { zoom = 1f }
    BackHandler { onClose() }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = zoom <= 1.01f) { page ->
            AsyncImage(
                Gallery.keyToUri(keys[page]), null,
                Modifier.fillMaxSize()
                    .pointerInput(page) {
                        awaitPointerEventScopeZoom { factor -> zoom = (zoom * factor).coerceIn(1f, 5f) }
                    }
                    .graphicsLayer { if (page == pager.currentPage) { scaleX = zoom; scaleY = zoom } },
                contentScale = ContentScale.Fit,
            )
        }
        Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close", tint = Color.White) }
            Text("${pager.currentPage + 1} / ${keys.size}", color = Color.White, modifier = Modifier.weight(1f))
            androidx.compose.material3.TextButton(onClick = { openInGallery(ctx, Gallery.keyToUri(keys[pager.currentPage])) }) { Text("Gallery", color = Color.White) }
            IconButton(onClick = { shareImages(ctx, listOf(keys[pager.currentPage]), whatsapp = false) }) { Icon(Icons.Default.Share, "Share", tint = Color.White) }
        }
    }
}

/** Two-finger pinch only, so one-finger swipes still reach the pager. */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.awaitPointerEventScopeZoom(onZoom: (Float) -> Unit) {
    awaitPointerEventScope {
        var last = 0f
        while (true) {
            val e = awaitPointerEvent()
            val down = e.changes.filter { it.pressed }
            if (down.size >= 2) {
                val d = (down[0].position - down[1].position).getDistance()
                if (last > 0f) onZoom(d / last)
                last = d
                down.forEach { it.consume() }
            } else last = 0f
        }
    }
}
