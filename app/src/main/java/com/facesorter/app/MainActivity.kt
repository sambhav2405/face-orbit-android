package com.facesorter.app

import androidx.compose.material.icons.filled.Refresh
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import android.content.ActivityNotFoundException
import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.facesorter.core.FaceEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** An invite opened from a link, waiting for the Groups tab. */
private val pendingInvite = mutableStateOf<String?>(null)

class MainActivity : ComponentActivity() {
    private fun takeInvite(i: Intent?) {
        i?.data?.takeIf { it.scheme == "faceorbit" }?.let { pendingInvite.value = Uri.decode(it.toString()) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeInvite(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Updater.check(this, "face-orbit-android", if (BuildConfig.BUILD_TYPE == "pro") "FaceOrbitPro.apk" else "FaceOrbit.apk")
        if (savedInstanceState == null) takeInvite(intent)
        Look.load(this)
        FaceModel.moveAlbumsForPlay(this)
        FaceModel.importFromOriginal(this)
        setContent {
            val d = androidx.compose.ui.platform.LocalDensity.current
            val bright = Look.barStyle == "classic" || !Look.dark
            SideEffect {
                androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply { isAppearanceLightStatusBars = true; isAppearanceLightNavigationBars = bright }
            }
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density * Look.density, d.fontScale)) {
                MaterialTheme(colorScheme = appColors(), shapes = AppShapes, typography = AppType) { Surface(Modifier.fillMaxSize()) { App() } }
            }
        }
    }
}

