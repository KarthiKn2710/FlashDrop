package com.flashdrop.core.designsystem

import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView

/**
 * The kinds of feedback FlashDrop uses. Modelled on apps known for satisfying haptics (Duolingo):
 * a soft press as a finger lands, a crisp click when it lifts, little "pops" when something
 * appears, a rising roll that ends in a pop on success, and a heavy double knock on errors.
 */
enum class Haptic {
    /** A finger lands on a button or card; the soft half of a press-and-release. */
    Press,

    /** Any ordinary button or row press (on release). */
    Tap,

    /** A switch, checkbox, chip or radio button changed. */
    Toggle,

    /** A deliberate positive decision: accept, codes match, send. */
    Confirm,

    /** A deliberate negative decision: decline, cancel, remove. */
    Reject,

    /** Something appeared that deserves a nudge: a device was found, a request arrived. */
    Tick,

    /** A transfer passed another quarter of the way. */
    Progress,

    /** A transfer finished and every file verified. */
    Success,

    /** A transfer failed or was declined. */
    Error,
}

/**
 * App-wide switch for haptics. Provide `false` to silence the app's own feedback; this is the
 * single place a Settings toggle needs to drive.
 */
val LocalHapticsEnabled = staticCompositionLocalOf { true }

class Haptics internal constructor(private val view: View, private val enabled: Boolean) {
    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        view.context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        view.context.getSystemService(Vibrator::class.java)
    }

    fun perform(type: Haptic) {
        if (!enabled || !systemTouchFeedbackOn()) return
        val effect = vibrator?.takeIf { it.hasVibrator() }?.let { HapticPatterns.effect(type, it) }
        if (effect == null) {
            HapticPatterns.fallbackConstant(type)?.let { view.performHapticFeedback(it) }
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // Touch usage: scaled by the phone's own "touch feedback" strength.
                vibrator?.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
            } else {
                vibrator?.vibrate(effect)
            }
        } catch (e: SecurityException) {
            HapticPatterns.fallbackConstant(type)?.let { view.performHapticFeedback(it) }
        }
    }

    /** The phone's "touch feedback" switch; the platform constants follow it, so we do too. */
    private fun systemTouchFeedbackOn(): Boolean =
        Settings.System.getInt(view.context.contentResolver, Settings.System.HAPTIC_FEEDBACK_ENABLED, 1) != 0
}

/**
 * The patterns. Rich compositions of the vibrator's tuned primitives where the phone supports
 * them; otherwise a hand-made waveform when it can vary strength; otherwise the platform's own
 * constants, which every phone has.
 */
internal object HapticPatterns {
    private class Step(val primitive: Int, val scale: Float, val delayMs: Int = 0)

    private const val CLICK = VibrationEffect.Composition.PRIMITIVE_CLICK
    private const val TICK = VibrationEffect.Composition.PRIMITIVE_TICK
    private const val QUICK_RISE = VibrationEffect.Composition.PRIMITIVE_QUICK_RISE
    private const val THUD = 2 // PRIMITIVE_THUD, API 31
    private const val LOW_TICK = 8 // PRIMITIVE_LOW_TICK, API 31

    private fun steps(type: Haptic): List<Step> = when (type) {
        Haptic.Press -> listOf(Step(TICK, 0.35f))
        Haptic.Tap -> listOf(Step(CLICK, 0.55f))
        Haptic.Toggle -> listOf(Step(TICK, 0.9f))
        Haptic.Tick -> listOf(Step(TICK, 0.55f), Step(CLICK, 0.75f, 70))
        Haptic.Progress -> listOf(Step(TICK, 0.45f))
        Haptic.Confirm -> listOf(Step(CLICK, 0.5f), Step(CLICK, 1f, 65))
        Haptic.Reject -> listOf(Step(LOW_TICK, 1f), Step(LOW_TICK, 0.6f, 70))
        // A quick roll upwards that lands on a strong pop, then a little sparkle.
        Haptic.Success -> listOf(
            Step(TICK, 0.35f), Step(TICK, 0.55f, 45), Step(TICK, 0.75f, 45),
            Step(QUICK_RISE, 0.6f, 30), Step(CLICK, 1f, 10), Step(TICK, 0.5f, 110), Step(TICK, 0.3f, 70),
        )
        // Two heavy knocks, the second softer: unmistakably "no", never harsh.
        Haptic.Error -> listOf(Step(THUD, 1f), Step(THUD, 0.65f, 120))
    }

    fun effect(type: Haptic, vibrator: Vibrator): VibrationEffect? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val steps = steps(type)
            val ids = steps.map { it.primitive }.distinct().toIntArray()
            val known = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S || ids.none { it == THUD || it == LOW_TICK }
            if (known && vibrator.areAllPrimitivesSupported(*ids)) {
                val composition = VibrationEffect.startComposition()
                for (step in steps) composition.addPrimitive(step.primitive, step.scale, step.delayMs)
                return composition.compose()
            }
        }
        // Only the multi-part patterns get a hand-made waveform; single taps feel better as
        // the platform's tuned constants on phones without primitives.
        if (!vibrator.hasAmplitudeControl()) return null
        return when (type) {
            Haptic.Success -> waveform(longArrayOf(0, 10, 40, 12, 40, 14, 45, 30, 110, 10), intArrayOf(0, 70, 0, 110, 0, 150, 0, 255, 0, 90))
            Haptic.Error -> waveform(longArrayOf(0, 35, 110, 30), intArrayOf(0, 255, 0, 170))
            Haptic.Confirm -> waveform(longArrayOf(0, 10, 55, 16), intArrayOf(0, 110, 0, 230))
            Haptic.Tick -> waveform(longArrayOf(0, 8, 60, 12), intArrayOf(0, 90, 0, 170))
            else -> null
        }
    }

    private fun waveform(timings: LongArray, amplitudes: IntArray) = VibrationEffect.createWaveform(timings, amplitudes, -1)

    fun fallbackConstant(type: Haptic): Int? {
        val r = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        return when (type) {
            Haptic.Press -> null // too subtle to be worth a full key click
            Haptic.Tap -> HapticFeedbackConstants.KEYBOARD_TAP
            Haptic.Toggle, Haptic.Tick, Haptic.Progress -> HapticFeedbackConstants.CLOCK_TICK
            Haptic.Confirm, Haptic.Success -> if (r) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY
            Haptic.Reject, Haptic.Error -> if (r) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.VIRTUAL_KEY
        }
    }
}

@Composable
fun rememberHaptics(): Haptics {
    val view = LocalView.current
    val enabled = LocalHapticsEnabled.current
    return remember(view, enabled) { Haptics(view, enabled) }
}

/** Runs [action] each time [value] changes, but not for the value the screen starts with. */
@Composable
fun <T> OnChange(value: T, action: (T) -> Unit) {
    val first = remember { booleanArrayOf(true) }
    LaunchedEffect(value) {
        if (first[0]) {
            first[0] = false
            return@LaunchedEffect
        }
        action(value)
    }
}

/** Plays [type] each time [value] changes to one for which [condition] holds. */
@Composable
fun <T> HapticOnChange(value: T, type: Haptic, condition: (T) -> Boolean = { true }) {
    val haptics = rememberHaptics()
    OnChange(value) { if (condition(it)) haptics.perform(type) }
}
