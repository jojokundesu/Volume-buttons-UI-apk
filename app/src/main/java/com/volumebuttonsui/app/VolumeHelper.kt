package com.volumebuttonsui.app

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.widget.Toast
import kotlin.math.roundToInt

/** Volume + ringer-mode logic with smart in-call stream selection. */
class VolumeHelper(private val context: Context) {

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val notifications =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private var lastStep = -1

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

    fun resetStepCache() {
        lastStep = -1
    }

    /**
     * Writes the integer step only when it actually changes, keeping the
     * continuous drag smooth and avoiding audio crackle.
     * Returns true when the audible step changed.
     */
    fun writeFromFloat(stream: Int, value: Float, force: Boolean = false): Boolean {
        val max = maxStep(stream)
        val step = (value.coerceIn(0f, 1f) * max).roundToInt().coerceIn(0, max)
        if (!force && step == lastStep) return false
        lastStep = step
        val current = audio.getStreamVolume(stream)
        if (step == current && !force) return false
        return try {
            audio.setStreamVolume(stream, step, 0)
            true
        } catch (_: SecurityException) {
            false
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