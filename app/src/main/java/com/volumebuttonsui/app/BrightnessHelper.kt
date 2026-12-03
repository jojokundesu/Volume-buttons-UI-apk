package com.volumebuttonsui.app

import android.content.Context
import android.provider.Settings
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * OEM-safe brightness access. Realme/OPPO/Qualcomm panels often expose a
 * range far wider than 0..255, so the real min/max are read from the
 * platform resources at runtime instead of being hardcoded.
 */
class BrightnessHelper(private val context: Context) {

    private val resolver = context.contentResolver
    private val minValue: Int
    private val maxValue: Int

    init {
        var lo = -1
        var hi = -1
        try {
            val system = android.content.res.Resources.getSystem()
            val maxId = system.getIdentifier(
                "config_screenBrightnessSettingMaximum", "integer", "android"
            )
            val minId = system.getIdentifier(
                "config_screenBrightnessSettingMinimum", "integer", "android"
            )
            if (maxId != 0) hi = system.getInteger(maxId)
            if (minId != 0) lo = system.getInteger(minId)
        } catch (_: Exception) {
            // Fall through to the safe defaults below.
        }

        if (hi <= 0) {
            val current = try {
                Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS)
            } catch (_: Exception) {
                255
            }
            hi = when {
                current > 2047 -> 4095
                current > 255 -> 2047
                else -> 255
            }
        }
        if (lo < 0 || lo >= hi) lo = 1
        minValue = lo
        maxValue = hi
    }

    fun canWrite(): Boolean = Settings.System.canWrite(context)

    fun isAuto(): Boolean = try {
        Settings.System.getInt(
            resolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE
        ) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
    } catch (_: Exception) {
        false
    }

    fun setAuto(enabled: Boolean) {
        if (!canWrite()) return
        try {
            Settings.System.putInt(
                resolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                if (enabled) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
        } catch (_: Exception) {
            // Ignore: some OEM builds restrict this write.
        }
    }

    /** Reads the current system brightness as a perceptual 0..1 value. */
    fun readNormalized(): Float {
        val raw = try {
            Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (_: Exception) {
            minValue
        }
        val clamped = raw.coerceIn(minValue, maxValue)
        val linear = (clamped - minValue).toFloat() /
            (maxValue - minValue).toFloat().coerceAtLeast(1f)
        return linear.pow(1f / GAMMA).coerceIn(0f, 1f)
    }

    /** Writes a perceptual 0..1 value back to the system brightness. */
    fun writeNormalized(perceptual: Float) {
        if (!canWrite()) return
        val linear = perceptual.coerceIn(0f, 1f).pow(GAMMA)
        val raw = (minValue + linear * (maxValue - minValue))
            .roundToInt()
            .coerceIn(minValue, maxValue)
        try {
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, raw)
        } catch (_: Exception) {
            // Ignore: permission can be revoked at any moment.
        }
    }

    companion object {
        private const val GAMMA = 2.2f
    }
}