/** Photos circling on a 3D globe. Only layer transforms change each frame, so it stays light on the phone. */
@Composable
fun Orbit(items: List<Any>) {
    val ctx = LocalContext.current
    val spin = rememberInfiniteTransition(label = "orbit").animateFloat(0f, (2 * Math.PI).toFloat(),
        infiniteRepeatable(tween(16000, easing = LinearEasing)), label = "angle")
    Box(Modifier.fillMaxWidth().height(250.dp), contentAlignment = Alignment.Center) {
        val n = items.size
        items.forEachIndexed { i, k ->
            val y = if (n <= 1) 0f else 1f - 2f * (i + 0.5f) / n
            val r = kotlin.math.sqrt(1f - y * y)
            val a0 = i * 2.399963f
            val request = remember(k) { coil.request.ImageRequest.Builder(ctx).data(if (k is String) Gallery.keyToUri(k) else k).size(180).crossfade(true).build() }
            AsyncImage(request, null, Modifier.size(60.dp).graphicsLayer {
                val a = a0 + spin.value
                val z = kotlin.math.sin(a) * r
                translationX = kotlin.math.cos(a) * r * 130.dp.toPx()
                translationY = y * 92.dp.toPx() + z * 14.dp.toPx()
                val s = 0.62f + 0.42f * (z + 1f) / 2f
                scaleX = s; scaleY = s
                alpha = 0.3f + 0.7f * (z + 1f) / 2f
                shadowElevation = 0f
            }.zIndex(kotlin.math.sin(a0) * r).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
        }
    }
}

fun mediaPermission() =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

fun hasMedia(ctx: Context) = ContextCompat.checkSelfPermission(ctx, mediaPermission()) == PackageManager.PERMISSION_GRANTED

/** One reference photo: every face found in it (biggest first) + a thumbnail of each; `sel` = the face the user picked. */
class RefPhoto(val faces: List<com.facesorter.core.FaceEmb>, val thumbs: List<android.graphics.Bitmap>, var sel: Int = 0)

private fun analyzeRefs(ctx: Context, uris: List<Uri>): List<RefPhoto> {
    val engine = Engines.get(ctx)
    return uris.mapNotNull { u ->
        val img = ImageIO.load(ctx, u) ?: return@mapNotNull null
        val fs = engine.facesWithEmbeddings(img).sortedByDescending { it.face.width }
        if (fs.isEmpty()) null else RefPhoto(fs, fs.map { ImageIO.faceBitmap(img, it.face, 160) })
    }
}

private fun savePerson(ctx: Context, name: String, refs: List<RefPhoto>, store: PeopleStore): Person {
    val id = UUID.randomUUID().toString()
    val thumb = File(ctx.filesDir, "thumb_$id.jpg")
    ImageIO.saveBitmap(refs[0].thumbs[refs[0].sel], thumb)
    val p = Person(id, name, FaceEngine.centroid(refs.map { it.faces[it.sel].emb }), thumb.absolutePath)
    store.add(p)
    return p
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { PeopleStore(ctx, lazy = true) }
    var people by remember { mutableStateOf(store.people.toList()) }
    var loaded by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(enabled = tab != Look.HOME) { tab = Look.HOME }     // lowest priority: pages, dialogs and selections above it pop first
    var group by remember { mutableStateOf<Membership?>(null) }
    LaunchedEffect(pendingInvite.value) { if (pendingInvite.value != null) { tab = 4; group = null } }
    val ui by ScanState.ui.collectAsStateWithLifecycle()

    val notifPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val modelChanges by FaceModel.changes.collectAsStateWithLifecycle()
    LaunchedEffect(ui.running, modelChanges) {
        if (!ui.running) {
            // read the saved list away from the screen thread so scrolling never stutters
            val fresh = withContext(Dispatchers.IO) { PeopleStore(ctx).people.toList() }
            store.people.clear(); store.people.addAll(fresh); people = fresh
        }
        loaded = true
    }

    var openId by remember { mutableStateOf<String?>(null) }
    var openWithIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showSettings by remember { mutableStateOf(false) }
    var showLook by rememberSaveable { mutableStateOf(false) }
    var category by remember { mutableStateOf<Category?>(null) }
    var use by remember { mutableStateOf<Use?>(null) }
    BackHandler(enabled = openId != null) { openId = null; openWithIds = emptySet() }

    var showAbout by rememberSaveable { mutableStateOf(false) }
    if (showAbout) { AboutScreen { showAbout = false }; return }
    if (showRewind.value) { RewindScreen { showRewind.value = false }; return }
    if (showLook) { LookScreen { showLook = false }; return }
    category?.let { c -> CategoryScreen(c) { category = null }; return }
    use?.let { u -> SuggestScreen(u) { use = null }; return }
    group?.let { m -> GroupScreen(m) { group = null }; return }
    var drive by rememberSaveable { mutableStateOf(false) }
    if (drive) { DriveScreen { drive = false }; return }
    var words by rememberSaveable { mutableStateOf(false) }
    if (words) { TextSearchScreen { words = false }; return }

    AnimatedContent(
        targetState = openId,
        transitionSpec = {
            if (targetState != null) (slideInHorizontally(tween(320)) { it } + fadeIn(tween(320))) togetherWith (slideOutHorizontally(tween(320)) { -it / 4 } + fadeOut(tween(200)))
            else (slideInHorizontally(tween(320)) { -it / 4 } + fadeIn(tween(320))) togetherWith (slideOutHorizontally(tween(320)) { it } + fadeOut(tween(200)))
        },
        label = "screen",
    ) { id ->
        val person = people.firstOrNull { it.id == id }
        if (person != null) PersonScreen(
            person, people, store,
            onChanged = { people = store.people.toList() },
            onBack = { openId = null; openWithIds = emptySet() },
            initialWithIds = openWithIds,
        )
        else Scaffold(
            topBar = {
                CenterAlignedTopAppBar(
                    title = { Text(listOf(if (BuildConfig.BUILD_TYPE == "pro") "Face Orbit PRO" else "Face Orbit", "People", "Scan", "Best & clean", "Groups")[tab], fontWeight = FontWeight.SemiBold) },
                    actions = {
                        IconButton(onClick = { showSettings = true }) {
                            Icon(Icons.Default.Settings, "Settings")
                        }
                    },
                )
            },
            bottomBar = {
                NavigationBar {
                    val icons = listOf(Icons.Default.Home, Icons.Default.Face, Icons.Default.Search, Icons.Default.Star, Icons.Default.Share)
                    Look.tabs.forEach { i ->
                        NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Icon(icons[i], Look.tabNames[i]) }, label = { Text(Look.tabNames[i]) })
                    }
                }
            },
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                if (loaded) AnimatedContent(
                    targetState = tab,
                    transitionSpec = { fadeIn(tween(220, delayMillis = 40)) togetherWith fadeOut(tween(90)) },
                    label = "tabs",
                ) { t ->
                    if (t == 0) HomeTab(people, ui, onTab = { tab = it }, onDrive = { drive = true }, onWords = { words = true })
                    else if (t == 1) PeopleTab(people, store, ui, onChanged = { people = store.people.toList() }, onOpen = { p, with -> openWithIds = with; openId = p.id }, scope)
                    else if (t == 2) ScanTab(people, ui, store, onChanged = { people = store.people.toList() })
                    else if (t == 3) SmartTab(ui, onOpen = { category = it }, onSuggest = { use = it })
                    else GroupsTab(pendingInvite.value, onInviteUsed = { pendingInvite.value = null }, onOpen = { group = it })
                }
            }
        }
    }

    if (showSettings) SettingsDialog(
        ui = ui,
        onClose = { showSettings = false },
        onLook = { showSettings = false; showLook = true },
        onAbout = { showSettings = false; showAbout = true },
    )
}

