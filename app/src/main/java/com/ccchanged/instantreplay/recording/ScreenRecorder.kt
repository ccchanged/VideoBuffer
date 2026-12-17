package com.ccchanged.instantreplay.recording

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import com.ccchanged.instantreplay.bridge.NativeBridge

/**
 * Manages the screen capture pipeline:
 * MediaProjection → VirtualDisplay → MediaCodec (H.264 encoder) → Rust buffer.
 *
 * This class only handles Android framework APIs. All buffer logic lives in Rust.
 */
class ScreenRecorder(
    private val projection: MediaProjection,
    private var width: Int,
    private var height: Int,
    private var densityDpi: Int,
    private val fps: Int,
    private val bitrate: Int,
) {
    companion object {
        private const val TAG = "ScreenRecorder"
        private const val MIME_TYPE = MediaFormat.MIMETYPE_VIDEO_AVC // H.264
        private const val KEYFRAME_INTERVAL_SEC = 2
    }

    private var encoder: MediaCodec? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var callbackThread: HandlerThread? = null
    @Volatile private var isRecording = false
    @Volatile private var isStopping = false

    /** Listener for recording state changes. */
    var onError: ((Exception) -> Unit)? = null
    var onStopped: (() -> Unit)? = null

    /**
     * Start recording the screen.
     *
     * Sets up the encoder, creates a VirtualDisplay that feeds into the encoder's
     * input Surface, and begins pushing encoded frames to the Rust rolling buffer.
     */
    fun start() {
        if (isRecording) return
        isStopping = false
        Log.i(TAG, "Starting recording: ${width}x${height} @ ${fps}fps, ${bitrate}bps")

        try {
            startEncoderPipeline(createVirtualDisplay = true)
            Log.i(TAG, "Recording started")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording", e)
            cleanup()
            onError?.invoke(e)
        }
    }

    /**
     * Reconfigure encoder dimensions while keeping the existing VirtualDisplay alive.
     *
     * On Android 14+, MediaProjection throws SecurityException if createVirtualDisplay()
     * is called more than once on the same projection token. Instead, we detach the old
     * surface, swap and restart MediaCodec, then resize() and re-attach the new surface.
     */
    fun reconfigure(
        newWidth: Int,
        newHeight: Int,
        newDensityDpi: Int,
        onEncoderStopped: () -> Unit,
    ): Boolean {
        if (virtualDisplay == null) return false
        Log.i(TAG, "Reconfiguring recording: ${width}x${height} -> ${newWidth}x${newHeight} (dpi=$newDensityDpi)")

        isStopping = true
        isRecording = false
        try {
            virtualDisplay?.setSurface(null)
        } catch (e: Exception) {
            Log.w(TAG, "Error detaching VirtualDisplay surface", e)
        }

        releaseEncoder()
        onEncoderStopped()

        width = newWidth
        height = newHeight
        densityDpi = newDensityDpi
        isStopping = false

        return try {
            startEncoderPipeline(createVirtualDisplay = false)
            Log.i(TAG, "Recording reconfigured: ${width}x${height} @ ${fps}fps")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to reconfigure recording", e)
            cleanup()
            false
        }
    }

    private fun startEncoderPipeline(createVirtualDisplay: Boolean) {
        val format = MediaFormat.createVideoFormat(MIME_TYPE, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, KEYFRAME_INTERVAL_SEC)
        }

        val codec = MediaCodec.createEncoderByType(MIME_TYPE)

        // Set up the async callback on a dedicated thread.
        callbackThread = HandlerThread("EncoderCallback").also { it.start() }
        val handler = Handler(callbackThread!!.looper)

        codec.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                // Not used — Surface provides input directly.
            }

            override fun onOutputBufferAvailable(
                codec: MediaCodec,
                index: Int,
                info: MediaCodec.BufferInfo,
            ) {
                if (isStopping) return
                try {
                    val buffer = codec.getOutputBuffer(index) ?: return
                    if (info.size > 0) {
                        // Copy the encoded data from the ByteBuffer.
                        val data = ByteArray(info.size)
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        buffer.get(data)

                        // Push to Rust rolling buffer.
                        NativeBridge.nativePushFrame(
                            data,
                            info.presentationTimeUs,
                            info.flags
                        )
                    }
                    codec.releaseOutputBuffer(index, false)
                } catch (e: Exception) {
                    Log.e(TAG, "Error processing output buffer", e)
                }
            }

            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                if (isStopping) return
                Log.e(TAG, "MediaCodec error", e)
                onError?.invoke(e)
            }

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                if (isStopping) return
                Log.i(TAG, "Output format changed: $format")
                // The encoder reports the H.264 header as two separate pieces:
                // csd-0 = SPS, csd-1 = PPS. The MP4 muxer needs exactly these.
                val sps = format.getByteBuffer("csd-0")?.let { buf ->
                    ByteArray(buf.remaining()).also { buf.duplicate().get(it) }
                }
                val pps = format.getByteBuffer("csd-1")?.let { buf ->
                    ByteArray(buf.remaining()).also { buf.duplicate().get(it) }
                }
                ReplayExporter.setCodecConfig(sps, pps)
                Log.i(TAG, "Saved codec config: sps=${sps?.size ?: 0} bytes, pps=${pps?.size ?: 0} bytes")
            }
        }, handler)

        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)

        // Get the input Surface BEFORE attaching it to the VirtualDisplay.
        val inputSurface = codec.createInputSurface()

        if (createVirtualDisplay) {
            virtualDisplay = projection.createVirtualDisplay(
                "InstantReplay",
                width,
                height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                inputSurface,
                null,
                null
            )
        } else {
            val vd = checkNotNull(virtualDisplay) { "VirtualDisplay not initialized" }
            vd.resize(width, height, densityDpi)
            vd.setSurface(inputSurface)
        }

        codec.start()
        encoder = codec
        isRecording = true
    }

    /** Stop recording and release all resources. */
    fun stop() {
        if (!isRecording) return
        Log.i(TAG, "Stopping recording")
        isStopping = true
        isRecording = false
        cleanup()
        onStopped?.invoke()
    }

    /** Whether the recorder is currently active. */
    fun isActive(): Boolean = isRecording

    private fun releaseEncoder() {
        try {
            encoder?.stop()
            encoder?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing MediaCodec", e)
        }
        encoder = null

        val cbThread = callbackThread
        callbackThread = null
        cbThread?.quitSafely()
        if (cbThread != null && Thread.currentThread() !== cbThread) {
            try {
                cbThread.join(500)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun cleanup() {
        isStopping = true
        isRecording = false
        try {
            virtualDisplay?.setSurface(null)
        } catch (_: Exception) {}
        try {
            virtualDisplay?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing VirtualDisplay", e)
        }
        virtualDisplay = null

        releaseEncoder()
    }
}
