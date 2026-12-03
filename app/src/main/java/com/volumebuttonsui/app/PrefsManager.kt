package com.volumebuttonsui.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color

/**
 * Single source of truth for every user setting.
 * A process-wide singleton so the settings Activity and the accessibility
 * service share the exact same listener list (instant live preview).
 */
class PrefsManager private constructor(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val listeners = mutableListOf<() -> Unit>()

    private val internalListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> notifyChanged() }

    init {
        prefs.registerOnSharedPreferenceChangeListener(internalListener)
    }

    fun addOnChangeListener(listener: () -> Unit) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeOnChangeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyChanged() {
        // Copy to avoid concurrent modification if a listener unregisters itself.
        listeners.toList().forEach { it.invoke() }
    }

    var edgeSide: String
        get() = prefs.getString(KEY_SIDE, "left") ?: "left"
        set(value) {
            prefs.edit().putString(KEY_SIDE, if (value == "right") "right" else "left").apply()
        }

    var lengthDp: Int
        get() = prefs.getInt(KEY_LENGTH, 135)
        set(value) {
            prefs.edit().putInt(KEY_LENGTH, value.coerceIn(48, 300)).apply()
        }

    var thicknessDp: Int
        get() = prefs.getInt(KEY_THICKNESS, 4)
        set(value) {
            prefs.edit().putInt(KEY_THICKNESS, value.coerceIn(2, 12)).apply()
        }

    var positionPct: Int
        get() = prefs.getInt(KEY_POSITION, 55)
        set(value) {
            prefs.edit().putInt(KEY_POSITION, value.coerceIn(10, 90)).apply()
        }

    var opacityPct: Int
        get() = prefs.getInt(KEY_OPACITY, 85)
        set(value) {
            prefs.edit().putInt(KEY_OPACITY, value.coerceIn(15, 100)).apply()
        }

    var colorHex: String
        get() = prefs.getString(KEY_COLOR, DEFAULT_COLOR) ?: DEFAULT_COLOR
        set(value) {
            val safe = if (isValidHex(value)) value.uppercase() else DEFAULT_COLOR
            prefs.edit().putString(KEY_COLOR, safe).apply()
        }

    fun colorInt(): Int = parseColor(colorHex)

    var tapOpen: Boolean
        get() = prefs.getBoolean(KEY_TAP_OPEN, false)
        set(value) = prefs.edit().putBoolean(KEY_TAP_OPEN, value).apply()

    var slideVolume: Boolean
        get() = prefs.getBoolean(KEY_SLIDE_VOLUME, false)
        set(value) = prefs.edit().putBoolean(KEY_SLIDE_VOLUME, value).apply()

    var longPressShot: Boolean
        get() = prefs.getBoolean(KEY_LONG_PRESS_SHOT, false)
        set(value) = prefs.edit().putBoolean(KEY_LONG_PRESS_SHOT, value).apply()

    var haptic: Boolean
        get() = prefs.getBoolean(KEY_HAPTIC, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTIC, value).apply()

    /** Selected ColorOS volume engine: auto / relative / accessibility / system_ui / standard. */
    var volumeMethod: String
        get() = prefs.getString(KEY_VOLUME_METHOD, "auto") ?: "auto"
        set(value) = prefs.edit().putString(KEY_VOLUME_METHOD, value).apply()

    /** Last engine that actually moved STREAM_MUSIC (used to fast-path Auto). */
    var lastWorkingVolumeMethod: String
        get() = prefs.getString(KEY_LAST_VOLUME_METHOD, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LAST_VOLUME_METHOD, value).apply()

    fun reset() {
        prefs.edit().clear().apply()
    }

    companion object {
        const val DEFAULT_COLOR = "#B8298A"

        private const val KEY_SIDE = "edge_side"
        private const val KEY_LENGTH = "length_dp"
        private const val KEY_THICKNESS = "thickness_dp"
        private const val KEY_POSITION = "position_pct"
        private const val KEY_OPACITY = "opacity_pct"
        private const val KEY_COLOR = "color_hex"
        private const val KEY_TAP_OPEN = "gesture_tap"
        private const val KEY_SLIDE_VOLUME = "gesture_slide_volume"
        private const val KEY_LONG_PRESS_SHOT = "gesture_long_press_shot"
        private const val KEY_HAPTIC = "haptic"
        private const val KEY_VOLUME_METHOD = "volume_method"
        private const val KEY_LAST_VOLUME_METHOD = "last_working_volume_method"

        @Volatile
        private var instance: PrefsManager? = null

        fun get(context: Context): PrefsManager =
            instance ?: synchronized(this) {
                instance ?: PrefsManager(context).also { instance = it }
            }

        fun isValidHex(hex: String): Boolean =
            Regex("^#[0-9A-Fa-f]{6}$").matches(hex.trim())

        fun parseColor(hex: String): Int =
            try {
                Color.parseColor(hex)
            } catch (_: Exception) {
                Color.parseColor(DEFAULT_COLOR)
            }
    }
}