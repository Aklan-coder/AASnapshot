package com.ataiwo.aasnapshot

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.PendingRecording
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.ataiwo.aasnapshot.ui.theme.AASnapshotTheme
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * AASnapshot — a minimal camera app built with CameraX + Jetpack Compose.
 *
 * Features:
 *   • Photo capture (saved to Pictures/AASnapshot via MediaStore)
 *   • Video recording with audio (saved to Movies/AASnapshot)
 *   • Torch / flash toggle (back camera only)
 *   • Front/back camera switching
 *
 * Architecture: single-Activity, Compose UI, with CameraX use cases bound
 * to the Activity lifecycle through DisposableEffect.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Draw behind system bars for an immersive camera preview.
        enableEdgeToEdge()

        setContent {
            AASnapshotTheme {
                CameraApp()
            }
        }
    }
}

/**
 * Top-level composable. Handles runtime permissions for CAMERA and RECORD_AUDIO
 * before delegating to either the camera UI or a permission-explanation screen.
 *
 * Both permissions are dangerous-level on Android 6+ and must be requested at runtime;
 * declaring them in AndroidManifest.xml alone is not enough.
 */
@Composable
fun CameraApp() {
    val context = LocalContext.current

    // Launcher for the system permission dialog. Result callback is empty here
    // because permission state is re-read from the system on the next recomposition.
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    // Re-check permissions on every recomposition — the user may grant them
    // outside the app (e.g. through Settings) and we want to react to that.
    val cameraGranted = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.CAMERA
    ) == PackageManager.PERMISSION_GRANTED

    val audioGranted = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    val allGranted = cameraGranted && audioGranted

    // LaunchedEffect(Unit) runs only once when this composable first enters
    // the composition — i.e. on app start. Avoids re-prompting on every recompose.
    LaunchedEffect(Unit) {
        if (!allGranted) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.CAMERA,
                    Manifest.permission.RECORD_AUDIO
                )
            )
        }
    }

    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        if (allGranted) {
            CameraScreen(modifier = Modifier.padding(innerPadding))
        } else {
            PermissionScreen(modifier = Modifier.padding(innerPadding))
        }
    }
}

/**
 * Shown while the user hasn't granted required permissions yet.
 * Kept deliberately simple — production apps would add a "Open Settings" button
 * for the case where the user permanently denied permission.
 */
@Composable
fun PermissionScreen(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "Camera and microphone permissions are required.",
            style = MaterialTheme.typography.bodyLarge
        )
    }
}

/**
 * Main camera UI. Sets up CameraX (Preview + ImageCapture + VideoCapture) and
 * renders the preview together with capture/torch/switch controls.
 *
 * State held here:
 *   - lensFacing   : which physical camera is active (front/back)
 *   - camera       : the bound Camera instance, used for torch control
 *   - isTorchOn    : torch UI state
 *   - isRecording  : whether a video recording is currently in progress
 *   - recording    : handle to the active Recording (needed to stop it)
 */
