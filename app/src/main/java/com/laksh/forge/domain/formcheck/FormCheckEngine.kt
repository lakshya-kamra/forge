package com.laksh.forge.domain.formcheck

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Decodes a set video in memory and measures it: pose (MediaPipe, VIDEO mode) and the plate
 * (NCC tracker) run on the SAME decoded frame, one decode for both, and each frame is recycled
 * straight after. Only numbers survive; nothing visual leaves the phone.
 *
 * - Frame times come from MediaExtractor (real PTS, sorted out of decode order), never
 *   index / fps: phone video is often variable-rate (tech.md section 2).
 * - Frames come from MediaMetadataRetriever, already upright, a few at a time.
 * - Scale: the plate's diameter spans 2r pixels in the calibration frame; r is rescaled to
 *   the decoded frame size before anything is measured.
 * - Pose runs on a downscaled copy (<= 960 px), every frame up to ~45 fps and every other
 *   frame above that (pose at 30 Hz is plenty for depth and torso; the bar needs every frame).
 * - When the plate tracker loses the plate for a few frames, the search is re-centred near the
 *   pose (wrist for bench and deadlift, shoulder for squat, plus the plate's offset from that
 *   joint learned over the last confidently tracked frames, [PlateProxy]), unless that point is
 *   implausibly far from where the plate was last seen. Those frames are flagged and left out
 *   of the numbers.
 */
object FormCheckEngine {

    /** Plate radius in the tracking image: big enough for NCC, small enough to stay fast. */
    private const val TRACK_RADIUS = 20f
    private const val MAX_FRAMES = 3600
    private const val POSE_EVERY_FRAME_UP_TO_FPS = 45.0

    /** A pose-based re-centre further than this many plate radii from the last tracked spot is not trusted. */
    private const val MAX_RECOVER_JUMP_RADII = 3f

