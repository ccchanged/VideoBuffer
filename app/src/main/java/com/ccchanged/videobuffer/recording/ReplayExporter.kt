package com.ccchanged.videobuffer.recording

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.ccchanged.videobuffer.bridge.NativeBridge
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exports the current buffer snapshot to an MP4 file using MediaMuxer.
 *
 * Reads video and audio frames from the Rust export snapshot and muxes them into
 * a synchronized file saved to the device's Movies directory.
 */
object ReplayExporter {
    private const val TAG = "ReplayExporter"
    private const val MIME_TYPE = MediaFormat.MIMETYPE_VIDEO_AVC

    // Lock protecting atomic capture of live codec config headers alongside nativeBeginExport()
    // vs. buffer reset on orientation changes. Never held during file/muxer I/O.
    private val snapshotLock = Any()

    // H.264 header from the encoder's output format (set by ScreenRecorder).
    @Volatile private var sps: ByteArray? = null
    @Volatile private var pps: ByteArray? = null

    // AAC header from the audio encoder's output format (set by AudioRecorder).
    @Volatile private var audioCsd0: ByteArray? = null

    /** Called by ScreenRecorder when the encoder reports its SPS (csd-0) and PPS (csd-1). */
    fun setCodecConfig(sps: ByteArray?, pps: ByteArray?) {
        this.sps = sps
        this.pps = pps
    }

    /** Called by AudioRecorder when the audio encoder reports its ASC (csd-0). */
    fun setAudioCodecConfig(csd0: ByteArray?) {
        this.audioCsd0 = csd0
    }

    /** Clear cached live codec configs before restarting the capture pipeline. */
    fun clearCodecConfig() {
        this.sps = null
        this.pps = null
        this.audioCsd0 = null
    }

    /** Execute buffer lifecycle reset atomically with export snapshot initialization. */
    fun <T> withSnapshotLock(block: () -> T): T = synchronized(snapshotLock) { block() }

    /**
     * Export the replay buffer to an MP4 file.
     *
     * This should be called on a background thread. It blocks until the export
     * is complete.
     *
     * @param context Application context for accessing MediaStore.
     * @param durationSec How many seconds of replay to export.
     * @param width Video width.
     * @param height Video height.
     * @return The file path of the exported MP4, or null on failure.
     */
    fun export(
        context: Context,
        durationSec: Int,
        width: Int,
        height: Int,
    ): String? {
        val frameCount: Int
        val audioFrameCount: Int
        val spsBytes: ByteArray?
        val ppsBytes: ByteArray?
        val bufferedVideoConfig: ByteArray?
        val resolvedAudioCsd0: ByteArray?

        synchronized(snapshotLock) {
            frameCount = NativeBridge.nativeBeginExport(durationSec)
            if (frameCount <= 0) {
                Log.w(TAG, "No video frames to export")
                return null
            }

            audioFrameCount = NativeBridge.nativeGetExportAudioFrameCount()
            spsBytes = sps?.copyOf()
            ppsBytes = pps?.copyOf()
            bufferedVideoConfig = if (spsBytes == null || ppsBytes == null) {
                NativeBridge.nativeGetExportCodecConfig()
            } else {
                null
            }
            resolvedAudioCsd0 = if (audioFrameCount > 0) {
                audioCsd0?.copyOf() ?: NativeBridge.nativeGetExportAudioCodecConfig()
            } else {
                null
            }
        }

        Log.i(TAG, "Exporting $frameCount video frames, $audioFrameCount audio frames (${width}x${height})")

        // Create a temporary file first, then copy to MediaStore on success.
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "Replay_$timestamp.mp4"
        val tempFile = File(context.cacheDir, fileName)

        var muxer: MediaMuxer? = null
        var videoTrack = -1
        var audioTrack = -1
        var success = false

        try {
            muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            // 1. Set up video track: SPS as csd-0 and PPS as csd-1.
            val format = MediaFormat.createVideoFormat(MIME_TYPE, width, height)
            if (spsBytes != null && ppsBytes != null) {
                format.setByteBuffer("csd-0", ByteBuffer.wrap(spsBytes))
                format.setByteBuffer("csd-1", ByteBuffer.wrap(ppsBytes))
            } else {
                Log.w(TAG, "No SPS/PPS from encoder format, using buffered codec config")
                if (bufferedVideoConfig != null) {
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(bufferedVideoConfig))
                }
            }
            videoTrack = muxer.addTrack(format)

            // 2. Set up audio track if audio frames are present.
            if (audioFrameCount > 0) {
                val audioFormat = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC,
                    AudioRecorder.SAMPLE_RATE,
                    AudioRecorder.CHANNEL_COUNT,
                )
                if (resolvedAudioCsd0 != null) {
                    audioFormat.setByteBuffer("csd-0", ByteBuffer.wrap(resolvedAudioCsd0))
                }
                audioTrack = muxer.addTrack(audioFormat)
                Log.i(TAG, "Added audio track to muxer")
            }

