package com.volumebuttonsui.app

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.widget.Toast
import kotlin.math.roundToInt

/** User-selectable volume engines for ColorOS / Realme UI. */
enum class VolumeMethod(val prefValue: String, val label: String) {
    AUTO("auto", "Auto (Recommended)"),
    RELATIVE("relative", "Relative Steps (adjustStreamVolume)"),
    ACCESSIBILITY("accessibility", "Accessibility Stream (STREAM_ACCESSIBILITY)"),
    SYSTEM_UI("system_ui", "System UI Flag (FLAG_SHOW_UI)"),
    STANDARD("standard", "Standard (setStreamVolume)");

    companion object {
        fun fromPref(value: String?): VolumeMethod =
            values().firstOrNull { it.prefValue == value } ?: AUTO
    }
}

/** Outcome of a verified volume write. */
data class VolumeResult(
    val success: Boolean,
    val method: String?,
    val before: Int,
    val after: Int,
    val target: Int
) {
    val methodName: String get() = method ?: "None"
}

/**
 * Volume + ringer-mode logic with smart in-call stream selection.
 *
 * ColorOS / Realme UI silently ignores absolute background STREAM_MUSIC
 * writes. Every media write is therefore verified against the live
 * AudioManager index and cascaded through relative steps, suggested
 * stream steps, the accessibility stream alias and finally the standard
 * / system-UI paths until one actually moves the hardware volume.
 */
class VolumeHelper(private val context: Context) {

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val notifications =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val prefs = PrefsManager.get(context)

    private enum class Engine(val prefValue: String, val label: String) {
        RELATIVE("relative", "Relative Steps"),
        SUGGESTED("suggested", "Suggested Steps"),
        ACCESSIBILITY("accessibility", "Accessibility Stream"),
        STANDARD("standard", "Standard"),
        SYSTEM_UI("system_ui", "System UI Flag")
    }

    // Throttle only: never a permanent gate. A blocked target is retried
    // as soon as the next drag event arrives (after a tiny 25 ms debounce).
    private var lastAttemptAt = 0L
    private var lastAttemptStream = -1
    private var lastAttemptTarget = -1
    private var lastResult = VolumeResult(false, null, 0, 0, 0)

    fun activeStream(): Int = when (audio.mode) {
        AudioManager.MODE_IN_CALL,
        AudioManager.MODE_IN_COMMUNICATION -> AudioManager.STREAM_VOICE_CALL
        else -> AudioManager.STREAM_MUSIC
    }

    fun maxStep(stream: Int): Int = audio.getStreamMaxVolume(stream).coerceAtLeast(1)

    fun read(stream: Int): Float {
        val max = maxStep(stream)
        val current = audio.getStreamVolume(stream).coerceIn(0, max)
        return current.toFloat() / max.toFloat()
    }

    fun isMuted(stream: Int): Boolean =
        audio.isStreamMute(stream) || audio.getStreamVolume(stream) == 0

    /**
     * Verified volume write. The target is always compared against the
     * live AudioManager index, so a previously blocked value is retried
     * instead of being swallowed by a stale step cache.
     */
    fun setVolume(stream: Int, targetIndex: Int, force: Boolean = false): VolumeResult {
        val max = maxStep(stream)
        val target = targetIndex.coerceIn(0, max)
        val before = audio.getStreamVolume(stream).coerceIn(0, max)
        if (target == before) {
            return VolumeResult(true, null, before, before, target)
        }

        val now = SystemClock.uptimeMillis()
        if (!force &&
            stream == lastAttemptStream &&
            target == lastAttemptTarget &&
            now - lastAttemptAt < 25L
        ) {
            return lastResult
        }
        lastAttemptAt = now
        lastAttemptStream = stream
        lastAttemptTarget = target

        val result = if (stream == AudioManager.STREAM_MUSIC) {
            val engines = when (VolumeMethod.fromPref(prefs.volumeMethod)) {
                VolumeMethod.AUTO -> autoOrder()
                VolumeMethod.RELATIVE -> listOf(Engine.RELATIVE)
                VolumeMethod.ACCESSIBILITY -> listOf(Engine.ACCESSIBILITY)
                VolumeMethod.SYSTEM_UI -> listOf(Engine.SYSTEM_UI)
                VolumeMethod.STANDARD -> listOf(Engine.STANDARD)
            }
            runMediaCascade(target, before, engines)
        } else {
            setNonMediaVolume(stream, target, before)
        }
        lastResult = result
        return result
    }

