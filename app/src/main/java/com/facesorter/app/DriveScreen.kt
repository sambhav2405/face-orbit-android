package com.facesorter.app

import androidx.compose.material.icons.filled.Add
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.facesorter.core.FaceEngine

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriveScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val ui by ScanState.ui.collectAsStateWithLifecycle()
    var link by remember { mutableStateOf(DriveState.link) }
    var chosen by remember { mutableStateOf(DriveState.chosen) }
    var mode by remember { mutableStateOf(DriveState.mode) }
    var arrange by remember { mutableStateOf(DriveState.arrange) }
    var selfie by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    val people = remember(ui.running, ui.message) { DriveState.people }
    val recent by DriveState.recent.collectAsStateWithLifecycle()
    BackHandler { onBack() }

    fun start(what: String) = ContextCompat.startForegroundService(ctx, Intent(ctx, ScanService::class.java).putExtra("mode", what))
    fun pick(set: Set<Int>) { chosen = set; DriveState.chosen = set }
    val count = remember(chosen, mode, people) { DriveState.chosen = chosen; DriveState.mode = mode; DriveState.selected().size }

    fun look(s: Selfie?, why: String) {
        if (s == null) note = why
        else {
            val mine = s.searchFaces(ctx)
            val found = people.indices.filter { i -> mine.any { FaceEngine.dot(it, people[i].centre) >= 0.45f } }.toSet()
            note = if (found.isEmpty()) "This face was not found in this folder." else ""
            pick(found)
        }
    }
    if (selfie) LiveSelfie(blink = false) { s, why -> selfie = false; look(s, why) }
    val fromPhoto = rememberPhotoFace { q, why ->
        if (q == null) note = why
        else {
            val found = q.selfies.flatMap { s ->
                val mine = s.searchFaces(ctx)
                people.indices.filter { i -> mine.any { FaceEngine.dot(it, people[i].centre) >= 0.45f } }
            }.toSet()
            note = if (found.isEmpty()) "This face was not found in this folder." else ""
            if (q.selfies.size >= 2) { mode = if (q.together) "together" else "any"; DriveState.mode = mode }
            pick(found)
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Drive link") }, navigationIcon = { TextButton(onClick = onBack) { Text("Back") } }) },
        bottomBar = {
            if (chosen.isNotEmpty() && !ui.running) Surface(tonalElevation = 6.dp) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(12.dp)) {
                    Segmented(listOf("any" to "Any of them", "together" to "Together", "alone" to "Alone"), mode, { mode = it; DriveState.mode = it })
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((key, label) in listOf("none" to "One album", "folder" to "Drive folders", "date" to "By date", "place" to "By place"))
                            FilterChip(arrange == key, { arrange = key; DriveState.arrange = key }, { Text(label) })
                    }
                    Button(enabled = count > 0, modifier = Modifier.fillMaxWidth(), onClick = { start("drivesave") }) { Text("Save $count photos") }
                }
            }
        },
    ) { pad ->
        LazyVerticalGrid(GridCells.Adaptive(92.dp), Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(link, { link = it }, Modifier.fillMaxWidth(), label = { Text("Google Drive folder link") },
                        placeholder = { Text("Paste it here") }, singleLine = true, shape = MaterialTheme.shapes.medium)
                    if (!ui.running) Button(enabled = link.contains("drive.google.com"), modifier = Modifier.fillMaxWidth().height(52.dp), onClick = {
                        DriveState.link = link.trim(); pick(emptySet()); note = ""; start("drive")
                    }) { Text("Find people") }
                    if (ui.running) {
                        ProgressCard(ui.phase, ui.done, ui.total, { ScanState.cancel = true })
                        if (recent.isNotEmpty()) Orbit(recent)
                    } else if (ui.message.isNotEmpty()) Text(ui.message, style = MaterialTheme.typography.bodySmall)
                    if (note.isNotEmpty()) Text(note, color = MaterialTheme.colorScheme.error)
                    if (people.isNotEmpty() && !ui.running) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { selfie = true }) { Text("Find me (selfie)") }
                        OutlinedButton(onClick = { fromPhoto() }) { Text("From a photo") }
                        if (chosen.isNotEmpty()) TextButton(onClick = { pick(emptySet()) }) { Text("Clear") }
                    }
                    if (people.isEmpty() && !ui.running) EmptyState(androidx.compose.material.icons.Icons.Default.Add, "Photos from a shared folder",
                        "Paste a link shared with \"Anyone with the link\", choose the people, and download only their photos.")
                    Text("Small previews are read to find faces and are not saved. Only the photos you choose are downloaded. " +
                        "Use links you are allowed to see. It uses internet data.", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (!ui.running) itemsIndexed(people) { i, p ->
                val on = i in chosen
                Column(Modifier.clickable { pick(if (on) chosen - i else chosen + i) }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(p.face.asImageBitmap(), null, Modifier.fillMaxWidth().aspectRatio(1f).clip(CircleShape)
                        .border(if (on) 4.dp else 0.dp, if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface, CircleShape))
                    Text("${p.photos.size} photos", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
