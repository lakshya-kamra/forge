package com.laksh.forge.feature.formcheck

import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.laksh.forge.ui.components.Pill
import kotlinx.coroutines.isActive

/**
 * Plays the person's video with the analysis drawn over it, like a coach's telestrator:
 * skeleton, bar path, a velocity pill riding on the bar, the rep phase, a depth card and a
 * bar-height timeline underneath.
 *
 * The platform MediaPlayer on a TextureView avoids a new dependency; the overlay is a Compose
 * Canvas in the same aspect-locked box, synced by reading the player position once per frame.
 * The position lives in a State read only inside draw lambdas, so playback re-draws the
 * overlay without recomposing the screen.
 */
@Composable
fun FormResultPlayer(
    video: VideoRef,
    analysis: FormAnalysisUi,
    modifier: Modifier = Modifier
) {
    val player = rememberFormVideoPlayer(video)
    val family = analysis.report.lift.family
    val frames = analysis.frames

    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            // Portrait clips would be taller than the screen at full width; cap them so the
            // timeline stays visible under the video.
            val maxH = maxWidth * 1.25f
            val boxWidth = if (maxWidth / analysis.aspect > maxH) maxH * analysis.aspect else maxWidth
            Box(
                Modifier
                    .width(boxWidth)
                    .aspectRatio(analysis.aspect)
                    .clip(MaterialTheme.shapes.extraLarge)
                    .background(Color.Black)
                    .pointerInput(Unit) { detectTapGestures { player.toggle() } }
                    .semantics { contentDescription = "Your set with the analysis drawn over it. Tap to play or pause." }
            ) {
                AndroidView(factory = { ctx -> player.textureView(ctx) }, modifier = Modifier.fillMaxSize())
                OverlayCanvas(frames, player.position, family, Modifier.fillMaxSize())
                OverlayChips(frames, analysis.report.reps, player.position, family, Modifier.fillMaxSize().padding(12.dp))
                player.error?.let {
                    Text(
                        it,
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.align(Alignment.Center).padding(24.dp)
                    )
                }
            }
        }
        PlaybackControls(player, analysis)
        TimelineCard(analysis, player.position, onSeek = player::seekTo)
    }
}

// ---------------------------------------------------------------------------- player

@Stable
class FormVideoPlayer internal constructor(private val mp: MediaPlayer) {
    /** Prepares [video] asynchronously, reading straight from the gallery Uri (no copy). */
    internal fun open(context: android.content.Context, video: VideoRef) {
        runCatching {
            mp.setOnPreparedListener {
                durationMs = it.duration.toLong().coerceAtLeast(video.durationMs)
                it.isLooping = true
                prepared = true
                play()
            }
            mp.setOnErrorListener { _, what, _ ->
                error = "This video can't be played here (code $what). The analysis below still stands."
                true
            }
            mp.setDataSource(context, video.uri)
            mp.prepareAsync()
        }.onFailure { e -> error = e.message ?: "This video can't be played here." }
    }

    val position: MutableLongState = mutableLongStateOf(0L)
    var prepared by mutableStateOf(false)
        internal set
    var playing by mutableStateOf(false)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var durationMs by mutableLongStateOf(0L)
        internal set
    var error by mutableStateOf<String?>(null)
        internal set
    internal var released = false
    private var surface: Surface? = null

    fun textureView(ctx: android.content.Context): TextureView = TextureView(ctx).apply {
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                val s = Surface(st)
                surface = s
                if (!released) runCatching { mp.setSurface(s) }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                if (!released) runCatching { mp.setSurface(null) }
                surface?.release()
                surface = null
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
    }

    fun play() {
        if (!prepared || released) return
        runCatching {
            mp.start()
            // Setting a speed also starts playback on some versions, so it is only ever
            // applied together with start(). Always applied, so going back to 1x takes effect.
            mp.playbackParams = PlaybackParams().setSpeed(speed)
            playing = true
        }
    }

    fun pause() {
        if (!prepared || released) return
        runCatching { mp.pause() }
        playing = false
    }

    fun toggle() = if (playing) pause() else play()

    fun changeSpeed(s: Float) {
        speed = s
        if (playing) play()
    }