@Composable
fun CameraScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // PreviewView is a traditional Android View; we wrap it with AndroidView below.
    // remember { } so the same instance survives recompositions and we don't lose
    // the surface every time state changes.
    val previewView = remember {
        PreviewView(context).apply {
            // FILL_CENTER scales the preview to fill the view, cropping if needed —
            // matches typical camera-app behaviour. Use FIT_CENTER if you want
            // letterboxing instead.
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var isTorchOn by remember { mutableStateOf(false) }
    var isRecording by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf<Recording?>(null) }

    // ImageCapture use case — MINIMIZE_LATENCY favours speed over quality
    // (no flash, no HDR processing). Good fit for a snapshot app.
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }

    // Recorder configured for the highest quality available on the device.
    // CameraX will fall back gracefully if HIGHEST isn't supported.
    val recorder = remember {
        Recorder.Builder()
            .setQualitySelector(QualitySelector.from(Quality.HIGHEST))
            .build()
    }

    val videoCapture = remember {
        VideoCapture.withOutput(recorder)
    }

    // The CameraProvider future resolves asynchronously on a background thread.
    // We add a listener below to react once it's ready.
    val cameraProviderFuture = remember {
        ProcessCameraProvider.getInstance(context)
    }

    // Re-bind camera use cases whenever lensFacing changes (e.g. user taps Switch).
    // DisposableEffect ensures we unbind cleanly when the composable leaves the
    // composition — critical to avoid keeping the camera open and draining battery.
    DisposableEffect(lensFacing) {
        val executor = ContextCompat.getMainExecutor(context)

        val listener = Runnable {
            try {
                val cameraProvider = cameraProviderFuture.get()

                // Preview is built fresh each time so its SurfaceProvider is
                // re-attached to our PreviewView — required after unbindAll().
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }

                val selector = CameraSelector.Builder()
                    .requireLensFacing(lensFacing)
                    .build()

                // Always unbind before binding — CameraX throws if a use case is
                // already bound to another lifecycle.
                cameraProvider.unbindAll()

                camera = cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    selector,
                    preview,
                    imageCapture,
                    videoCapture
                )

                // Restore torch state after rebind. If we switched to a camera
                // without a flash unit (e.g. front camera), force the UI off.
                if (camera?.cameraInfo?.hasFlashUnit() == true) {
                    camera?.cameraControl?.enableTorch(isTorchOn)
                } else {
                    isTorchOn = false
                }
            } catch (exc: Exception) {
                Log.e("CameraScreen", "Failed to bind camera use cases", exc)
                Toast.makeText(context, "Camera failed to start", Toast.LENGTH_SHORT).show()
            }
        }

        cameraProviderFuture.addListener(listener, executor)

        // Clean up: release the camera when this composable is destroyed
        // (Activity finish, configuration change, etc.).
        onDispose {
            try {
                cameraProviderFuture.get().unbindAll()
            } catch (_: Exception) {
                // Provider may not yet be available — safe to ignore.
            }
        }
    }

    // ──────────────── UI layout ────────────────
    // Box stacks the preview underneath a translucent control panel pinned
    // to the bottom of the screen.
    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize()
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.75f))
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Status line showing current recording / camera state.
            Text(
                text = if (isRecording) "Recording video" else "Camera ready",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            Text(
                text = if (isTorchOn) "Torch Enabled" else "Torch Disabled",
                style = MaterialTheme.typography.bodyLarge
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Row 1: Photo and Video buttons.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                Button(onClick = { takePhoto(context, imageCapture) }) {
                    Text("Photo")
                }

                Button(onClick = {
                    if (isRecording) {
                        // Stop the active recording. The Finalize event in
                        // handleVideoEvent will fire and update state.
                        recording?.stop()
                        recording = null
                        isRecording = false
                    } else {
                        recording = startVideoRecording(
                            context = context,
                            videoCapture = videoCapture,
                            onStarted = { isRecording = true },
                            onStopped = {
                                isRecording = false
                                recording = null
                            }
                        )
                    }
                }) {
                    Text(if (isRecording) "Stop Video" else "Video")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Row 2: Torch toggle and camera switch.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                Button(onClick = {
                    // Front cameras typically don't have a hardware flash —
                    // refuse the toggle and tell the user why.
                    if (lensFacing != CameraSelector.LENS_FACING_BACK) {
                        Toast.makeText(
                            context,
                            "Torch only works on the back camera",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@Button
                    }

                    val hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
                    if (hasFlash) {
                        isTorchOn = !isTorchOn
                        camera?.cameraControl?.enableTorch(isTorchOn)

                        Toast.makeText(
                            context,
                            if (isTorchOn) "Torch ON" else "Torch OFF",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        // Edge case: some back cameras (e.g. emulator) lack a flash.
                        Toast.makeText(
                            context,
                            "Back camera has no flash unit",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }) {
                    Text(if (isTorchOn) "Torch: ON" else "Torch: OFF")
                }

                Button(onClick = {
                    // Always disable torch before switching, otherwise the LED
                    // would briefly stay on while the new camera initialises.
                    isTorchOn = false
                    lensFacing =
                        if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                            CameraSelector.LENS_FACING_FRONT
                        } else {
                            CameraSelector.LENS_FACING_BACK
                        }
                }) {
                    Text("Switch Camera")
                }
            }
        }
    }
}

/**
 * Capture a single still image and save it to the public Pictures/AASnapshot
 * folder using MediaStore (scoped-storage compatible — works on Android 10+
 * without WRITE_EXTERNAL_STORAGE).
 *
 * Filename is timestamped to avoid collisions on rapid successive shots.
 */
private fun takePhoto(
    context: android.content.Context,
    imageCapture: ImageCapture
) {
    val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        .format(System.currentTimeMillis())

    val contentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "IMG_$name")
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        // RELATIVE_PATH groups our captures under a dedicated subfolder
        // visible in the system Gallery / Files app.
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/AASnapshot")
    }

    val outputOptions = ImageCapture.OutputFileOptions
        .Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues
        )
        .build()

    imageCapture.takePicture(
        outputOptions,
        ContextCompat.getMainExecutor(context),
        object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                Toast.makeText(context, "Photo saved", Toast.LENGTH_SHORT).show()
            }

            override fun onError(exception: ImageCaptureException) {
                Log.e("CameraScreen", "Photo capture failed", exception)
                Toast.makeText(context, "Photo failed", Toast.LENGTH_SHORT).show()
            }
        }
    )
}