    /** Float entry point used by the sliders. Returns true when audio moved. */
    fun writeFromFloat(stream: Int, value: Float, force: Boolean = false): Boolean {
        val max = maxStep(stream)
        val step = (value.coerceIn(0f, 1f) * max).roundToInt().coerceIn(0, max)
        val result = setVolume(stream, step, force)
        return result.success && result.after != result.before
    }

    /**
     * One-tap compatibility probe used by both settings and the quick
     * panel. Always runs the full Auto cascade on STREAM_MUSIC and reports
     * the real hardware index before/after.
     */
    fun testBackgroundVolume(): VolumeResult {
        val stream = AudioManager.STREAM_MUSIC
        val before = audio.getStreamVolume(stream)
        val max = maxStep(stream)
        val target = when {
            before < max -> before + 1
            before > 0 -> before - 1
            else -> before
        }
        if (target == before) {
            return VolumeResult(false, null, before, before, target)
        }
        val result = runMediaCascade(target, before, autoOrder())
        return result.copy(
            before = before,
            after = audio.getStreamVolume(stream),
            target = target
        )
    }

    private fun autoOrder(): List<Engine> {
        val all = listOf(
            Engine.RELATIVE,
            Engine.SUGGESTED,
            Engine.ACCESSIBILITY,
            Engine.STANDARD,
            Engine.SYSTEM_UI
        )
        val cached = Engine.values().firstOrNull {
            it.prefValue == prefs.lastWorkingVolumeMethod
        }
        return if (cached != null) listOf(cached) + all.filter { it != cached } else all
    }

    private fun runMediaCascade(
        target: Int,
        before: Int,
        engines: List<Engine>
    ): VolumeResult {
        for (engine in engines) {
            val attemptStart = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (tryEngine(engine, AudioManager.STREAM_MUSIC, target, attemptStart)) {
                val after = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                if (prefs.lastWorkingVolumeMethod != engine.prefValue) {
                    prefs.lastWorkingVolumeMethod = engine.prefValue
                }
                return VolumeResult(true, engine.label, before, after, target)
            }
        }
        return VolumeResult(
            false,
            null,
            before,
            audio.getStreamVolume(AudioManager.STREAM_MUSIC),
            target
        )
    }

    private fun tryEngine(
        engine: Engine,
        stream: Int,
        target: Int,
        attemptStart: Int
    ): Boolean = when (engine) {
        Engine.RELATIVE -> stepAdjust(
            stream, target, suggested = false, flags = 0, start = attemptStart
        )
        Engine.SUGGESTED -> stepAdjust(
            stream, target, suggested = true, flags = 0, start = attemptStart
        )
        Engine.ACCESSIBILITY -> tryAccessibility(target, attemptStart)
        Engine.STANDARD -> {
            try {
                audio.setStreamVolume(stream, target, 0)
            } catch (_: Exception) {
                // Fall through to verification.
            }
            audio.getStreamVolume(stream) != attemptStart
        }
        Engine.SYSTEM_UI -> {
            try {
                audio.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
            } catch (_: Exception) {
                // Fall through to the adjust path.
            }
            var after = audio.getStreamVolume(stream)
            if (after == attemptStart) {
                val direction = if (target > attemptStart) {
                    AudioManager.ADJUST_RAISE
                } else {
                    AudioManager.ADJUST_LOWER
                }
                try {
                    audio.adjustStreamVolume(stream, direction, AudioManager.FLAG_SHOW_UI)
                } catch (_: Exception) {
                    // Verified below.
                }
                after = audio.getStreamVolume(stream)
            }
            after != attemptStart
        }
    }

