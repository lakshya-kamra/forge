package com.laksh.forge.domain.formcheck

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * MediaPipe Pose Landmarker (Full model, bundled as an asset) in VIDEO mode: synchronous,
 * one person, every frame in order with its real timestamp so the model's own tracking and
 * smoothing work (tech.md section 1). GPU first; if the GPU delegate can't start, or fails on
 * a frame, it is rebuilt on the CPU and the frame is retried.
 *
 * Frames are processed in memory and never leave the phone. The caller must [close] it (the
 * engine does so in a finally block).
 */
internal class PoseEstimator private constructor(
    private val context: Context,
    private var landmarker: PoseLandmarker,
    gpu: Boolean
) : AutoCloseable {

    var usingGpu: Boolean = gpu
        private set

    private var lastTs = Long.MIN_VALUE
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    /**
     * Pose for one decoded frame at [tMs] (ms from the first analysed frame). [frame] is only
     * read: a downscaled ARGB copy goes to the model and is recycled when the MPImage closes.
     * VIDEO mode needs strictly increasing timestamps, so ties move forward by a millisecond.
     */
    fun detect(frame: Bitmap, tMs: Long): PoseSample {
        val ts = if (tMs <= lastTs) lastTs + 1 else tMs
        lastTs = ts
        val image = BitmapImageBuilder(modelInput(frame)).build()
        try {
            val result = try {
                landmarker.detectForVideo(image, ts)
            } catch (e: RuntimeException) {
                if (!usingGpu) throw e
                runCatching { landmarker.close() }
                landmarker = build(context, Delegate.CPU)
                usingGpu = false
                landmarker.detectForVideo(image, ts)
            }
            val pose = result.landmarks().firstOrNull() ?: return PoseSample.empty(tMs)
            val n = PoseSample.LANDMARKS
            val xs = FloatArray(n)
            val ys = FloatArray(n)
            val vis = FloatArray(n)
            val pres = FloatArray(n)
            for (i in 0 until min(n, pose.size)) {
                val lm = pose[i]
                xs[i] = lm.x()
                ys[i] = lm.y()
                vis[i] = lm.visibility().orElse(0f)
                pres[i] = lm.presence().orElse(0f)
            }
            return PoseSample(tMs, xs, ys, vis, pres)
        } finally {
            image.close()
        }
    }

    /** A fresh ARGB_8888 copy, long edge <= [POSE_EDGE] (tech.md: ~960 px for pose). */
    private fun modelInput(frame: Bitmap): Bitmap {
        val s = min(1f, POSE_EDGE / max(frame.width, frame.height))
        val w = max(1, (frame.width * s).roundToInt())
        val h = max(1, (frame.height * s).roundToInt())
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(frame, null, Rect(0, 0, w, h), paint)
        return out
    }

    override fun close() {
        runCatching { landmarker.close() }
    }

    companion object {
        const val MODEL_ASSET = "pose_landmarker_full.task"
        private const val POSE_EDGE = 960f

        /** Throws if neither delegate can load the model (the engine then measures the bar only). */
        fun create(context: Context): PoseEstimator {
            val app = context.applicationContext
            val gpu = try {
                build(app, Delegate.GPU)
            } catch (e: Exception) {
                null
            }
            return if (gpu != null) PoseEstimator(app, gpu, true) else PoseEstimator(app, build(app, Delegate.CPU), false)
        }

        private fun build(context: Context, delegate: Delegate): PoseLandmarker {
            val base = BaseOptions.builder()
                .setModelAssetPath(MODEL_ASSET)
                .setDelegate(delegate)
                .build()
            val options = PoseLandmarker.PoseLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.VIDEO)
                .setNumPoses(1)
                .setMinPoseDetectionConfidence(0.5f)
                .setMinPosePresenceConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .setOutputSegmentationMasks(false)
                .build()
            return PoseLandmarker.createFromOptions(context, options)
        }
    }
}