    fun seekTo(ms: Long) {
        if (!prepared || released) return
        val t = ms.coerceIn(0L, durationMs)
        position.longValue = t
        // SEEK_CLOSEST lands on the exact frame the overlay is drawing, not the keyframe.
        runCatching { mp.seekTo(t, MediaPlayer.SEEK_CLOSEST) }
    }

    internal fun readPosition() {
        if (released || !prepared) return
        runCatching { position.longValue = mp.currentPosition.toLong() }
    }

    internal fun release() {
        released = true
        playing = false
        runCatching { mp.release() }
        surface?.release()
        surface = null
    }
}

@Composable
private fun rememberFormVideoPlayer(video: VideoRef): FormVideoPlayer {
    val context = LocalContext.current
    val player = remember(video.uri) { FormVideoPlayer(MediaPlayer()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(player, lifecycle) {
        player.open(context, video)
        // Stop a looping clip (and any audio it has) when the app leaves the screen.
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) player.pause() }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            player.release()
        }
    }
    LaunchedEffect(player, player.playing) {
        while (isActive && player.playing) {
            withFrameMillis { }
            player.readPosition()
        }
    }
    return player
}

// ---------------------------------------------------------------------------- overlay

private const val TRAIL_MS = 4_000L

@Composable
private fun OverlayCanvas(frames: List<OverlayFrame>, position: State<Long>, family: LiftFamily, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val bone = Color.White
    val up = MaterialTheme.colorScheme.primary
    val down = MaterialTheme.colorScheme.tertiary
    val pillBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val pillFg = MaterialTheme.colorScheme.onSurface
    val pillStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = pillFg)
    Canvas(modifier) {
        val now = position.value
        val i = frames.indexAt(now)
        if (i < 0) return@Canvas
        val f = frames[i]
        fun PointN.px() = Offset(x * size.width, y * size.height)

        // Bar path: the last few seconds, fading out, so each rep's line reads on its own.
        var prev: Offset? = null
        var j = i
        while (j > 0 && now - frames[j - 1].tMs <= TRAIL_MS) j--
        for (k in j..i) {
            val fr = frames[k]
            val b = fr.bar
            if (b == null || !fr.barTracked) { prev = null; continue }
            val p = b.px()
            val age = (now - fr.tMs).toFloat() / TRAIL_MS
            prev?.let { q ->
                val v = fr.velocityMs ?: 0f
                drawLine(
                    color = (if (v >= 0f) up else down).copy(alpha = (1f - age).coerceIn(0.15f, 1f)),
                    start = q, end = p, strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round
                )
            }
            prev = p
        }

        drawSkeleton(f, family, bone)

        // Bar marker and the velocity pill that rides beside it.
        f.bar?.let { b ->
            val c = b.px()
            if (f.barTracked) {
                drawCircle(Color.Black.copy(alpha = 0.4f), 11.dp.toPx(), c, style = Stroke(5.dp.toPx()))
                drawCircle(Color.White, 11.dp.toPx(), c, style = Stroke(2.5.dp.toPx()))
                drawCircle(Color.White, 3.dp.toPx(), c)
            } else {
                // Recovered from the pose: shown, but visibly not a measurement.
                drawCircle(Color.White.copy(alpha = 0.7f), 11.dp.toPx(), c, style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))))
            }
            val label = if (f.barTracked) FormCheckText.velocityPill(f.velocityMs) else "tracking lost"
            if (label != null) {
                val layout = measurer.measure(label, pillStyle)
                val padH = 10.dp.toPx()
                val padV = 5.dp.toPx()
                val w = layout.size.width + padH * 2
                val h = layout.size.height + padV * 2
                // Pill sits right of the plate, flipped left near the edge so it never clips.
                var x = c.x + 18.dp.toPx()
                if (x + w > size.width - 4.dp.toPx()) x = c.x - 18.dp.toPx() - w
                val y = (c.y - h / 2).coerceIn(4.dp.toPx(), size.height - h - 4.dp.toPx())
                drawRoundRect(pillBg.copy(alpha = 0.92f), Offset(x, y), Size(w, h), CornerRadius(h / 2))
                val v = f.velocityMs ?: 0f
                if (f.barTracked && f.velocityMs != null) {
                    drawCircle(if (v >= 0f) up else down, 3.5.dp.toPx(), Offset(x + padH * 0.6f, y + h / 2))
                }
                drawText(layout, topLeft = Offset(x + padH, y + padV))
            }
        }
    }
}

