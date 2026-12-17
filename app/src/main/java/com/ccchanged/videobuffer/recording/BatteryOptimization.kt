package com.ccchanged.videobuffer.recording

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.util.Log

/**
 * Checks Android battery optimization status and launches the system prompt/settings
 * so VideoBuffer can stay alive while buffering in the background.
 */
object BatteryOptimization {
    private const val TAG = "BatteryOptimization"

    /** Returns true if battery optimization is already disabled (unrestricted) for this app. */
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return try {
            pm.isIgnoringBatteryOptimizations(context.packageName)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query battery optimization state", e)
            false
        }
    }

    /**
     * Request the system to exempt VideoBuffer from battery optimization, falling back
     * to the battery optimization list or App Info screen if an OEM blocks the direct dialog.
     */
    @SuppressLint("BatteryLife")
    fun requestDisableBatteryOptimization(context: Context): Boolean {
        val packageUri = Uri.parse("package:${context.packageName}")
        val intents = listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri),
        )

        for (intent in intents) {
            if (tryStartActivity(context, intent)) {
                return true
            }
        }
        return false
    }

    private fun tryStartActivity(context: Context, intent: Intent): Boolean {
        return try {
            if (context !is android.app.Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "Intent not supported: ${intent.action}", e)
            false
        } catch (e: SecurityException) {
            Log.w(TAG, "Intent denied by system: ${intent.action}", e)
            false
        } catch (e: Exception) {
            Log.w(TAG, "Failed to launch ${intent.action}", e)
            false
        }
    }
}