    suspend fun analyse(
        context: Context,
        video: Uri,
        lift: Lift,
        plate: PlateCalibration?,
        onProgress: (AnalysisProgress) -> Unit
    ): FormAnalysis {
        onProgress(AnalysisProgress(0f, "Reading frame times"))
        val pts = frameTimesUs(context, video)
        if (pts.isEmpty()) throw IllegalStateException("That video has no frames Forge can read.")
        val durationMs = (pts.last() - pts.first()) / 1000
        val fps = if (pts.size > 1 && durationMs > 0) (pts.size - 1) * 1000.0 / durationMs else 30.0
        val warnings = mutableListOf<String>()
        if (fps < QualityGate.MIN_FPS) warnings += "This video is ${fps.toInt()} fps; bar speeds and the score need 30 fps or more."
        if (plate == null && lift.kind != LiftKind.OTHER) warnings += "No plate was marked, so bar speed and path weren't measured."

        onProgress(AnalysisProgress(0.02f, "Loading the pose model"))
        var pose: PoseEstimator? = try {
            PoseEstimator.create(context)
        } catch (e: Exception) {
            null
        } catch (e: LinkageError) {
            // The native library didn't load on this phone: measure the bar only.
            null
        }
        if (pose == null) warnings += "Pose tracking couldn't start on this phone, so joints, depth and torso angle weren't measured."

        if (pose == null && plate == null) {
            val score = FormScoring.score(lift, emptyList(), QualityGate(fps, null, null))
            return FormAnalysis(fps, durationMs, emptyList(), emptyList(), score, null, warnings)
        }

        val used = if (pts.size > MAX_FRAMES) {
            warnings += "Only the first ${MAX_FRAMES / 60} s or so were analysed."
            pts.subList(0, MAX_FRAMES)
        } else pts
        val t0 = used.first()
        val poseStride = if (fps > POSE_EVERY_FRAME_UP_TO_FPS) 2 else 1
        val kind = lift.kind
        // The pose point the plate travels with: the hands hold it on bench and deadlift, the
        // upper back carries it on a squat.
        val proxyJoint = when (kind) {
            LiftKind.BENCH, LiftKind.DEADLIFT -> BodyJoint.WRIST
            LiftKind.SQUAT -> BodyJoint.SHOULDER
            LiftKind.OTHER -> null
        }

        val frameTimes = ArrayList<Long>(used.size)
        val poseSamples = if (pose != null) ArrayList<PoseSample>(used.size / poseStride + 1) else null
        val observations = if (plate != null) ArrayList<BarObservation>(used.size) else null
        var tracker: BarTracker? = null
        var trackW = 1
        var trackH = 1
        var trackScale = 1f
        var trackRadius = TRACK_RADIUS
        var mPerPx = 0.0
        var frameAspect = 9.0 / 16.0
        val proxy = PlateProxy()
        var lastX = 0f
        var lastY = 0f
        val message = when {
            pose != null && plate != null -> "Tracking pose and plate"
            pose != null -> "Tracking pose"
            else -> "Tracking the plate"
        }

        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, video)
            val frameCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toIntOrNull()
            } else null
            val n = min(used.size, frameCount ?: used.size)
            var i = 0
            var batch = 4
            var sized = false
            while (i < n) {
                coroutineContext.ensureActive()
                val frames: List<Bitmap> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && frameCount != null) {
                    mmr.getFramesAtIndex(i, min(batch, n - i))
                } else {
                    listOfNotNull(mmr.getFrameAtTime(used[i], MediaMetadataRetriever.OPTION_CLOSEST))
                }
                if (frames.isEmpty()) break
                for (bmp in frames) {
                    if (i >= n) { bmp.recycle(); continue }
                    if (!sized) {
                        sized = true
                        frameAspect = bmp.width.toDouble() / max(1, bmp.height)
                        // A 1080p ARGB frame is ~8 MB: keep a batch under ~64 MB (tech.md section 2).
                        batch = (64L * 1024 * 1024 / max(1, bmp.byteCount)).toInt().coerceIn(1, 8)
                    }
                    val tMs = (used[i] - t0) / 1000
                    frameTimes += tMs

                    // Pose first, on the same decoded frame the bar uses.
                    val estimator = pose
                    val sample: PoseSample? = if (estimator != null && i % poseStride == 0) {
                        try {
                            estimator.detect(bmp, tMs).also { poseSamples?.add(it) }
                        } catch (e: RuntimeException) {
                            // Even the CPU delegate failed mid-set: stop pose, keep the bar.
                            runCatching { estimator.close() }
                            pose = null
                            poseSamples?.clear()
                            warnings += "Pose tracking stopped partway, so joints, depth and torso angle weren't measured."
                            null
                        }
                    } else null

                    if (plate != null && observations != null) {
                        val tr = tracker
                        if (tr == null) {
                            val setup = TrackSetup.of(plate, bmp.width, TRACK_RADIUS)
                            trackScale = setup.scale
                            trackRadius = setup.radius
                            val luma = Luma.fromLarge(bmp, setup.scale)
                            trackW = luma.width
                            trackH = luma.height
                            mPerPx = setup.metresPerPx
                            tracker = BarTracker(luma, setup.cx, setup.cy, max(4, (setup.radius * 0.9f).toInt()))
                            observations += BarObservation(setup.cx, setup.cy, true)
                            lastX = setup.cx
                            lastY = setup.cy
                        } else {
                            val luma = Luma.fromLarge(bmp, trackScale)
                            val m = tr.track(luma)
                            if (m.tracked) {
                                lastX = m.x
                                lastY = m.y
                                // Learn where the plate sits relative to the joint only while the
                                // plate is matched confidently and the joint is seen.
                                if (proxyJoint != null && sample != null && m.score >= BarTracker.LEARN) {
                                    for (s in BodySide.entries) {
                                        if (sample.confidence(proxyJoint, s) < PoseMath.MIN_CONFIDENCE) continue
                                        val p = sample.point(proxyJoint, s)
                                        proxy.learn(s, p.x * trackW, p.y * trackH, m.x, m.y)
                                    }
                                }
                                observations += BarObservation(m.x, m.y, true)
                            } else {
                                val guess = if (tr.missCount >= 3 && proxyJoint != null && sample != null) {
                                    BodySide.entries
                                        .filter { sample.confidence(proxyJoint, it) >= PoseMath.MIN_CONFIDENCE }
                                        .mapNotNull { s ->
                                            val p = sample.point(proxyJoint, s)
                                            proxy.predict(s, p.x * trackW, p.y * trackH)
                                        }
                                        .minByOrNull { hypot((it.first - lastX).toDouble(), (it.second - lastY).toDouble()) }
                                        ?.takeIf { hypot((it.first - lastX).toDouble(), (it.second - lastY).toDouble()) <= MAX_RECOVER_JUMP_RADII * trackRadius }
                                } else null
                                if (guess != null) {
                                    tr.recenter(guess.first, guess.second)
                                    observations += BarObservation(guess.first, guess.second, false)
                                } else {
                                    observations += BarObservation(m.x, m.y, false)
                                }
                            }
                        }
                    }
                    bmp.recycle()
                    i++
                }
                onProgress(AnalysisProgress(0.05f + 0.9f * i / n, "$message · ${i * 100 / n}%"))
            }
        } finally {
            runCatching { mmr.release() }
            pose?.close()
        }

        onProgress(AnalysisProgress(0.97f, "Measuring reps"))
        val analysis = FormAssembly.assemble(
            lift = lift,
            fps = fps,
            durationMs = durationMs,
            frameTimes = frameTimes,
            bar = observations?.let { BarTrack(it, trackW, trackH, mPerPx) },
            pose = poseSamples?.takeIf { pose != null },
            aspect = frameAspect,
            warnings = warnings
        )
        onProgress(AnalysisProgress(1f, "Done"))
        return analysis
    }

    /** Presentation times of the video track, sorted (B-frames are stored in decode order). */
    private fun frameTimesUs(context: Context, uri: Uri): List<Long> {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(context, uri, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return emptyList()
            ex.selectTrack(track)
            val out = ArrayList<Long>()
            while (true) {
                val t = ex.sampleTime
                if (t < 0) break
                out += t
                if (!ex.advance()) break
            }
            out.sort()
            return out
        } finally {
            runCatching { ex.release() }
        }
    }
}
