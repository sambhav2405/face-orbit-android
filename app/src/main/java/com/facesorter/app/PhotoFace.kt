package com.facesorter.app

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PhotoFaceQuery(val selfies: List<Selfie>, val together: Boolean)

private fun toSelfie(face: Pair<Bitmap, FloatArray>) =
    Selfie(listOf(jpegBytes(face.first, 80)), listOf(face.second), face.first, chosenModel = true)

/**
 * "Find a person from one photo": the user picks a picture. If it has 1 face we search right away;
 * if it has 2+ faces we let them select 1 or multiple faces and choose Together or Separately.
 * Returns a function that opens the picker. Everything stays on the phone.
 */
@Composable
fun rememberPhotoFace(onResult: (PhotoFaceQuery?, String) -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val finish by rememberUpdatedState(onResult)
    var choose by remember { mutableStateOf<List<Pair<Bitmap, FloatArray>>>(emptyList()) }
    var picked by remember { mutableStateOf<Set<Int>>(emptySet()) }

    fun submit(indices: Set<Int>, together: Boolean) {
        val chosenFaces = indices.sorted().mapNotNull { choose.getOrNull(it) }.map(::toSelfie)
        choose = emptyList()
        picked = emptySet()
        if (chosenFaces.isNotEmpty()) finish(PhotoFaceQuery(chosenFaces, together), "")
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val faces = withContext(Dispatchers.Default) {
                try {
                    ImageIO.bitmap(ctx, uri, 2048)?.let { bmp ->
                        val rgb = ImageIO.toRgb(bmp)
                        bmp.recycle()
                        Engines.get(ctx).facesWithEmbeddings(rgb).sortedByDescending { it.face.width }.take(12)
                            .map { ImageIO.faceBitmap(rgb, it.face, 256) to it.emb }
                    }
                } catch (_: Throwable) { null }
            }
            when {
                faces == null -> finish(null, "This picture could not be opened.")
                faces.isEmpty() -> finish(null, "No clear face in this picture. Choose one where the face is bigger and sharper.")
                faces.size == 1 -> finish(PhotoFaceQuery(listOf(toSelfie(faces[0])), together = false), "")
                else -> {
                    picked = if (faces.size == 2) setOf(0, 1) else emptySet()
                    choose = faces
                }
            }
        }
    }

    if (choose.isNotEmpty()) AlertDialog(
        onDismissRequest = { choose = emptyList(); picked = emptySet() },
        title = { Text(if (picked.size >= 2) "Together or separately?" else "Who should be found?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (picked.size >= 2) "Tap faces to select/deselect, then choose how to search:"
                    else "Tap 1 face to find them, or select 2+ faces to search together or separately.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    choose.forEachIndexed { idx, face ->
                        val on = idx in picked
                        Box(
                            Modifier
                                .size(86.dp)
                                .clip(CircleShape)
                                .then(
                                    if (on) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                    else Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                )
                                .clickable { picked = if (on) picked - idx else picked + idx },
                        ) {
                            Image(face.first.asImageBitmap(), "Face ${idx + 1}", Modifier.fillMaxSize())
                            if (on) {
                                Box(
                                    Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(4.dp)
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Default.Check, "Selected", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                    }
                }
                if (picked.size == 1) {
                    Button(onClick = { submit(picked, together = false) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Find this person")
                    }
                } else if (picked.size >= 2) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { submit(picked, together = true) }, modifier = Modifier.fillMaxWidth()) {
                            Text("Photos together (${picked.size} people)")
                        }
                        FilledTonalButton(onClick = { submit(picked, together = false) }, modifier = Modifier.fillMaxWidth()) {
                            Text("Separately (each person's photos)")
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (choose.size > 2 && picked.size < choose.size) {
                TextButton(onClick = { picked = choose.indices.toSet() }) { Text("Select all") }
            }
        },
        dismissButton = { TextButton(onClick = { choose = emptyList(); picked = emptySet() }) { Text("Cancel") } },
    )

    return { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}