            muxer.start()

            val bufferInfo = MediaCodec.BufferInfo()

            // 3. Write video and audio frames interleaved, in order of presentation time.
            val videoInfo = LongArray(2) // [presentationTimeUs, flags] of the pending video frame
            val audioInfo = LongArray(2) // [presentationTimeUs, flags] of the pending audio frame
            var videoIndex = 0
            var audioIndex = 0

            // Loads the next video sample (skipping codec config), or null when finished.
            fun loadVideo(): ByteArray? {
                while (videoIndex < frameCount) {
                    val i = videoIndex++
                    val data = NativeBridge.nativeGetExportFrame(i, videoInfo)
                    if (data == null) {
                        Log.w(TAG, "Null video frame at index $i, stopping video write")
                        videoIndex = frameCount
                        return null
                    }
                    if (videoInfo[1].toInt() and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        continue
                    }
                    return data
                }
                return null
            }

            // Loads the next audio sample (skipping codec config), or null when finished.
            fun loadAudio(): ByteArray? {
                if (audioTrack < 0) return null
                while (audioIndex < audioFrameCount) {
                    val i = audioIndex++
                    val data = NativeBridge.nativeGetExportAudioFrame(i, audioInfo)
                    if (data == null) {
                        Log.w(TAG, "Null audio frame at index $i, stopping audio write")
                        audioIndex = audioFrameCount
                        return null
                    }
                    if (audioInfo[1].toInt() and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        continue
                    }
                    return data
                }
                return null
            }

            var videoData = loadVideo()
            var audioData = loadAudio()
            var writtenVideoFrames = 0
            var writtenAudioFrames = 0
            var firstVideoPtsUs = -1L
            var lastVideoPtsUs = -1L
            var firstAudioPtsUs = -1L
            var lastAudioPtsUs = -1L

            while (videoData != null || audioData != null) {
                // Write whichever pending sample comes first in time.
                val writeVideo = audioData == null ||
                    (videoData != null && videoInfo[0] <= audioInfo[0])

                if (writeVideo) {
                    val data = videoData!!
                    val ptsUs = videoInfo[0]
                    if (firstVideoPtsUs < 0L) firstVideoPtsUs = ptsUs
                    lastVideoPtsUs = ptsUs
                    writtenVideoFrames++
                    bufferInfo.set(0, data.size, ptsUs, videoInfo[1].toInt())
                    muxer.writeSampleData(videoTrack, ByteBuffer.wrap(data), bufferInfo)
                    videoData = loadVideo()
                } else {
                    val data = audioData!!
                    val ptsUs = audioInfo[0]
                    if (firstAudioPtsUs < 0L) firstAudioPtsUs = ptsUs
                    lastAudioPtsUs = ptsUs
                    writtenAudioFrames++
                    bufferInfo.set(0, data.size, ptsUs, audioInfo[1].toInt())
                    muxer.writeSampleData(audioTrack, ByteBuffer.wrap(data), bufferInfo)
                    audioData = loadAudio()
                }
            }

            // Finalize the file.
            muxer.stop()
            muxer.release()
            muxer = null

            success = true
            Log.i(
                TAG,
                "Export complete: $fileName (audio included: ${audioTrack >= 0}, video=$writtenVideoFrames [${firstVideoPtsUs}..${lastVideoPtsUs}us], audio=$writtenAudioFrames [${firstAudioPtsUs}..${lastAudioPtsUs}us])"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Export failed", e)
        } finally {
            try {
                muxer?.release()
            } catch (e: Exception) {
                Log.w(TAG, "Error releasing muxer", e)
            }
            NativeBridge.nativeEndExport()
        }

        if (!success) {
            tempFile.delete()
            return null
        }

        // Move to MediaStore (Movies directory).
        return saveToMediaStore(context, tempFile, fileName)
    }

    private fun saveToMediaStore(context: Context, tempFile: File, fileName: String): String? {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH,
                Environment.DIRECTORY_MOVIES + "/InstantReplay")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)

        if (uri == null) {
            Log.e(TAG, "Failed to create MediaStore entry")
            tempFile.delete()
            return null
        }

        try {
            resolver.openOutputStream(uri)?.use { output ->
                tempFile.inputStream().use { input ->
                    input.copyTo(output)
                }
            }
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to write to MediaStore", e)
            resolver.delete(uri, null, null)
            tempFile.delete()
            return null
        }

        tempFile.delete()
        val path = "${Environment.DIRECTORY_MOVIES}/InstantReplay/$fileName"
        Log.i(TAG, "Saved to: $path")
        return path
    }
}