    /** Bounded relative stepping with immediate live verification. */
    private fun stepAdjust(
        stream: Int,
        target: Int,
        suggested: Boolean,
        flags: Int,
        start: Int
    ): Boolean {
        val max = maxStep(stream)
        var current = audio.getStreamVolume(stream)
        var guard = 0
        while (current != target && guard <= max) {
            val direction = if (target > current) {
                AudioManager.ADJUST_RAISE
            } else {
                AudioManager.ADJUST_LOWER
            }
            try {
                if (suggested) {
                    audio.adjustSuggestedStreamVolume(direction, stream, flags)
                } else {
                    audio.adjustStreamVolume(stream, direction, flags)
                }
            } catch (_: Exception) {
                break
            }
            val after = audio.getStreamVolume(stream)
            if (after == current) break
            current = after
            guard++
        }
        return current != start
    }

    /**
     * Accessibility-stream alias. Some ColorOS builds route this stream to
     * the media mixer even when direct background STREAM_MUSIC is blocked.
     * If media did not move, the accessibility volume is restored.
     */
    private fun tryAccessibility(target: Int, mediaBefore: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        val access = AudioManager.STREAM_ACCESSIBILITY
        val prior = try {
            audio.getStreamVolume(access)
        } catch (_: Exception) {
            return false
        }
        val accessMax = try {
            audio.getStreamMaxVolume(access).coerceAtLeast(1)
        } catch (_: Exception) {
            return false
        }
        val mediaMax = maxStep(AudioManager.STREAM_MUSIC)
        val mapped = (target.toFloat() / mediaMax.toFloat() * accessMax)
            .roundToInt()
            .coerceIn(0, accessMax)

        try {
            audio.setStreamVolume(access, mapped, 0)
        } catch (_: Exception) {
            // Verified below; adjust is still attempted.
        }
        var media = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (media != mediaBefore) return true

        val direction = if (target > mediaBefore) {
            AudioManager.ADJUST_RAISE
        } else {
            AudioManager.ADJUST_LOWER
        }
        try {
            audio.adjustStreamVolume(access, direction, 0)
        } catch (_: Exception) {
            // Verified below.
        }
        media = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (media != mediaBefore) return true

        try {
            audio.setStreamVolume(access, prior, 0)
        } catch (_: Exception) {
            // Best effort restore.
        }
        return false
    }

    private fun setNonMediaVolume(stream: Int, target: Int, before: Int): VolumeResult {
        try {
            audio.setStreamVolume(stream, target, 0)
        } catch (_: Exception) {
            // Fall through to relative stepping.
        }
        var after = audio.getStreamVolume(stream)
        if (after != before) {
            return VolumeResult(true, Engine.STANDARD.label, before, after, target)
        }
        val moved = stepAdjust(
            stream, target, suggested = false, flags = 0, start = before
        )
        after = audio.getStreamVolume(stream)
        return if (moved) {
            VolumeResult(true, Engine.RELATIVE.label, before, after, target)
        } else {
            VolumeResult(false, null, before, after, target)
        }
    }

    fun ringerMode(): Int = audio.ringerMode

    /** Ring -> Vibrate -> Silent -> Ring, with DND-safe Silent handling. */
    fun cycleRingerMode(): Int {
        when (audio.ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> setRinger(AudioManager.RINGER_MODE_VIBRATE)
            AudioManager.RINGER_MODE_VIBRATE -> {
                if (notifications.isNotificationPolicyAccessGranted) {
                    setRinger(AudioManager.RINGER_MODE_SILENT)
                } else {
                    Toast.makeText(
                        context,
                        "Grant Do Not Disturb access in app settings for Silent mode",
                        Toast.LENGTH_SHORT
                    ).show()
                    setRinger(AudioManager.RINGER_MODE_NORMAL)
                }
            }
            else -> setRinger(AudioManager.RINGER_MODE_NORMAL)
        }
        return audio.ringerMode
    }

    private fun setRinger(mode: Int) {
        try {
            audio.ringerMode = mode
        } catch (_: SecurityException) {
            Toast.makeText(
                context,
                "Grant Do Not Disturb access in app settings for Silent mode",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}