package com.laksh.forge.feature.formcheck

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Range
import android.view.OrientationEventListener
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileDescriptorOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.laksh.forge.ui.components.EmptyState
import com.laksh.forge.ui.components.Pill
import com.laksh.forge.ui.components.SecureWindow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Films a set straight into the person's gallery (Movies/Forge Form) - never into Forge's own
 * storage - with a side-view framing guide. No audio: nothing to analyse there, and it keeps
 * the microphone permission out of the app.
 *
 * 60 fps is requested where the camera supports it with preview + video at 1080p, because the
 * video velocity apps that held up against a reference system were filmed at 60 fps
 * (Renner 2024, tech.md section 3). The analysis still reads the real frame times from the
 * file; the fps shown here is only what was asked for.
 */
@Composable
fun FormRecorder(
    lift: FormLift,
    onRecorded: (Uri) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    SecureWindow()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val currentOnRecorded by rememberUpdatedState(onRecorded)

    var hasPermission by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasPermission = it }
    LaunchedEffect(Unit) { if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA) }

    if (!hasPermission) {
        BackHandler(onBack = onClose)
        Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.safeDrawing)) {
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
                Icon(Icons.Outlined.Close, "Close camera")
            }
            EmptyState(
                icon = Icons.Outlined.Videocam,
                title = "Camera access needed",
                body = "Forge films into your own gallery (${FormVideo.albumLabel}) and doesn't keep the video itself.",
                modifier = Modifier.align(Alignment.Center),
                action = { Pill("Allow camera", filled = true, onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) }
            )
        }
        return
    }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val recorder = remember {
        Recorder.Builder()
            // 1080p, not 4K: 4K quadruples decode cost and memory for no tracking gain.
            .setQualitySelector(
                QualitySelector.fromOrderedList(
                    listOf(Quality.FHD, Quality.HD),
                    FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)
                )
            )
            .build()
    }
    val videoCapture = remember { VideoCapture.withOutput(recorder) }

    // Hold the screen still while this camera is up: a recreate on rotation would cancel the
    // self-timer and orphan a take mid-set. The clip's own rotation follows how the phone is
    // physically held (people stand it landscape on the floor), read from the sensor, so a
    // landscape set is saved upright even with auto-rotate off. Fixed when recording starts.
    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val previous = activity?.requestedOrientation
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                videoCapture.targetRotation = when (orientation) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose {
            listener.disable()
            if (activity != null && previous != null) activity.requestedOrientation = previous
        }
    }

    var fps by remember { mutableIntStateOf(0) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var isRecording by remember { mutableStateOf(false) }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    var countdown by remember { mutableIntStateOf(0) }
    var timerSeconds by rememberSaveable { mutableIntStateOf(5) }
    // Android 8-9: the document the person created, and its descriptor, until Finalize.
    var pendingDoc by remember { mutableStateOf<Pair<Uri, ParcelFileDescriptor>?>(null) }

    var boundProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    // Finalize arrives after onDispose when the screen goes away mid-take; the clip is still
    // in the gallery, but the flow it would have started has been left.
    val disposed = remember { booleanArrayOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            disposed[0] = true
            // Leaving mid-set still finalizes the file into the gallery; it is the person's.
            runCatching { recording?.stop() }
            runCatching { boundProvider?.unbindAll() }
            view.keepScreenOn = false
        }
    }

    LaunchedEffect(Unit) {
        runCatching {
            val provider = ProcessCameraProvider.awaitInstance(context)
            boundProvider = provider
            val preview = Preview.Builder().build().apply { surfaceProvider = previewView.surfaceProvider }
            val selector = CameraSelector.DEFAULT_BACK_CAMERA
            provider.unbindAll()
            val sixty = runCatching {
                val probe = SessionConfig(listOf(preview, videoCapture))
                val ranges: Set<Range<Int>> = provider.getCameraInfo(selector).getSupportedFrameRateRanges(probe)
                ranges.firstOrNull { it.lower == 60 && it.upper == 60 } ?: ranges.firstOrNull { it.upper == 60 }
            }.getOrNull()
            if (sixty != null) {
                provider.bindToLifecycle(lifecycleOwner, selector, SessionConfig(listOf(preview, videoCapture), null, emptyList(), sixty))
                fps = 60
            } else {
                provider.bindToLifecycle(lifecycleOwner, selector, preview, videoCapture)
                fps = 30
            }
        }.onFailure { e -> cameraError = e.message ?: "The camera couldn't start." }
    }

    val onEvent: (VideoRecordEvent, Uri?) -> Unit = { event, docUri ->
        when (event) {
            is VideoRecordEvent.Start -> {
                isRecording = true
                view.keepScreenOn = true
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            }
            is VideoRecordEvent.Status -> elapsedMs = event.recordingStats.recordedDurationNanos / 1_000_000
            is VideoRecordEvent.Finalize -> {
                isRecording = false
                recording = null
                view.keepScreenOn = false
                pendingDoc?.second?.let { runCatching { it.close() } }
                pendingDoc = null
                val out = docUri ?: event.outputResults.outputUri
                when {
                    // Checked first: with no valid data CameraX deletes the file even though a
                    // Uri was handed out.
                    event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA -> {
                        haptics.performHapticFeedback(HapticFeedbackType.Reject)
                        cameraError = "Nothing was recorded. Hold record a little longer."
                    }
                    // Some errors (size limit, source stopped) still leave a playable file.
                    event.hasError() && out == Uri.EMPTY -> {
                        haptics.performHapticFeedback(HapticFeedbackType.Reject)
                        cameraError = "The recording failed (error ${event.error}). Try again."
                    }
                    !disposed[0] -> currentOnRecorded(out)
                }
            }
            else -> Unit
        }
    }

    @SuppressLint("MissingPermission") // No audio is recorded, so only CAMERA (checked above) is used.
    fun startInto(docUri: Uri?) {
        cameraError = null
        val executor = ContextCompat.getMainExecutor(context)
        recording = if (docUri == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val opts = MediaStoreOutputOptions.Builder(context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                .setContentValues(FormVideo.galleryValues(FormVideo.displayName(lift)))
                .build()
            recorder.prepareRecording(context, opts).start(executor) { onEvent(it, null) }
        } else {
            val uri = docUri ?: return
            val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
            if (pfd == null) {
                cameraError = "That file couldn't be opened for recording."
                return
            }
            pendingDoc = uri to pfd
            recorder.prepareRecording(context, FileDescriptorOutputOptions.Builder(pfd).build()).start(executor) { onEvent(it, uri) }
        }
    }

    fun countdownThen(start: () -> Unit) {
        scope.launch {
            for (s in timerSeconds downTo 1) {
                countdown = s
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                delay(1000)
            }
            countdown = 0
            runCatching { start() }.onFailure { e -> cameraError = e.message ?: "The recording couldn't start." }
        }
    }

    // Android 8-9 have no MediaStore RELATIVE_PATH without a storage permission, so the
    // person creates the file themselves (mirrors GalleryPhotos' folder fallback).
    val createDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { uri ->
        if (uri != null) countdownThen { startInto(uri) }
    }

    fun toggle() {
        if (countdown > 0) return
        val active = recording
        if (active != null) {
            haptics.performHapticFeedback(HapticFeedbackType.ToggleOff)
            active.stop()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) countdownThen { startInto(null) }
        else createDoc.launch(FormVideo.displayName(lift))
    }

    // Back while filming stops and keeps the clip instead of throwing it away.
    BackHandler { if (recording != null) recording?.stop() else onClose() }

    Box(modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
        SideViewGuide(Modifier.fillMaxSize())

        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(onClick = { if (recording != null) recording?.stop() else onClose() }, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Outlined.Close, "Close camera")
                }
                Spacer(Modifier.weight(1f))
                AnimatedVisibility(isRecording, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
                    Row(
                        Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.error)
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onError))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            String.format(Locale.US, "%d:%02d", elapsedMs / 60_000, (elapsedMs / 1000) % 60),
                            color = MaterialTheme.colorScheme.onError,
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                if (fps > 0) {
                    Text(
                        "$fps fps",
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            AnimatedVisibility(!isRecording) {
                Text(
                    "Phone on the floor, 2-3 m away, side on to the bar. Whole body and the plate in frame. " +
                        (if (fps == 30) "This camera films at 30 fps here, so speeds are rougher. " else "") +
                        // Android 8-9 save through a file picker, which also offers cloud drives.
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) "When asked where to save, pick a folder on this phone, not a cloud drive." else "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.large)
                        .background(Color.Black.copy(alpha = 0.45f))
                        .padding(12.dp)
                )
            }
            Spacer(Modifier.weight(1f))
            cameraError?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onError,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.error.copy(alpha = 0.9f))
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
                Spacer(Modifier.height(10.dp))
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // A timer, because the person has to walk from the phone to the bar.
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    FilledTonalIconButton(
                        onClick = { timerSeconds = when (timerSeconds) { 0 -> 5; 5 -> 10; else -> 0 } },
                        enabled = !isRecording,
                        shapes = IconButtonDefaults.shapes()
                    ) { Icon(Icons.Outlined.Timer, "Self-timer") }
                    Text(if (timerSeconds == 0) "Off" else "${timerSeconds}s", color = Color.White, style = MaterialTheme.typography.labelMedium)
                }
                RecordButton(recording = isRecording, enabled = fps > 0 || isRecording, onClick = ::toggle)
                Spacer(Modifier.size(48.dp))
            }
        }

        AnimatedContent(
            targetState = countdown,
            transitionSpec = { (scaleIn(initialScale = 1.4f) + fadeIn()) togetherWith (scaleOut(targetScale = 0.6f) + fadeOut()) },
            modifier = Modifier.align(Alignment.Center),
            label = "countdown"
        ) { n ->
            if (n > 0) Text("$n", color = Color.White, fontSize = 120.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** White ring; the centre morphs from a circle to a rounded square while filming. */
@Composable
private fun RecordButton(recording: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val corner = animateDpAsState(
        targetValue = if (recording) 8.dp else 30.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "recordShape"
    )
    val inner = animateDpAsState(
        targetValue = if (recording) 30.dp else 60.dp,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "recordSize"
    )
    Box(
        Modifier
            .size(78.dp)
            .clip(CircleShape)
            .border(4.dp, Color.White, CircleShape)
            .clickable(
                enabled = enabled,
                onClickLabel = if (recording) "Stop filming" else "Start filming",
                role = Role.Button,
                onClick = onClick
            )
            .semantics { contentDescription = if (recording) "Stop filming" else "Start filming" },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(inner.value)
                .clip(RoundedCornerShape(corner.value))
                .background(MaterialTheme.colorScheme.error)
        )
    }
}

/**
 * Floor line, a side-on lifter box and a plate-height marker. Matching it keeps the bar's end
 * square to the lens - a plate seen at an angle reads as an ellipse and throws off the scale.
 */
@Composable
private fun SideViewGuide(modifier: Modifier) {
    Canvas(modifier) {
        val guide = Color.White.copy(alpha = 0.7f)
        val dash = PathEffect.dashPathEffect(floatArrayOf(18f, 14f))
        val w = size.width
        val h = size.height
        val floorY = h * 0.86f
        drawLine(guide, Offset(w * 0.06f, floorY), Offset(w * 0.94f, floorY), strokeWidth = 2.dp.toPx(), pathEffect = dash)

        // The lifter should fill most of the height with room above the head for a deadlift
        // lockout or a squat stand-up.
        val boxW = minOf(w * 0.5f, h * 0.45f)
        val top = h * 0.14f
        drawRoundRect(
            guide.copy(alpha = 0.35f),
            topLeft = Offset((w - boxW) / 2f, top),
            size = Size(boxW, floorY - top),
            cornerRadius = CornerRadius(24.dp.toPx()),
            style = Stroke(width = 1.5.dp.toPx(), pathEffect = dash)
        )
        // Where the plate end of the bar sits: it has to stay in frame for the whole set.
        val plateR = (floorY - top) * 0.13f
        drawCircle(guide, radius = plateR, center = Offset(w / 2f, floorY - plateR - (floorY - top) * 0.36f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
        drawCircle(guide, radius = 3.dp.toPx(), center = Offset(w / 2f, floorY - plateR - (floorY - top) * 0.36f))
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