@Composable
private fun SettingsDialog(ui: ScanUi, onClose: () -> Unit, onLook: () -> Unit, onAbout: () -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    val installedVer = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?" }.getOrDefault("?") }
    var checking by remember { mutableStateOf(true) }
    var latestVer by remember { mutableStateOf<String?>(null) }
    var hasUpdate by remember { mutableStateOf(false) }
    var updateErr by remember { mutableStateOf<String?>(null) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var guideOpen by remember { mutableStateOf(false) }
    if (guideOpen) SetupGuide { guideOpen = false }
    val modelChanges by FaceModel.changes.collectAsStateWithLifecycle()
    val accurateOn = remember(modelChanges) { FaceModel.accurate(ctx) }
    val accurateDownloaded = remember(modelChanges) { FaceModel.model(ctx).exists() }

    LaunchedEffect(refreshKey) {
        checking = true
        updateErr = null
        Updater.fetchStatus(ctx, "face-orbit-android") { _, latest, newer, err ->
            latestVer = latest
            hasUpdate = newer
            updateErr = err
            checking = false
        }
    }

    androidx.compose.ui.window.Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 72.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                    Spacer(Modifier.width(6.dp))
                    Text("Settings", style = MaterialTheme.typography.headlineSmall)
                }
                SettingsRow("Setup guide", "Groups, laptop, rewind: how everything works") { guideOpen = true }
                SettingsRow("Look and bottom bar", "Theme, colour, size and tabs", onLook)
                if (!BuildConfig.PLAY) Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("App updates", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text("Installed: v$installedVer", style = MaterialTheme.typography.bodyMedium)
                        when {
                            checking -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text("Checking for latest version…", style = MaterialTheme.typography.bodySmall)
                            }
                            updateErr != null -> Text(updateErr!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            hasUpdate && latestVer != null -> Text(
                                "New update available: v$latestVer",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                            )
                            latestVer != null -> Text(
                                "You are on the latest version (v$latestVer)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    if (activity != null) Updater.check(activity, "face-orbit-android", if (BuildConfig.BUILD_TYPE == "pro") "FaceOrbitPro.apk" else "FaceOrbit.apk", byHand = true)
                                    refreshKey++
                                },
                            ) { Text(if (hasUpdate && latestVer != null) "Update to v$latestVer" else "Check for update") }
                        }
                    }
                }
                if (!BuildConfig.PLAY) Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FaceModelChoice(enabled = !ui.running)
                        if (accurateDownloaded && !accurateOn) Text("Accurate model is downloaded.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                SettingsRow("Clear scan memory", if (ui.running) "Wait for the scan to finish" else "The next scan reads every photo again. Albums stay.") {
                    if (!ui.running) {
                        FaceModel.file(ctx, "emb_cache.bin").delete()
                        Toast.makeText(ctx, "Scan memory cleared", Toast.LENGTH_SHORT).show()
                    }
                }
                SettingsRow("About and developer", "Version $installedVer, contact and source", onAbout)
                Text("Your photos are sorted on this phone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SettingsRow(title: String, note: String, onClick: () -> Unit) {
    Card(onClick = onClick, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(note, style = MaterialTheme.typography.bodySmall)
        }
    }
}