private fun DrawScope.drawSkeleton(f: OverlayFrame, family: LiftFamily, color: Color) {
    fun Joint.at() = f.joints[this]?.let { Offset(it.x * size.width, it.y * size.height) }
    val chains = buildList {
        add(listOf(Joint.SHOULDER, Joint.HIP, Joint.KNEE, Joint.ANKLE))
        // Arms matter for bench and for where the bar hangs in a deadlift.
        if (family == LiftFamily.BENCH || family == LiftFamily.DEADLIFT || family == LiftFamily.OTHER) {
            add(listOf(Joint.SHOULDER, Joint.ELBOW, Joint.WRIST))
        }
    }
    val shadow = Color.Black.copy(alpha = 0.35f)
    for (chain in chains) {
        // Only bones whose two ends were both seen: a missing hip must not become a
        // shoulder-to-knee line that was never measured.
        val path = Path()
        var drew = false
        chain.zipWithNext().forEach { (a, b) ->
            val pa = a.at()
            val pb = b.at()
            if (pa != null && pb != null) {
                path.moveTo(pa.x, pa.y)
                path.lineTo(pb.x, pb.y)
                drew = true
            }
        }
        if (!drew) continue
        drawPath(path, shadow, style = Stroke(6.dp.toPx(), cap = StrokeCap.Round))
        drawPath(path, color, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
    }
    f.joints.values.forEach { p ->
        val c = Offset(p.x * size.width, p.y * size.height)
        drawCircle(shadow, 6.dp.toPx(), c)
        drawCircle(color, 4.dp.toPx(), c)
    }
    // The thigh against a flat reference: the depth judgement made visible.
    val hip = Joint.HIP.at()
    val knee = Joint.KNEE.at()
    if (family == LiftFamily.SQUAT && hip != null && knee != null) {
        drawLine(
            Color.White.copy(alpha = 0.6f),
            Offset(knee.x - (hip.x - knee.x) * 0.2f, knee.y),
            Offset(hip.x + (hip.x - knee.x) * 0.2f, knee.y),
            strokeWidth = 1.5.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
        )
    }
}

/** Phase chip and, for squats, the depth card. Recompose only when their text changes. */
@Composable
private fun OverlayChips(frames: List<OverlayFrame>, reps: List<RepLine>, position: State<Long>, family: LiftFamily, modifier: Modifier) {
    val phase by remember(frames, family) {
        derivedStateOf { frames.frameAt(position.value)?.phase?.let { FormCheckText.phaseLabel(family, it) } }
    }
    val rep by remember(frames) { derivedStateOf { frames.frameAt(position.value)?.repIndex } }
    // Live thigh angle on the way down; once the rep's bottom has passed, the card holds the
    // rep's deepest reading, which is what the depth check judges.
    val depthDeg by remember(frames, family, reps) {
        derivedStateOf {
            if (family != LiftFamily.SQUAT) return@derivedStateOf null
            val t = position.value
            val f = frames.frameAt(t) ?: return@derivedStateOf null
            if (f.phase == null || f.phase == RepPhase.SETUP) return@derivedStateOf null
            val rep = reps.firstOrNull { it.index == f.repIndex }
            val v = if (rep != null && t >= rep.bottomMs) rep.depthDegAboveFlat ?: f.thighDegAboveFlat?.toDouble()
            else f.thighDegAboveFlat?.toDouble()
            v?.let { Math.round(it).toInt() }
        }
    }
    // Once a rep's bottom has passed: where the hip joint ended up against the knee joint.
    val hipKnee by remember(frames, family, reps) {
        derivedStateOf {
            if (family != LiftFamily.SQUAT) return@derivedStateOf null
            val t = position.value
            val f = frames.frameAt(t) ?: return@derivedStateOf null
            val rep = reps.firstOrNull { it.index == f.repIndex } ?: return@derivedStateOf null
            if (t < rep.bottomMs) null else rep.hipAboveKneeCm?.let { FormCheckText.hipKneeLine(it) }
        }
    }
    Box(modifier) {
        Row(Modifier.align(Alignment.TopStart), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            rep?.let { OverlayChip("Rep ${it + 1}") }
            AnimatedContent(phase, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "phase") { p ->
                if (p != null) OverlayChip(p, strong = true)
            }
        }
        AnimatedVisibility(depthDeg != null, Modifier.align(Alignment.TopEnd), enter = fadeIn(), exit = fadeOut()) {
            val d = (depthDeg ?: 0).toDouble()
            Column(
                Modifier
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.92f))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(FormCheckText.depthHeadline(d), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Text(FormCheckText.depthDetail(d), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                hipKnee?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun OverlayChip(text: String, strong: Boolean = false) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal,
        color = if (strong) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .clip(CircleShape)
            .background(
                (if (strong) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest).copy(alpha = 0.92f)
            )
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

// ---------------------------------------------------------------------------- controls

private val SPEEDS = listOf(0.25f to "¼×", 0.5f to "½×", 1f to "1×")

@Composable
private fun PlaybackControls(player: FormVideoPlayer, analysis: FormAnalysisUi) {
    val haptics = LocalHapticFeedback.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledIconButton(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                player.toggle()
            },
            enabled = player.prepared,
            shapes = IconButtonDefaults.shapes()
        ) {
            Icon(if (player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (player.playing) "Pause" else "Play")
        }
        SPEEDS.forEach { (s, label) ->
            Pill(
                label,
                filled = player.speed == s,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    player.changeSpeed(s)
                }
            )
        }
        // Jump straight to a rep: the bottom of each is where depth and the grind live.
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)
        ) {
            analysis.report.reps.forEach { r ->
                Text(
                    "${r.index + 1}",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .pointerInput(r.index) { detectTapGestures { player.seekTo(r.startMs) } }
                        .padding(horizontal = 12.dp, vertical = 7.dp)
                        .semantics { contentDescription = "Go to rep ${r.index + 1}" }
                )
            }
        }
    }
}

/**
 * Bar height over the whole clip with depth (rep bottoms) and speed (mean up velocity)
 * markers, then - for squats with pose - the thigh angle against flat, with the +/-8° band
 * that video can't call. A cursor marks the playback position; drag or tap either to scrub.
 */
@Composable
private fun TimelineCard(analysis: FormAnalysisUi, position: State<Long>, onSeek: (Long) -> Unit) {
    val frames = analysis.frames
    val report = analysis.report
    val squat = report.lift.family == LiftFamily.SQUAT
    val duration = report.durationMs.coerceAtLeast(frames.lastOrNull()?.tMs ?: 1L).coerceAtLeast(1L)
    val heights = remember(frames) { frames.mapNotNull { it.barHeightM } }
    val maxH = remember(heights) { (heights.maxOrNull() ?: 0f).coerceAtLeast(0.05f) }
    val thighCount = remember(frames, squat) { if (squat) frames.count { it.thighDegAboveFlat != null } else 0 }
    val line = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val marker = MaterialTheme.colorScheme.tertiary
    val cursor = MaterialTheme.colorScheme.onSurface
    val thighLine = MaterialTheme.colorScheme.secondary
    val band = MaterialTheme.colorScheme.tertiaryContainer
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)

    val current by remember(frames) { derivedStateOf { frames.frameAt(position.value) } }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.extraLarge)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(16.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TimelineStat("Bar depth", current?.barHeightM?.let { FormCheckText.cm(maxH - it) } ?: "—")
            if (squat) {
                TimelineStat(
                    "To parallel",
                    current?.thighDegAboveFlat?.let { d -> val v = Math.round(d).toInt(); if (v >= 0) "$v° above" else "${-v}° below" } ?: "—"
                )
            }
            TimelineStat("Time", FormCheckText.clock(position.value))
        }
        Spacer(Modifier.height(10.dp))
        if (heights.size < 2) {
            Text(
                if (report.plateDiameterM == null) "No plate was calibrated, so the bar height isn't measured."
                else "The bar wasn't tracked well enough to draw its height.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(96.dp)
                    .scrubbable(duration, onSeek)
                    .semantics { contentDescription = "Bar height over time. Drag to scrub." }
            ) {
                val top = 14.dp.toPx()
                val h = size.height - top
                fun x(t: Long) = t.toFloat() / duration * size.width
                fun y(m: Float) = top + h - (m / maxH) * h

                drawLine(grid, Offset(0f, top + h), Offset(size.width, top + h), strokeWidth = 1.dp.toPx())
                val path = Path()
                var started = false
                for (f in frames) {
                    val m = f.barHeightM
                    if (m == null) {
                        // A gap in tracking stays a gap; joining across it would invent a path.
                        started = false
                    } else if (!started) {
                        path.moveTo(x(f.tMs), y(m))
                        started = true
                    } else {
                        path.lineTo(x(f.tMs), y(m))
                    }
                }
                drawPath(path, line, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))

                // Depth markers at each rep's bottom, speed labels above each rep's ascent.
                for (r in report.reps) {
                    val bx = x(r.bottomMs)
                    drawCircle(marker, 4.dp.toPx(), Offset(bx, top + h - 2.dp.toPx()))
                    r.meanUpMs?.let { v ->
                        val layout = measurer.measure(String.format(java.util.Locale.US, "%.2f", v), labelStyle)
                        val lx = (x((r.bottomMs + r.endMs) / 2) - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width)
                        drawText(layout, topLeft = Offset(lx, 0f))
                    }
                }
                val cx = x(position.value)
                drawLine(cursor, Offset(cx, 0f), Offset(cx, size.height), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Dots mark each rep's bottom; numbers are mean speed up (m/s, ±${FormCheckText.VELOCITY_BAND_MS}).",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (thighCount >= 2) {
            Spacer(Modifier.height(12.dp))
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(72.dp)
                    .scrubbable(duration, onSeek)
                    .semantics { contentDescription = "Thigh angle against flat over time. Drag to scrub." }
            ) {
                fun x(t: Long) = t.toFloat() / duration * size.width
                fun y(deg: Float) = (THIGH_MAX - deg.coerceIn(THIGH_MIN, THIGH_MAX)) / (THIGH_MAX - THIGH_MIN) * size.height
                val b = FormCheckText.DEPTH_BORDERLINE_DEG.toFloat()
                // The band video can't call, and parallel itself.
                drawRect(band.copy(alpha = 0.55f), Offset(0f, y(b)), Size(size.width, y(-b) - y(b)))
                drawLine(
                    grid, Offset(0f, y(0f)), Offset(size.width, y(0f)), strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))
                )
                val path = Path()
                var started = false
                for (f in frames) {
                    val d = f.thighDegAboveFlat
                    if (d == null) {
                        started = false
                    } else if (!started) {
                        path.moveTo(x(f.tMs), y(d))
                        started = true
                    } else {
                        path.lineTo(x(f.tMs), y(d))
                    }
                }
                drawPath(path, thighLine, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
                val layout = measurer.measure("parallel", labelStyle)
                drawText(layout, topLeft = Offset(4.dp.toPx(), (y(b) - layout.size.height).coerceAtLeast(0f)))
                val cx = x(position.value)
                drawLine(cursor, Offset(cx, 0f), Offset(cx, size.height), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Thigh angle against flat (hip and knee joint centres). The shaded ±${FormCheckText.DEPTH_BORDERLINE_DEG.toInt()}° is too close to call on video.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Plot range for the thigh curve: standing is ~90° above flat, deep squats reach ~20° below. */
private const val THIGH_MIN = -30f
private const val THIGH_MAX = 90f

/** Tap or drag across a timeline to seek. */
private fun Modifier.scrubbable(duration: Long, onSeek: (Long) -> Unit): Modifier = this
    .pointerInput(duration) {
        detectTapGestures { p -> onSeek((p.x / size.width * duration).toLong()) }
    }
    .pointerInput(duration) {
        detectHorizontalDragGestures { change, _ ->
            onSeek((change.position.x / size.width * duration).toLong().coerceIn(0L, duration))
        }
    }

@Composable
private fun TimelineStat(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    }
}
