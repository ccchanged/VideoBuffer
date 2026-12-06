package com.ccchanged.instantreplay.recording

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import kotlin.math.roundToInt

/**
 * Target short-edge quality presets that adapt dynamically to the device's
 * native aspect ratio and current orientation.
 */
enum class ResolutionPreset(
    val label: String,
    val shortEdgePx: Int,
) {
    P144("144p", 144),
    P240("240p", 240),
    P360("360p", 360),
    P480("480p", 480),
    P720("720p", 720),
    P1080("1080p", 1080);

    companion object {
        val DEFAULT = P720

        fun fromShortEdge(shortEdgePx: Int): ResolutionPreset =
            entries.firstOrNull { it.shortEdgePx == shortEdgePx } ?: DEFAULT

        fun fromLegacyWidthIndex(legacyIdx: Int): ResolutionPreset = when (legacyIdx) {
            0 -> P360
            1 -> P720
            2 -> P1080
            else -> DEFAULT
        }
    }
}

data class CaptureProfile(
    val nativeWidth: Int,
    val nativeHeight: Int,
    val densityDpi: Int,
    val rotation: Int,
)

data class EncoderSize(
    val width: Int,
    val height: Int,
)

/**
 * Computes runtime display dimensions and encoder-aligned recording sizes
 * preserving the device's native capture aspect ratio across orientations.
 */
object DisplayResolution {
    private const val TAG = "DisplayResolution"
    private const val MIME_TYPE = MediaFormat.MIMETYPE_VIDEO_AVC

    private data class VideoCaps(
        val widthAlignment: Int,
        val heightAlignment: Int,
        val minWidth: Int,
        val maxWidth: Int,
        val minHeight: Int,
        val maxHeight: Int,
        val rawCapabilities: MediaCodecInfo.VideoCapabilities?,
    )

    @Volatile
    private var cachedVideoCaps: VideoCaps? = null

    /**
     * Detect the device's real physical capture dimensions in the current orientation.
     */
    fun getCaptureProfile(context: Context): CaptureProfile {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        display?.getRealMetrics(metrics)

        var width = metrics.widthPixels
        var height = metrics.heightPixels
        val densityDpi = if (metrics.densityDpi > 0) {
            metrics.densityDpi
        } else {
            context.resources.displayMetrics.densityDpi
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
            val bounds = wm.maximumWindowMetrics.bounds
            if (bounds.width() > 0 && bounds.height() > 0) {
                width = bounds.width()
                height = bounds.height()
            }
        }

        if (width <= 0 || height <= 0) {
            val fallback = context.resources.displayMetrics
            width = fallback.widthPixels.coerceAtLeast(2)
            height = fallback.heightPixels.coerceAtLeast(2)
        }

        val rotation = display?.rotation ?: Surface.ROTATION_0
        return CaptureProfile(
            nativeWidth = width,
            nativeHeight = height,
            densityDpi = densityDpi.coerceAtLeast(DisplayMetrics.DENSITY_DEFAULT),
            rotation = rotation,
        )
    }

    /**
     * Resolve encoder dimensions for the current display and preset, accounting
     * for orientation, no upscaling, and H.264 encoder alignment constraints.
     */
    fun resolveEncoderSize(
        context: Context,
        preset: ResolutionPreset,
        profile: CaptureProfile = getCaptureProfile(context),
    ): EncoderSize {
        val caps = queryVideoCapabilities()
        return calculateEncoderSize(
            preset = preset,
            nativeWidth = profile.nativeWidth,
            nativeHeight = profile.nativeHeight,
            widthAlignment = caps.widthAlignment,
            heightAlignment = caps.heightAlignment,
            minWidth = caps.minWidth,
            maxWidth = caps.maxWidth,
            minHeight = caps.minHeight,
            maxHeight = caps.maxHeight,
            sizeSupportedCheck = caps.rawCapabilities?.let { vc ->
                { w, h ->
                    try {
                        vc.isSizeSupported(w, h)
                    } catch (_: Exception) {
                        false
                    }
                }
            },
        )
    }