// ------------------------------------------------------------------------------------------------ Home
/** One main action, four doors. Everything else lives behind them. */
@Composable
private fun HomeTab(people: List<Person>, ui: ScanUi, onTab: (Int) -> Unit, onDrive: () -> Unit, onWords: () -> Unit) {
    val visible = people.count { !it.hidden }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (ui.running) item { ProgressCard(ui.phase, ui.done, ui.total, null, Modifier.clickable { onTab(Look.SCAN) }) }
        else item {
            Card(onClick = { onTab(Look.SCAN) }, Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Brut.Yellow)) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (people.isEmpty()) "Sort my photos" else "Sort new photos", style = MaterialTheme.typography.titleLarge)
                        if (people.isNotEmpty()) Text("$visible people", style = MaterialTheme.typography.bodyMedium)
                    }
                    Icon(Icons.Default.Refresh, null, Modifier.size(32.dp))
                }
            }
        }
        item {
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                ActionTile(Icons.Default.Face, "People", "", Modifier.weight(1f).fillMaxHeight()) { onTab(Look.PEOPLE) }
                ActionTile(Icons.Default.Star, "Best and clean", "", Modifier.weight(1f).fillMaxHeight()) { onTab(Look.BEST) }
            }
        }
        item {
            Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                ActionTile(Icons.Default.Share, "Groups", "", Modifier.weight(1f).fillMaxHeight()) { onTab(Look.GROUPS) }
                ActionTile(Icons.Default.Search, "Find text", "", Modifier.weight(1f).fillMaxHeight()) { onWords() }
            }
        }
        item {
            Surface(onClick = onDrive, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Add, null)
                    Spacer(Modifier.width(12.dp))
                    Text("Drive link")
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------ People
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PeopleTab(people: List<Person>, store: PeopleStore, ui: ScanUi, onChanged: () -> Unit, onOpen: (Person, Set<String>) -> Unit, scope: kotlinx.coroutines.CoroutineScope) {
    val ctx = LocalContext.current
    var showAdd by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    var refs by remember { mutableStateOf<List<RefPhoto>?>(null) }
    var sel by remember { mutableStateOf<List<Int>>(emptyList()) }
    var confirmDelete by remember { mutableStateOf<Person?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(5)) { picked = it }
    var marked by remember { mutableStateOf(setOf<String>()) }
    var confirmMerge by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var asking by remember { mutableStateOf(false) }
    var pairs by remember { mutableStateOf<List<Pair<Person, Person>>>(emptyList()) }
    var canUndo by remember { mutableStateOf(false) }
    var mySelfie by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    var showHidden by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    var multiSearchTitle by remember { mutableStateOf<String?>(null) }
    var multiSearchPeople by remember { mutableStateOf<List<Person>>(emptyList()) }
    if (mySelfie) LiveSelfie(blink = false) { s, why ->
        mySelfie = false
        if (s == null) { if (why.isNotEmpty()) msg = why }
        else {
            finding = true
            scope.launch {
                val me = withContext(Dispatchers.Default) { findMe(ctx, store, s) }
                finding = false
                onChanged()
                if (me.matches.isNotEmpty()) onOpen(me, emptySet())
                else msg = "No photos found yet. Open Scan, press Start once, then your photos appear under Me."
            }
        }
    }
    val fromPhoto = rememberPhotoFace { q, why ->
        if (q == null) { if (why.isNotEmpty()) msg = why }
        else {
            finding = true
            scope.launch {
                val res = withContext(Dispatchers.Default) { findFromPhoto(ctx, store, q) }
                finding = false
                onChanged()
                if (!res.hasCache) {
                    msg = "Your gallery has not been scanned yet. Open Scan, tap Start sorting once, then try again."
                } else if (res.people.size == 1) {
                    val found = res.people[0]
                    if (found.matches.isNotEmpty()) onOpen(found, emptySet())
                    else msg = "No matching photos found for this face yet. Try another clear front photo."
                } else if (res.people.size >= 2) {
                    if (q.together && res.togetherCount > 0) {
                        onOpen(res.people[0], res.people.drop(1).map { it.id }.toSet())
                    } else {
                        multiSearchTitle = if (q.together) "No photos with all ${res.people.size} together" else "People found separately"
                        multiSearchPeople = res.people
                    }
                } else {
                    msg = "No faces matched in scanned photos."
                }
            }
        }
    }
    LaunchedEffect(people, ui.running) { pairs = SameAsk.load(ctx, people); canUndo = TidyUndo.available(ctx) }
    val hiddenCount = people.count { it.hidden }
    val shown = remember(people, search, showHidden) {
        people.filter { (showHidden || !it.hidden) && (search.isBlank() || it.name.contains(search.trim(), true)) }
            .sortedWith(compareByDescending<Person> { it.fav }.thenByDescending { it.matches.size })
    }
    BackHandler(enabled = marked.isNotEmpty()) { marked = emptySet() }

    Box(Modifier.fillMaxSize()) {
        if (people.isEmpty()) {
            EmptyState(Icons.Default.Face, "No people yet", "Scan your photos and everyone appears here. Or tap + to add one person yourself.", Modifier.align(Alignment.Center))
        }
        val full: androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }
        LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item(span = full) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(enabled = !ui.running && !finding, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp), onClick = { msg = null; mySelfie = true }) { FitText("Find me") }
                        FilledTonalButton(enabled = !ui.running && !finding, modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp), onClick = { msg = null; fromPhoto() }) { FitText("From a photo") }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                            DropdownMenu(menu, { menu = false }) {
                                if (people.size > 1) DropdownMenuItem(text = { Text("Join duplicates") }, enabled = !ui.running, onClick = {
                                    menu = false
                                    ContextCompat.startForegroundService(ctx, Intent(ctx, ScanService::class.java).putExtra("mode", "tidy"))
                                })
                                if (canUndo) DropdownMenuItem(text = { Text("Undo last join") }, enabled = !ui.running, onClick = {
                                    menu = false; TidyUndo.restore(ctx); store.load(); canUndo = false; onChanged()
                                })
                                if (hiddenCount > 0) DropdownMenuItem(text = { Text(if (showHidden) "Hide hidden people" else "Show hidden ($hiddenCount)") }, onClick = { menu = false; showHidden = !showHidden })
                                DropdownMenuItem(text = { Text("How this works") }, onClick = { menu = false; help = true })
                            }
                        }
                    }
                    if (finding) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (ui.running) Text("Busy: ${ui.phase}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
                    else if (ui.message.isNotEmpty() && people.size > 1) Text(ui.message, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (msg != null) item(span = full) { Text(msg!!, color = MaterialTheme.colorScheme.primary) }
            if (pairs.isNotEmpty() && !ui.running) item(span = full) {
                // the same person often lands in two albums (sunglasses, angle, age): ask right here
                Card(onClick = { asking = true }, Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Same person? (${pairs.size})", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        Text("Check", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (people.size > 8) item(span = full) {
                SearchField(search, { search = it }, "Search a name")
            }
            gridItems(shown, key = { it.id }) { p ->
                val on = p.id in marked
                val photo = remember(p.id, p.thumb) { coil.request.ImageRequest.Builder(ctx).data(File(p.thumb)).size(256).crossfade(true).build() }
                Column(
                    Modifier.animateItem().clip(RoundedCornerShape(18.dp))
                        .background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                        .combinedClickable(
                            onClick = { if (marked.isEmpty()) onOpen(p, emptySet()) else marked = if (on) marked - p.id else marked + p.id },
                            onLongClick = { if (!ui.running) marked = if (on) marked - p.id else marked + p.id },
                        ).padding(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AsyncImage(photo, p.name, Modifier.fillMaxWidth().aspectRatio(1f).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant).alpha(if (p.hidden) 0.45f else 1f),
                        contentScale = ContentScale.Crop)
                    Spacer(Modifier.height(6.dp))
                    Text((if (p.fav) "\u2605 " else "") + p.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    Text("${p.matches.size} photos", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item(span = full) { Spacer(Modifier.height(72.dp)) }
        }
        if (marked.isNotEmpty()) Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), tonalElevation = 8.dp) {
            Row(Modifier.padding(12.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${marked.size} selected")
                TextButton(onClick = { marked = emptySet() }) { Text("Cancel") }
                val chosen = people.filter { it.id in marked }
                val allFav = chosen.isNotEmpty() && chosen.all { it.fav }
                val allHidden = chosen.isNotEmpty() && chosen.all { it.hidden }
                TextButton(onClick = { chosen.forEach { it.fav = !allFav }; store.save(); marked = emptySet(); onChanged() }) { Text(if (allFav) "Unpin" else "Pin") }
                TextButton(onClick = { chosen.forEach { it.hidden = !allHidden }; store.save(); marked = emptySet(); onChanged() }) { Text(if (allHidden) "Unhide" else "Hide") }
                if (marked.size == 1) TextButton(enabled = !ui.running, onClick = { confirmDelete = people.firstOrNull { it.id in marked }; marked = emptySet() }) { Text("Remove") }
                OutlinedButton(
                    enabled = !ui.running && people.any { it.id in marked && it.matches.isNotEmpty() },
                    onClick = {
                        val keys = people.filter { it.id in marked }.flatMap { it.matches }.distinct()
                        if (keys.size > 100) Toast.makeText(ctx, "Sharing first 100 photos", Toast.LENGTH_SHORT).show()
                        shareImages(ctx, keys.take(100), whatsapp = false)
                    },
                ) { Text("Share") }
                Button(enabled = marked.size >= 2 && !ui.running, onClick = { confirmMerge = true }) { Text("Join into one") }
            }
        }
        var fabShown by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { fabShown = true }
        AnimatedVisibility(fabShown && marked.isEmpty(), Modifier.align(Alignment.BottomEnd).padding(16.dp),
            enter = scaleIn(spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessLow)) + fadeIn()) {
            FloatingActionButton(onClick = { name = ""; picked = emptyList(); showAdd = true }) { Icon(Icons.Default.Add, "Add person") }
        }
    }

    if (showAdd) AlertDialog(
        onDismissRequest = { if (!busy) { showAdd = false; refs = null } },
        title = { Text(if (refs == null) "Add a person" else "Tap the right face") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val r = refs
                if (r == null) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(onClick = { pick.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = !busy) {
                        Text(if (picked.isEmpty()) "Choose face photos (1–5)" else "${picked.size} photo(s) chosen – change")
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Best: clear photos where this person is alone or biggest in the frame.", style = MaterialTheme.typography.bodySmall)
                    if (busy) { Spacer(Modifier.height(12.dp)); LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Finding faces…") }
                } else {
                    Text("Photos with several faces: tap the face of ${name.trim()}. Photos with one face need no action.", style = MaterialTheme.typography.bodySmall)
                    r.forEachIndexed { idx, ref ->
                        Spacer(Modifier.height(10.dp))
                        Text("Photo ${idx + 1}" + if (ref.faces.size == 1) " – 1 face ✓" else " – ${ref.faces.size} faces", style = MaterialTheme.typography.labelMedium)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ref.thumbs.forEachIndexed { fi, bmp ->
                                val chosen = sel.getOrNull(idx) == fi
                                androidx.compose.foundation.Image(
                                    bmp.asImageBitmap(), null,
                                    Modifier.size(72.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                                        .border(if (chosen) 3.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                            androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                                        .clickable { sel = sel.toMutableList().also { it[idx] = fi } },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val r = refs
            if (r == null) {
                TextButton(enabled = !busy && name.isNotBlank() && picked.isNotEmpty(), onClick = {
                    busy = true
                    scope.launch {
                        val res = withContext(Dispatchers.Default) { analyzeRefs(ctx, picked) }
                        busy = false
                        if (res.isEmpty()) Toast.makeText(ctx, "No face found. Pick clear photos where the face is visible.", Toast.LENGTH_LONG).show()
                        else { res.forEach { it.sel = 0 }; sel = List(res.size) { 0 }; refs = res }
                    }
                }) { Text("Next") }
            } else {
                TextButton(onClick = {
                    r.forEachIndexed { i, ref -> ref.sel = sel.getOrElse(i) { 0 } }
                    savePerson(ctx, name.trim(), r, store)
                    refs = null; showAdd = false; msg = null; onChanged()
                }) { Text("Add") }
            }
        },
        dismissButton = {
            TextButton(onClick = { if (refs != null) refs = null else showAdd = false }, enabled = !busy) { Text(if (refs != null) "Back" else "Cancel") }
        },
    )

    if (help) AlertDialog(
        onDismissRequest = { help = false },
        title = { Text("People") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Hold a face to select it. Then join, pin, hide, share or remove.")
                Text("Same person? asks you when two albums look alike. Join duplicates does the sure ones for you, and Undo takes it back.")
                Text("Everything is read on this phone. Your photos are never copied, changed or sent anywhere.")
            }
        },
        confirmButton = { TextButton(onClick = { help = false }) { Text("OK") } },
    )

    if (confirmMerge) AlertDialog(
        onDismissRequest = { confirmMerge = false },
        title = { Text("Join ${marked.size} albums?") },
        text = { Text("They become one person (a name you gave is kept). Albums cannot be split apart again. Your photos are not touched.") },
        confirmButton = { TextButton(onClick = { mergeMany(store, marked); marked = emptySet(); confirmMerge = false; onChanged() }) { Text("Join") } },
        dismissButton = { TextButton(onClick = { confirmMerge = false }) { Text("Cancel") } },
    )
    if (asking && pairs.isNotEmpty()) SamePersonDialog(pairs,
        onYes = { a, b -> mergeMany(store, listOf(a.id, b.id)); onChanged(); pairs = SameAsk.load(ctx, store.people.toList()) },
        onNo = { a, b -> SameAsk.reject(ctx, a.id, b.id); pairs = SameAsk.load(ctx, store.people.toList()) },
        onClose = { asking = false })

    confirmDelete?.let { p ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Remove ${p.name}?") },
            text = { Text("Only the saved face and the list of found photos are removed. Your photos are not touched.") },
            confirmButton = { TextButton(onClick = { store.remove(p); onChanged(); confirmDelete = null }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }

    multiSearchTitle?.let { title ->
        AlertDialog(
            onDismissRequest = { multiSearchTitle = null },
            title = { Text(title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Tap a person below to view their photos:", style = MaterialTheme.typography.bodySmall)
                    multiSearchPeople.forEach { p ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { multiSearchTitle = null; onOpen(p, emptySet()) }
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AsyncImage(File(p.thumb), null, Modifier.size(44.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(p.name, style = MaterialTheme.typography.titleSmall)
                                Text("${p.matches.size} photos found", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { multiSearchTitle = null; onOpen(p, emptySet()) }) { Text("Open") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { multiSearchTitle = null }) { Text("Done") } },
        )
    }
}

// ------------------------------------------------------------------------------------------------ Scan
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScanTab(people: List<Person>, ui: ScanUi, store: PeopleStore, onChanged: () -> Unit) {
    val ctx = LocalContext.current
    var mode by remember { mutableStateOf("gallery") }          // gallery | album | picked
    var album by remember { mutableStateOf<String?>(null) }
    var albums by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var menu by remember { mutableStateOf(false) }
    var thr by remember { mutableFloatStateOf(0.43f) }
    var picked by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var granted by remember { mutableStateOf(hasMedia(ctx)) }
    var everyone by remember { mutableStateOf(true) }
    var more by rememberSaveable { mutableStateOf(false) }
    var confirmResort by remember { mutableStateOf(false) }
    var keepNamed by remember { mutableStateOf(true) }
    var clearFaceCache by remember { mutableStateOf(false) }
    var period by remember { mutableStateOf("all") }   // all | year | 30d | custom
    var fromMs by remember { mutableLongStateOf(0L) }
    var toMs by remember { mutableLongStateOf(0L) }

    fun applyPeriod(p: String) {
        period = p
        val cal = java.util.Calendar.getInstance()
        val now = System.currentTimeMillis()
        when (p) {
            "all" -> { fromMs = 0L; toMs = 0L }
            "year" -> {
                cal.set(cal.get(java.util.Calendar.YEAR), 0, 1, 0, 0, 0); cal.set(java.util.Calendar.MILLISECOND, 0)
                fromMs = cal.timeInMillis; toMs = now
            }
            "30d" -> { fromMs = now - 30L * 86_400_000L; toMs = now }
        }
    }

    val pickScan = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { picked = it }
    fun start() {
        val i = Intent(ctx, ScanService::class.java).putExtra("mode", mode).putExtra("album", album).putExtra("thr", thr).putExtra("everyone", everyone)
            .putExtra("fromMs", fromMs).putExtra("toMs", toMs)
        if (mode == "picked") ScanState.pickedUris = picked
        ContextCompat.startForegroundService(ctx, i)
    }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        if (ok) start() else Toast.makeText(ctx, "Photo access is needed to scan your gallery.", Toast.LENGTH_LONG).show()
    }
    LaunchedEffect(mode, granted) {
        if (mode == "album" && granted) albums = withContext(Dispatchers.IO) { Gallery.albums(ctx) }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (ui.running && ui.recent.isNotEmpty()) item { Orbit(ui.recent) }
        item {
            Segmented(listOf("gallery" to "Everything", "album" to "One album", "picked" to "I choose"), mode, { mode = it }, enabled = !ui.running)
        }
        if (mode == "album") item {
            ExposedDropdownMenuBox(expanded = menu, onExpandedChange = { if (!ui.running) menu = it }) {
                OutlinedTextField(
                    value = album?.let { a -> "$a (${albums.firstOrNull { it.first == a }?.second ?: 0})" } ?: (if (granted) "Choose album" else "Allow photo access first"),
                    onValueChange = {}, readOnly = true, modifier = Modifier.menuAnchor().fillMaxWidth(),
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(menu) },
                )
                ExposedDropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (!granted) DropdownMenuItem(text = { Text("Allow photo access") }, onClick = { menu = false; perm.launch(mediaPermission()) })
                    albums.forEach { (name, n) -> DropdownMenuItem(text = { Text("$name ($n)") }, onClick = { album = name; menu = false }) }
                }
            }
        }
        if (mode == "picked") item {
            OutlinedButton(onClick = { pickScan.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = !ui.running) {
                Text(if (picked.isEmpty()) "Choose photos" else "${picked.size} photos chosen – change")
            }
        }
        if (mode != "picked") item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Time period", style = MaterialTheme.typography.labelLarge)
                Segmented(listOf("all" to "All", "year" to "This year", "30d" to "30 days", "custom" to "Dates"), period, { applyPeriod(it) }, enabled = !ui.running)
                if (period == "custom") {
                    val fmt = remember { java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp), enabled = !ui.running, onClick = {
                            val c = java.util.Calendar.getInstance().apply { if (fromMs > 0) timeInMillis = fromMs }
                            android.app.DatePickerDialog(ctx, { _, y, m, d ->
                                fromMs = java.util.Calendar.getInstance().apply { set(y, m, d, 0, 0, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis
                            }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).show()
                        }) { FitText(if (fromMs > 0) "From: ${fmt.format(fromMs)}" else "From date") }
                        OutlinedButton(modifier = Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp), enabled = !ui.running, onClick = {
                            val c = java.util.Calendar.getInstance().apply { if (toMs > 0) timeInMillis = toMs }
                            android.app.DatePickerDialog(ctx, { _, y, m, d ->
                                toMs = java.util.Calendar.getInstance().apply { set(y, m, d, 23, 59, 59); set(java.util.Calendar.MILLISECOND, 999) }.timeInMillis
                            }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).show()
                        }) { FitText(if (toMs > 0) "To: ${fmt.format(toMs)}" else "To date") }
                    }
                }
            }
        }
        item {
            if (!ui.running) {
                Button(modifier = Modifier.fillMaxWidth().height(54.dp), enabled = (people.isNotEmpty() || everyone) &&
                        (mode == "gallery" || (mode == "album" && album != null) || (mode == "picked" && picked.isNotEmpty())), onClick = {
                    if (mode != "picked" && !hasMedia(ctx)) perm.launch(mediaPermission()) else start()
                }) { Text(if (people.isEmpty() && !everyone) "Add a person first" else "Start sorting") }
            } else {
                ProgressCard(ui.phase, ui.done, ui.total, { ctx.startService(Intent(ctx, ScanService::class.java).setAction("STOP")) })
            }
        }
        if (!ui.running && (ui.message.isNotEmpty() || ui.perPerson.isNotEmpty())) item {
            Card(Modifier.fillMaxWidth().animateItem()) {
                Column(Modifier.padding(16.dp)) {
                    if (ui.message.isNotEmpty()) Text(ui.message)
                    ui.perPerson.forEach { (n, c) -> Text("$n · $c photos", Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
        item { TextButton(onClick = { more = !more }) { Text(if (more) "Fewer options" else "More options") } }
        if (more) item {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                FaceModelChoice(!ui.running)
                Column {
                    Text("Match strictness: ${"%.2f".format(thr)}", style = MaterialTheme.typography.titleSmall)
                    Slider(thr, { thr = it }, valueRange = 0.30f..0.60f, enabled = !ui.running)
                    Text("Lower finds more but may mix look-alikes.", style = MaterialTheme.typography.bodySmall)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Find everyone", style = MaterialTheme.typography.titleSmall)
                        Text("An album for each person seen 3+ times.", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(everyone, { everyone = it }, enabled = !ui.running)
                }
                if (!ui.running && (people.isNotEmpty() || FaceModel.file(ctx, "emb_cache.bin").exists())) OutlinedButton(
                    modifier = Modifier.fillMaxWidth(), enabled = everyone || people.isNotEmpty(), onClick = { confirmResort = true },
                ) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Re-sort from scratch")
                }
                TextButton(onClick = { FaceModel.file(ctx, "emb_cache.bin").delete(); Toast.makeText(ctx, "Scan memory cleared", Toast.LENGTH_SHORT).show() }, enabled = !ui.running) { Text("Clear scan memory") }
                Text("Photos are read on this phone and never copied or changed.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (confirmResort) AlertDialog(
        onDismissRequest = { confirmResort = false },
        title = { Text("Re-sort from scratch?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Clears old sorted groups and sorts every photo cleanly from the start. Tip: raise Match strictness (${"%.2f".format(thr)}) in More options if look-alikes got mixed.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Keep people I named", style = MaterialTheme.typography.titleSmall)
                        Text("Only clears auto-numbered people (Person 1, 2…).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(keepNamed, { keepNamed = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Re-read every photo file", style = MaterialTheme.typography.titleSmall)
                        Text("Slower (full scan), best if faces were scanned poorly earlier.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(clearFaceCache, { clearFaceCache = it })
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                confirmResort = false
                store.load()
                store.people.toList().forEach { person ->
                    val isAuto = person.name.startsWith("Person ") || person.name == "Me" || person.name == "Searched person" || person.name.startsWith("Search ") || person.name.startsWith("Search: ")
                    if (!keepNamed || isAuto) {
                        store.remove(person)
                    } else {
                        person.matches.clear()
                        person.added.clear()
                    }
                }
                store.save()
                if (clearFaceCache) FaceModel.file(ctx, "emb_cache.bin").delete()
                onChanged()
                if (mode != "picked" && !hasMedia(ctx)) perm.launch(mediaPermission()) else start()
            }) { Text("Re-sort now") }
        },
        dismissButton = { TextButton(onClick = { confirmResort = false }) { Text("Cancel") } },
    )
}


// ------------------------------------------------------------------------------------------------ Person album (in-app, no copies)
fun shareImages(ctx: Context, keys: List<String>, whatsapp: Boolean) {
    if (keys.isEmpty()) return
    val uris = keys.map { Gallery.keyToUri(it) }
    val i = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type = "image/*"
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        clipData = ClipData.newRawUri(null, uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    if (whatsapp) {
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            try { ctx.startActivity(Intent(i).setPackage(pkg)); return } catch (_: ActivityNotFoundException) { }
        }
        Toast.makeText(ctx, "WhatsApp not found \u2013 choose another app", Toast.LENGTH_SHORT).show()
    }
    ctx.startActivity(Intent.createChooser(i, "Share photos"))
}

