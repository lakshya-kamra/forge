package com.laksh.forge.feature.formcheck

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * A video the person chose or just filmed. Only its Uri is held, and only while the Form check
 * screen is open: no copy, no cache file, no persistable permission (tech.md section 2).
 */
data class VideoRef(
    val uri: Uri,
    /** True when Forge filmed it into the person's gallery, false when picked from it. */
    val recordedHere: Boolean,
    val durationMs: Long,
    /** Upright size: MediaMetadataRetriever frames come back already rotated. */
    val width: Int,
    val height: Int
) {
    val aspect: Float get() = if (height > 0) width.toFloat() / height else 9f / 16f
}

object FormVideo {

    const val ALBUM = "Forge Form"
    val albumLabel: String get() = "Movies/$ALBUM"

    /** Long edge of the calibration frame: enough to tap a plate, small enough to stay cheap. */
    private const val CALIBRATION_EDGE = 1280

    /**
     * Reads duration and upright size. Fails with a readable message for files that aren't
     * videos - the picker can hand over odd containers.
     */
    suspend fun probe(context: Context, uri: Uri, recordedHere: Boolean): VideoRef = withContext(Dispatchers.IO) {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, uri)
            if (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") {
                throw IOException("That file has no video track Forge can read.")
            }
            val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (w <= 0 || h <= 0 || dur <= 0) throw IOException("That video couldn't be read. Try another one.")
            val sideways = rot == 90 || rot == 270
            VideoRef(uri, recordedHere, dur, if (sideways) h else w, if (sideways) w else h)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("That video couldn't be opened. Try another one.", e)
        } finally {
            runCatching { mmr.release() }
        }
    }

    /**
     * The first frame, upright and downscaled, for the "tap the plate" step. The caller owns
     * the bitmap and must recycle it when calibration ends.
     */
    suspend fun firstFrame(context: Context, video: VideoRef): Bitmap = withContext(Dispatchers.IO) {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(context, video.uri)
            val scale = (CALIBRATION_EDGE.toFloat() / maxOf(video.width, video.height)).coerceAtMost(1f)
            val dstW = (video.width * scale).toInt().coerceAtLeast(1)
            val dstH = (video.height * scale).toInt().coerceAtLeast(1)
            // getScaledFrameAtTime (API 27) decodes straight to the small size instead of
            // allocating a full 1080p/4K bitmap first.
            val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                mmr.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, dstW, dstH)
            } else {
                mmr.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { full ->
                    if (full.width == dstW && full.height == dstH) full
                    else Bitmap.createScaledBitmap(full, dstW, dstH, true).also { if (it != full) full.recycle() }
                }
            }
            frame ?: throw IOException("Forge couldn't read the first frame of that video.")
        } finally {
            runCatching { mmr.release() }
        }
    }

    fun displayName(lift: FormLift, now: LocalDateTime = LocalDateTime.now()): String =
        "Forge-${lift.id}-${now.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.mp4"

    /** ContentValues for a recording into Movies/Forge Form (Android 10+: no permission needed). */
    @RequiresApi(Build.VERSION_CODES.Q)
    fun galleryValues(displayName: String): ContentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
        put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$ALBUM")
    }
}
