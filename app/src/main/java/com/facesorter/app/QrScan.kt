package com.facesorter.app

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors

/** The words in a QR code seen in this camera frame, or null. Only the brightness plane is needed. */
private fun readQr(image: ImageProxy): String? {
    val plane = image.planes[0]
    val buffer = plane.buffer
    val data = ByteArray(buffer.remaining())
    buffer.get(data)
    val source = PlanarYUVLuminanceSource(data, plane.rowStride, image.height, 0, 0, image.width, image.height, false)
    return try { QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text } catch (_: Exception) { null }
}

/** Full-screen camera that reads an invite QR. onResult(null) when closed. */
@Composable
fun QrScan(onResult: (String?) -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val finish by rememberUpdatedState(onResult)
    var allowed by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var note by remember { mutableStateOf("Point the camera at the invite QR code") }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        allowed = ok
        if (!ok) note = "Camera permission is needed. You can also paste the invite link."
    }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }

    val gap = phoneBarHeight()
    Dialog(onDismissRequest = { finish(null) }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).padding(bottom = gap)) {
            if (allowed) {
                val worker = remember { Executors.newSingleThreadExecutor() }
                val view = remember { PreviewView(ctx) }
                DisposableEffect(owner) {
                    val future = ProcessCameraProvider.getInstance(ctx)
                    var provider: ProcessCameraProvider? = null
                    var found = false
                    var gone = false
                    future.addListener({
                        if (gone) return@addListener
                        try {
                            val p = future.get()
                            provider = p
                            val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                            analysis.setAnalyzer(worker) { image ->
                                val text = if (found) null else image.use { readQr(it) }
                                if (found) image.close()
                                if (text != null) {
                                    if (com.facesorter.core.GroupCrypto.parseInvite(text) != null) {
                                        found = true
                                        view.post { if (!gone) finish(text) }
                                    } else view.post { note = "That QR code is not a Face Orbit invite" }
                                }
                            }
                            p.unbindAll()
                            p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                        } catch (_: Exception) { note = "The camera could not be opened. Paste the invite link instead." }
                    }, ContextCompat.getMainExecutor(ctx))
                    onDispose { gone = true; provider?.unbindAll(); worker.shutdown() }
                }
                AndroidView({ view }, Modifier.fillMaxSize())
                Box(Modifier.align(Alignment.Center).size(250.dp).border(3.dp, Color.White, RoundedCornerShape(20.dp)))
            }
            Column(Modifier.align(Alignment.BottomCenter).padding(start = 20.dp, end = 20.dp, bottom = 72.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Surface(shape = MaterialTheme.shapes.medium) { Text(note, Modifier.padding(14.dp)) }
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(onClick = { finish(null) }) { Text("Close") }
            }
        }
    }
}
