package com.facesorter.app

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.math.abs

private enum class Step(val text: String) {
    FRONT("Look straight at the camera"),
    BLINK("Now blink your eyes"),
    SIDE("Turn your head a little to one side"),
    OTHER("Now turn to the other side"),
}

/**
 * Walks through look straight, blink and two head turns (the order after the first step is random), taking a
 * picture at the front and at each side. A printed or still photo cannot do this; a determined cheat with a
 * changed app could, which is why the admin still looks at the pictures.
 */
private class LiveCheck(blink: Boolean) {
    private val steps = listOf(Step.FRONT) + when {
        !blink -> listOf(Step.SIDE, Step.OTHER)
        Math.random() < 0.5 -> listOf(Step.BLINK, Step.SIDE, Step.OTHER)
        else -> listOf(Step.SIDE, Step.OTHER, Step.BLINK)
    }
    val total get() = steps.size
    var index = 0
        private set
    private var tracking: Int? = null
    private var firstSide = 0f
    private var closed = false
    private var held = 0
    private var lastSeen = 0L
    var front: Bitmap? = null
    var left: Bitmap? = null
    var right: Bitmap? = null

    val done get() = index >= steps.size
    val text get() = if (done) "Done" else steps[index].text

    private fun restart() { index = 0; tracking = null; closed = false; held = 0; front = null; left = null; right = null }

    /** `picture` is only called when the current frame is one we keep. */
    fun see(faces: List<Face>, width: Int, picture: () -> Bitmap): String {
        val now = SystemClock.elapsedRealtime()
        if (faces.size != 1) {
            if (index > 0 && now - lastSeen > 1500) restart()          // the face left: start again
            return if (faces.isEmpty()) "Put your face in the picture" else "Only one person, please"
        }
        val f = faces[0]
        if (f.boundingBox.width() < width * 0.22f) return "Come closer"
        if (tracking != null && f.trackingId != tracking) restart()    // a different face appeared
        tracking = f.trackingId
        lastSeen = now
        if (done) return text
        val turn = f.headEulerAngleY
        val open = minOf(f.leftEyeOpenProbability ?: -1f, f.rightEyeOpenProbability ?: -1f)
        val ok = when (steps[index]) {
            Step.FRONT -> (abs(turn) < 14f && abs(f.headEulerAngleX) < 28f && (open < 0f || open > 0.35f)).also { if (!it) held = 0 } && ++held >= 3
            Step.BLINK -> { if (open in 0f..0.35f) closed = true; closed && open > 0.6f }
            Step.SIDE -> abs(turn) in 16f..55f
            Step.OTHER -> abs(turn) in 16f..55f && turn * firstSide < 0
        }
        if (ok) {
            when (steps[index]) {
                Step.FRONT -> front = picture()
                Step.SIDE -> { firstSide = turn; left = picture() }
                Step.OTHER -> right = picture()
                Step.BLINK -> {}
            }
            index++; held = 0
        }
        return text
    }
}

private fun upright(image: ImageProxy): Bitmap {
    val raw = image.toBitmap()
    val m = Matrix().apply { postRotate(image.imageInfo.rotationDegrees.toFloat()) }
    return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
}

/** Full-screen live selfie. onResult(null, "") when closed by the user. */
@Composable
fun LiveSelfie(blink: Boolean = true, onResult: (Selfie?, String) -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val finish by rememberUpdatedState(onResult)
    var allowed by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var text by remember { mutableStateOf("Look straight at the camera") }
    var step by remember { mutableIntStateOf(0) }
    var working by remember { mutableStateOf(false) }
    var denied by remember { mutableStateOf(false) }
    var total by remember { mutableIntStateOf(4) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        allowed = ok
        denied = !ok
    }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    // load the face model while the person follows the steps, so "Checking" is short
    LaunchedEffect(Unit) { withContext(Dispatchers.Default) { runCatching { Engines.fast(ctx) } } }
    // coming back from Settings with the permission switched on
    LifecycleResumeEffect(Unit) {
        allowed = ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        onPauseOrDispose { }
    }

    val gap = phoneBarHeight()
    Dialog(onDismissRequest = { finish(null, "") }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).padding(bottom = gap).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (working) "Checking…" else text, color = Color.White, style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(vertical = 16.dp))
            LinearProgressIndicator(progress = { step / total.toFloat() }, Modifier.fillMaxWidth())
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (!allowed && denied) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Camera permission is off for Face Orbit.", color = Color.White)
                    Button(onClick = {
                        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null)))
                    }) { Text("Open settings: Permissions, then Camera") }
                }
                if (allowed) {
                    val view = remember { PreviewView(ctx) }
                    AndroidView({ view }, Modifier.fillMaxSize())
                    DisposableEffect(Unit) {
                        val thread = Executors.newSingleThreadExecutor()
                        val detector = FaceDetection.getClient(FaceDetectorOptions.Builder()
                            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                            .enableTracking().build())
                        val check = LiveCheck(blink)
                        total = check.total
                        var closed = false
                        var sent = false
                        val main = ContextCompat.getMainExecutor(ctx)
                        val future = ProcessCameraProvider.getInstance(ctx)
                        var provider: ProcessCameraProvider? = null
                        future.addListener({
                            if (closed) return@addListener
                            try {
                                val cameras = future.get()
                                provider = cameras
                                val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                                val analysis = ImageAnalysis.Builder()
                                    .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                                        ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
                                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                                    .build()
                                analysis.setAnalyzer(thread) { image ->
                                    try {
                                        if (!closed && !sent) {
                                            val frame = upright(image)
                                            // look for the face in a small copy, so a blink or a head turn is caught at once
                                            val small = if (frame.width > 480) Bitmap.createScaledBitmap(frame, 480, frame.height * 480 / frame.width, true) else frame
                                            val found = com.google.android.gms.tasks.Tasks.await(detector.process(InputImage.fromBitmap(small, 0)))
                                            val message = check.see(found, small.width) { frame }
                                            val at = check.index
                                            val finished = check.done
                                            if (finished) sent = true
                                            main.execute {
                                                if (closed) return@execute
                                                text = message; step = at
                                                if (finished) {
                                                    working = true
                                                    val shots = listOfNotNull(check.front, check.left, check.right)
                                                    scope.launch {
                                                        val r = withContext(Dispatchers.Default) {
                                                            try { makeSelfie(ctx, shots) }
                                                            catch (e: Throwable) { null to "Face check failed: ${e.message ?: e.javaClass.simpleName}" }
                                                        }
                                                        finish(r.first, r.second)
                                                    }
                                                }
                                            }
                                        }
                                    } catch (e: Exception) {
                                        android.util.Log.w("LiveSelfie", "frame failed", e)
                                        main.execute { if (!closed) text = "Camera check problem: ${e.javaClass.simpleName}" }
                                    } finally {
                                        image.close()
                                    }
                                }
                                cameras.unbindAll()
                                cameras.bindToLifecycle(owner, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
                            } catch (_: Exception) {
                                finish(null, "The front camera could not be opened.")
                            }
                        }, main)
                        onDispose {
                            closed = true
                            provider?.unbindAll()
                            thread.execute { detector.close() }
                            thread.shutdown()
                        }
                    }
                }
            }
            TextButton(onClick = { finish(null, "") }) { Text("Cancel") }
        }
    }
}
