package com.ccchanged.videobuffer.recording

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import com.ccchanged.videobuffer.bridge.NativeBridge
import kotlin.math.abs

/**
 * Captures internal system audio using AudioPlaybackCaptureConfiguration (API 29+)
 * and encodes it to AAC using MediaCodec.
 *
 * Encoded AAC packets are pushed to the Rust rolling buffer.
 */
class AudioRecorder(
    private val projection: MediaProjection,
) {
    companion object {
        private const val TAG = "AudioRecorder"
        private const val MIME_TYPE = MediaFormat.MIMETYPE_AUDIO_AAC // "audio/mp4a-latm"
        const val SAMPLE_RATE = 44100
        const val CHANNEL_COUNT = 2
        private const val BITRATE = 128_000
        private const val BYTES_PER_FRAME = CHANNEL_COUNT * 2 // 16-bit PCM stereo = 4 bytes/frame
        private const val AAC_FRAME_SAMPLES = 1024
        // Read exactly one AAC frame (1024 stereo samples = 4096 bytes = ~23.22 ms) per read
        // to minimize blocking latency and avoid cross-chunk remainder jitter in C2SoftAacEnc.
        private const val READ_CHUNK_BYTES = AAC_FRAME_SAMPLES * BYTES_PER_FRAME
        private const val INPUT_POLL_TIMEOUT_MS = 50L
        private const val INPUT_POLL_MAX_ATTEMPTS = 4
        private const val DISCONTINUITY_SNAP_US = 100_000L
    }

    private var audioRecord: AudioRecord? = null
    private var encoder: MediaCodec? = null
    private var recordThread: Thread? = null
    private var callbackThread: HandlerThread? = null
    @Volatile private var isRecording = false
    @Volatile private var isStopping = false
    @Volatile private var isPaused = false
    private val pushLock = Any()
    private var cachedCsd0: ByteArray? = null

    // Free input buffer indices handed to us by the encoder's async callback.
    private val inputBufferQueue = java.util.concurrent.LinkedBlockingQueue<Int>()

    var onError: ((Exception) -> Unit)? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (isRecording) return
        isStopping = false
        inputBufferQueue.clear()
        synchronized(pushLock) {
            isPaused = false
            cachedCsd0 = null
        }
        Log.i(TAG, "Starting AudioRecorder...")

        try {
            // 1. Configure internal playback capture
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val audioFormat = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val minBufferSize = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            // Keep a generous internal ring buffer (~185+ ms) decoupled from the small
            // 4096-byte (~23.2 ms) read chunks so GC or UI switches do not cause overruns.
            val ringBufferSize = (minBufferSize * 4).coerceAtLeast(READ_CHUNK_BYTES * 8)

            val record = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(ringBufferSize)
                .build()

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord failed to initialize")
                record.release()
                return
            }

            // 2. Configure AAC MediaCodec Encoder
            val mediaFormat = MediaFormat.createAudioFormat(MIME_TYPE, SAMPLE_RATE, CHANNEL_COUNT).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, READ_CHUNK_BYTES.coerceAtLeast(8192))
            }

            val codec = MediaCodec.createEncoderByType(MIME_TYPE)

            callbackThread = HandlerThread("AudioEncoderCallback").also { it.start() }
            val handler = Handler(callbackThread!!.looper)

            codec.setCallback(object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                    inputBufferQueue.offer(index)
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
                            val data = ByteArray(info.size)
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            buffer.get(data)

                            synchronized(pushLock) {
                                if (!isStopping && !isPaused) {
                                    NativeBridge.nativePushAudioFrame(
                                        data,
                                        info.presentationTimeUs,
                                        info.flags
                                    )
                                }
                            }
                        }
                        codec.releaseOutputBuffer(index, false)
                    } catch (e: Exception) {
                        Log.e(TAG, "Error processing audio output buffer", e)
                    }
                }

                override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                    if (isStopping) return
                    Log.e(TAG, "Audio MediaCodec error", e)
                    onError?.invoke(e)
                }

                override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                    if (isStopping) return
                    Log.i(TAG, "Audio output format changed: $format")
                    val csd0 = format.getByteBuffer("csd-0")?.let { buf ->
                        ByteArray(buf.remaining()).also { buf.duplicate().get(it) }
                    }
                    if (csd0 != null) {
                        synchronized(pushLock) {
                            if (isStopping) return@synchronized
                            cachedCsd0 = csd0
                            ReplayExporter.setAudioCodecConfig(csd0)
                            if (!isPaused) {
                                NativeBridge.nativePushAudioFrame(csd0, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
                            }
                        }
                    }
                }
            }, handler)

            codec.configure(mediaFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()

            record.startRecording()
            audioRecord = record
            encoder = codec
            isRecording = true

            // Reading PCM data in AAC-frame-aligned chunks and queueing into MediaCodec
            recordThread = Thread({
                try {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to set audio thread priority", e)
                }

                val pcmBuffer = ByteArray(READ_CHUNK_BYTES)
                val audioTimestamp = AudioTimestamp()
                var totalFramesRead = 0L
                var anchorPtsUs = -1L
                var lastQueuedPtsUs = -1L
                var loggedTimestampMode = false

                while (isRecording && !isStopping) {
                    val readBytes = record.read(pcmBuffer, 0, pcmBuffer.size)
                    if (readBytes <= 0) {
                        if (readBytes < 0 && isRecording && !isStopping) {
                            Log.w(TAG, "AudioRecord.read returned error: $readBytes")
                        }
                        continue
                    }

                    val readFrames = (readBytes / BYTES_PER_FRAME).toLong()
                    if (readFrames <= 0L) continue

                    val chunkStartFrame = totalFramesRead
                    totalFramesRead += readFrames

                    // Estimate chunk start time on CLOCK_MONOTONIC (same timebase as SurfaceFlinger).
                    val nowUs = System.nanoTime() / 1000L
                    val chunkDurationUs = (readFrames * 1_000_000L) / SAMPLE_RATE
                    val wallStartUs = nowUs - chunkDurationUs
                    var measuredPtsUs = wallStartUs
                    var usedHwTimestamp = false

                    val tsStatus = record.getTimestamp(audioTimestamp, AudioTimestamp.TIMEBASE_MONOTONIC)
                    if (tsStatus == AudioRecord.SUCCESS && audioTimestamp.nanoTime > 0L) {
                        val frameDelta = chunkStartFrame - audioTimestamp.framePosition
                        if (abs(frameDelta) <= SAMPLE_RATE * 10L) {
                            val hwPtsUs = (audioTimestamp.nanoTime / 1000L) +
                                (frameDelta * 1_000_000L) / SAMPLE_RATE
                            val offsetUs = hwPtsUs - wallStartUs
                            if (offsetUs in -500_000L..100_000L) {
                                measuredPtsUs = hwPtsUs
                                usedHwTimestamp = true
                            }
                        }
                    }

                    if (!loggedTimestampMode && (usedHwTimestamp || chunkStartFrame >= AAC_FRAME_SAMPLES * 4L)) {
                        loggedTimestampMode = true
                        val offsetMs = (measuredPtsUs - wallStartUs) / 1000L
                        Log.i(
                            TAG,
                            "Audio timestamp mode: ${if (usedHwTimestamp) "AudioRecord.getTimestamp" else "monotonic-wall"} (offset vs wallStart=${offsetMs}ms, ringBuffer=${ringBufferSize}B, chunk=${READ_CHUNK_BYTES}B)"
                        )
                    }

                    // Anchor a smooth sample-driven clock to CLOCK_MONOTONIC so audio stays
                    // jitter-free yet locked to video over long rolling-buffer sessions.
                    if (anchorPtsUs < 0L) {
                        anchorPtsUs = measuredPtsUs
                    } else {
                        val samplePtsUs = anchorPtsUs + (chunkStartFrame * 1_000_000L) / SAMPLE_RATE
                        val driftUs = measuredPtsUs - samplePtsUs
                        if (driftUs > DISCONTINUITY_SNAP_US) {
                            anchorPtsUs += driftUs
                        } else {
                            val maxStep = (chunkDurationUs / 4L).coerceAtLeast(1L)
                            anchorPtsUs += (driftUs / 16L).coerceIn(-maxStep, maxStep)
                        }
                    }

                    var presentationTimeUs = anchorPtsUs + (chunkStartFrame * 1_000_000L) / SAMPLE_RATE
                    if (lastQueuedPtsUs >= 0L && presentationTimeUs <= lastQueuedPtsUs) {
                        presentationTimeUs = lastQueuedPtsUs + 1L
                    }

                    try {
                        var inputIndex: Int? = null
                        var attempts = 0
                        while (isRecording && !isStopping && attempts < INPUT_POLL_MAX_ATTEMPTS) {
                            inputIndex = inputBufferQueue.poll(
                                INPUT_POLL_TIMEOUT_MS,
                                java.util.concurrent.TimeUnit.MILLISECONDS
                            )
                            if (inputIndex != null) break
                            attempts++
                        }

                        if (inputIndex == null) {
                            if (isRecording && !isStopping) {
                                Log.w(TAG, "Dropped audio chunk ($readBytes bytes): encoder input queue full")
                            }
                            continue
                        }

                        if (inputIndex >= 0) {
                            val inputBuffer = codec.getInputBuffer(inputIndex)
                            if (inputBuffer != null && inputBuffer.capacity() >= readBytes) {
                                inputBuffer.clear()
                                inputBuffer.put(pcmBuffer, 0, readBytes)
                                codec.queueInputBuffer(inputIndex, 0, readBytes, presentationTimeUs, 0)
                                lastQueuedPtsUs = presentationTimeUs
                            } else {
                                codec.queueInputBuffer(inputIndex, 0, 0, presentationTimeUs, 0)
                            }
                        }
                    } catch (_: InterruptedException) {
                        if (!isRecording || isStopping) break
                    } catch (e: Exception) {
                        if (isRecording && !isStopping) {
                            Log.e(TAG, "Error queueing audio input buffer", e)
                        }
                    }
                }
            }, "AudioRecordThread").also { it.start() }

            Log.i(TAG, "AudioRecorder started successfully")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start AudioRecorder", e)
            cleanup()
            onError?.invoke(e)
        }
    }

    fun stop() {
        if (!isRecording) return
        Log.i(TAG, "Stopping AudioRecorder...")
        isStopping = true
        isRecording = false
        cleanup()
    }

    /** Pause or resume pushing encoded audio frames into the Rust rolling buffer. */
    fun setPaused(paused: Boolean) {
        synchronized(pushLock) {
            isPaused = paused
        }
    }

    /** Re-apply cached AAC codec specific data (csd-0) after a buffer reset. */
    fun resyncCodecConfig() {
        val csd0 = synchronized(pushLock) { cachedCsd0?.copyOf() } ?: return
        ReplayExporter.setAudioCodecConfig(csd0)
        NativeBridge.nativePushAudioFrame(csd0, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
    }

    fun isActive(): Boolean = isRecording

    private fun cleanup() {
        synchronized(pushLock) {
            isStopping = true
            isPaused = false
            cachedCsd0 = null
        }
        isRecording = false
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing AudioRecord", e)
        }
        audioRecord = null

        try {
            recordThread?.interrupt()
            recordThread?.join(500)
        } catch (_: Exception) {}
        recordThread = null

        try {
            encoder?.stop()
            encoder?.release()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing audio encoder", e)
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
}
