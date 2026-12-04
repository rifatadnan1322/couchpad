package com.couchpad.app

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Button feel and game rumble.
 * - Android 11+: the phone's crisp "click"/"tick" haptic primitives, scaled by the strength setting.
 * - Older or phones without primitives: short pulses with amplitude control.
 * Game rumble uses real vibration strength where the motor supports it.
 */
class Haptics(context: Context, private val prefs: Prefs) {
    private val vib: Vibrator? = if (Build.VERSION.SDK_INT >= 31) {
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }
    private val ok = vib?.hasVibrator() == true
    private val amp = ok && vib!!.hasAmplitudeControl()
    private val primitives: Boolean = ok && Build.VERSION.SDK_INT >= 30 &&
        vib!!.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK, VibrationEffect.Composition.PRIMITIVE_TICK)
    private val lowTick: Boolean = primitives && Build.VERSION.SDK_INT >= 31 &&
        vib!!.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)

    @Volatile private var rumbling = false
    private var lastClickAt = 0L

    private val strength get() = prefs.hapticStrength

    /** Finger lands on a button. */
    fun press() {
        if (!ok || rumbling || strength <= 0.01f) return
        // phones merge very fast taps into one buzz; skip clicks closer than 15 ms
        val now = SystemClock.uptimeMillis(); if (now - lastClickAt < 15) return; lastClickAt = now
        if (primitives) primitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.55f + 0.45f * strength)
        else pulse(14, 0.6f + 0.4f * strength)
    }

    /** Finger leaves a button: a lighter tick. */
    fun release() {
        if (!ok || rumbling || strength <= 0.01f || !prefs.releaseClick) return
        if (primitives) primitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.25f + 0.35f * strength)
        else if (amp) pulse(6, 0.25f + 0.3f * strength)
    }

    /** Stick reaches the edge (full speed). */
    fun bump() {
        if (!ok || rumbling || strength <= 0.01f || !prefs.stickBump) return
        when {
            lowTick -> primitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.5f + 0.5f * strength)
            primitives -> primitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.3f + 0.4f * strength)
            else -> pulse(8, 0.35f + 0.3f * strength)
        }
    }

    /** "Buzz" from the PC dashboard, to find which phone is which player. */
    fun identify() {
        if (!ok) return
        vib!!.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 180, 90, 180), -1))
    }

    /** Game rumble: large/small motor 0..255 from the game. 0/0 stops. */
    fun rumble(large: Int, small: Int) {
        if (!ok) return
        val level = (maxOf(large, small) / 255f) * prefs.rumbleStrength
        if (!prefs.rumble || level < 0.03f) {
            if (rumbling) { rumbling = false; vib!!.cancel() }
            return
        }
        rumbling = true
        // the game sends 0 to stop; the 5 s cap is a safety net if that message is lost
        if (amp) {
            vib!!.vibrate(VibrationEffect.createOneShot(5000, (level * 255).toInt().coerceIn(1, 255)))
        } else {
            // no strength control: pulse, longer "on" = stronger
            val on = (20 + 50 * level).toLong(); val off = (70 * (1 - level)).toLong().coerceAtLeast(10)
            val pattern = LongArray(2 * (5000 / (on + off)).toInt().coerceAtLeast(1)) { if (it % 2 == 0) off else on }
            vib!!.vibrate(VibrationEffect.createWaveform(pattern, -1))
        }
    }

    fun stop() { rumbling = false; if (ok) vib!!.cancel() }

    private fun primitive(id: Int, scale: Float) {
        if (Build.VERSION.SDK_INT < 30) return
        vib!!.vibrate(VibrationEffect.startComposition().addPrimitive(id, scale.coerceIn(0f, 1f)).compose())
    }

    private fun pulse(ms: Long, level: Float) {
        val a = if (amp) (level * 255).toInt().coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
        vib!!.vibrate(VibrationEffect.createOneShot(ms, a))
    }
}
