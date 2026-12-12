package com.facesorter.app

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Find a person from one photo": the person picks a picture; if it has more than one face they tap the one they
 * mean. Returns a function that opens the picker. Everything stays on the phone.
 */
@Composable
fun rememberPhotoFace(onResult: (Selfie?, String) -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val finish by rememberUpdatedState(onResult)
    var choose by remember { mutableStateOf<List<Pair<Bitmap, FloatArray>>>(emptyList()) }

    fun chosen(face: Pair<Bitmap, FloatArray>) {
        choose = emptyList()
        finish(Selfie(listOf(jpegBytes(face.first, 80)), listOf(face.second), face.first, chosenModel = true), "")
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val faces = withContext(Dispatchers.Default) {
                try {
                    ImageIO.bitmap(ctx, uri, 2048)?.let { bmp ->
                        val rgb = ImageIO.toRgb(bmp)
                        Engines.get(ctx).facesWithEmbeddings(rgb).sortedByDescending { it.face.width }.take(12)
                            .map { ImageIO.faceBitmap(rgb, it.face, 256) to it.emb }
                    }
                } catch (_: Exception) { null }
            }
            when {
                faces == null -> finish(null, "This picture could not be opened.")
                faces.isEmpty() -> finish(null, "No clear face in this picture. Choose one where the face is bigger and sharper.")
                faces.size == 1 -> chosen(faces[0])
                else -> choose = faces
            }
        }
    }

    if (choose.isNotEmpty()) AlertDialog(
        onDismissRequest = { choose = emptyList() },
        title = { Text("Who should be found?") },
        text = {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (face in choose) Image(face.first.asImageBitmap(), "Face", Modifier.size(86.dp).clip(CircleShape).clickable { chosen(face) })
            }
        },
        confirmButton = { TextButton(onClick = { choose = emptyList() }) { Text("Cancel") } },
    )

    return { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}