/**
 * Start a video recording. Saves to Movies/AASnapshot via MediaStore.
 *
 * Audio is enabled only if RECORD_AUDIO permission is currently granted —
 * we re-check at call time rather than relying on the earlier check, because
 * the user might have revoked it between then and now.
 *
 * Returns the active Recording handle so the caller can stop it later.
 * Returns null if starting fails (e.g. another recording is already active).
 */
private fun startVideoRecording(
    context: android.content.Context,
    videoCapture: VideoCapture<Recorder>,
    onStarted: () -> Unit,
    onStopped: () -> Unit
): Recording? {
    val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
        .format(System.currentTimeMillis())

    val contentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "VID_$name")
        put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/AASnapshot")
    }

    val outputOptions = MediaStoreOutputOptions.Builder(
        context.contentResolver,
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    ).setContentValues(contentValues).build()

    return try {
        val pendingRecording: PendingRecording =
            videoCapture.output.prepareRecording(context, outputOptions)

        val hasAudioPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (hasAudioPermission) {
            // withAudioEnabled() must be called BEFORE start(); calling it
            // after produces a silent video.
            pendingRecording.withAudioEnabled().start(
                ContextCompat.getMainExecutor(context)
            ) { event ->
                handleVideoEvent(context, event, onStarted, onStopped)
            }
        } else {
            // Fall back to silent video if permission was revoked.
            pendingRecording.start(
                ContextCompat.getMainExecutor(context)
            ) { event ->
                handleVideoEvent(context, event, onStarted, onStopped)
            }
        }
    } catch (exc: Exception) {
        Log.e("CameraScreen", "Video recording failed to start", exc)
        Toast.makeText(context, "Video failed to start", Toast.LENGTH_SHORT).show()
        null
    }
}

/**
 * Handles the lifecycle events emitted by an active video recording.
 *
 * Only Start and Finalize are surfaced to the UI here; Pause/Resume/Status
 * events are ignored via the else branch. Extend the when() if you add a
 * pause button or a recording timer.
 */
private fun handleVideoEvent(
    context: android.content.Context,
    event: VideoRecordEvent,
    onStarted: () -> Unit,
    onStopped: () -> Unit
) {
    when (event) {
        is VideoRecordEvent.Start -> {
            onStarted()
            Toast.makeText(context, "Video recording started", Toast.LENGTH_SHORT).show()
        }

        is VideoRecordEvent.Finalize -> {
            // Finalize fires both on success AND failure — check hasError().
            onStopped()

            if (event.hasError()) {
                Toast.makeText(context, "Video recording failed", Toast.LENGTH_SHORT).show()
                Log.e("CameraScreen", "Video finalize error: ${event.error}")
            } else {
                Toast.makeText(context, "Video saved", Toast.LENGTH_SHORT).show()
            }
        }

        else -> Unit
    }
}