    /**
     * Pure resolution calculation: scales the selected short-edge [preset] to match
     * [nativeWidth] x [nativeHeight] aspect ratio without upscaling, then aligns both
     * axes to encoder-compatible multiples.
     */
    fun calculateEncoderSize(
        preset: ResolutionPreset,
        nativeWidth: Int,
        nativeHeight: Int,
        widthAlignment: Int = 2,
        heightAlignment: Int = 2,
        minWidth: Int = 2,
        maxWidth: Int = Int.MAX_VALUE,
        minHeight: Int = 2,
        maxHeight: Int = Int.MAX_VALUE,
        sizeSupportedCheck: ((Int, Int) -> Boolean)? = null,
    ): EncoderSize {
        val safeNativeW = nativeWidth.coerceAtLeast(2)
        val safeNativeH = nativeHeight.coerceAtLeast(2)
        val isLandscape = safeNativeW >= safeNativeH

        val nativeShort = minOf(safeNativeW, safeNativeH)
        val nativeLong = maxOf(safeNativeW, safeNativeH)

        // Never upscale beyond native short edge.
        val targetShort = minOf(preset.shortEdgePx, nativeShort).toDouble()
        val exactLong = (targetShort * nativeLong.toDouble()) / nativeShort.toDouble()

        val exactW = if (isLandscape) exactLong else targetShort
        val exactH = if (isLandscape) targetShort else exactLong

        // YUV420 hardware encoders always require at least even (multiple of 2) dimensions.
        val effWAlign = normalizeEvenAlignment(widthAlignment)
        val effHAlign = normalizeEvenAlignment(heightAlignment)

        var w = alignDimension(
            exactValue = exactW,
            alignment = effWAlign,
            minDim = minWidth,
            maxDim = maxWidth,
            nativeCap = safeNativeW,
        )
        var h = alignDimension(
            exactValue = exactH,
            alignment = effHAlign,
            minDim = minHeight,
            maxDim = maxHeight,
            nativeCap = safeNativeH,
        )

        // If the hardware encoder rejects this exact size (e.g., max pixel rate or portrait constraint),
        // scale down proportionally while preserving aspect ratio and alignment.
        if (sizeSupportedCheck != null && !sizeSupportedCheck(w, h)) {
            var scale = 0.95
            while (scale >= 0.25) {
                val candW = alignDimension(
                    exactValue = exactW * scale,
                    alignment = effWAlign,
                    minDim = minWidth,
                    maxDim = maxWidth,
                    nativeCap = safeNativeW,
                )
                val candH = alignDimension(
                    exactValue = exactH * scale,
                    alignment = effHAlign,
                    minDim = minHeight,
                    maxDim = maxHeight,
                    nativeCap = safeNativeH,
                )
                if (sizeSupportedCheck(candW, candH)) {
                    w = candW
                    h = candH
                    break
                }
                scale -= 0.05
            }
        }

        return EncoderSize(width = w, height = h)
    }

    private fun normalizeEvenAlignment(alignment: Int): Int {
        val positive = alignment.coerceAtLeast(2)
        return if (positive % 2 != 0) positive * 2 else positive
    }

    private fun alignDimension(
        exactValue: Double,
        alignment: Int,
        minDim: Int,
        maxDim: Int,
        nativeCap: Int,
    ): Int {
        val alignedCap = ((minOf(maxDim, nativeCap) / alignment) * alignment).coerceAtLeast(2)
        val alignedMin = (((minDim.coerceAtLeast(2) + alignment - 1) / alignment) * alignment)
            .coerceAtMost(alignedCap)
        val rounded = (exactValue / alignment.toDouble()).roundToInt() * alignment
        return rounded.coerceIn(alignedMin, alignedCap)
    }

    private fun queryVideoCapabilities(): VideoCaps {
        cachedVideoCaps?.let { return it }

        val computed = try {
            val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val codecInfo = codecList.codecInfos.firstOrNull { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(MIME_TYPE, ignoreCase = true) }
            }
            val vc = codecInfo?.getCapabilitiesForType(MIME_TYPE)?.videoCapabilities
            if (vc != null) {
                VideoCaps(
                    widthAlignment = normalizeEvenAlignment(vc.widthAlignment),
                    heightAlignment = normalizeEvenAlignment(vc.heightAlignment),
                    minWidth = vc.supportedWidths.lower.coerceAtLeast(2),
                    maxWidth = vc.supportedWidths.upper,
                    minHeight = vc.supportedHeights.lower.coerceAtLeast(2),
                    maxHeight = vc.supportedHeights.upper,
                    rawCapabilities = vc,
                )
            } else {
                defaultVideoCaps()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query AVC VideoCapabilities; using default 2px alignment", e)
            defaultVideoCaps()
        }

        cachedVideoCaps = computed
        return computed
    }

    private fun defaultVideoCaps(): VideoCaps = VideoCaps(
        widthAlignment = 2,
        heightAlignment = 2,
        minWidth = 2,
        maxWidth = Int.MAX_VALUE,
        minHeight = 2,
        maxHeight = Int.MAX_VALUE,
        rawCapabilities = null,
    )
}
