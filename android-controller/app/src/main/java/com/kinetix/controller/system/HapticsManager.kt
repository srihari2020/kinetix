package com.kinetix.controller.v2.system

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/**
 * Xbox-grade haptic feedback & motor rumble manager.
 *
 * Uses [VibratorManager] on Android 12+ (API 31+) with fallback to [Vibrator].
 * Differentiates heavy low-frequency [largeMotor] rumble from sharp high-frequency
 * [smallMotor] buzz, and provides crisp 10–15 ms micro-haptic ticks for UI inputs.
 */
class HapticsManager(context: Context) {

    private val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        vm?.defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val safetyStopRunnable = Runnable { stopRumble() }

    private val hasAmplitudeControl: Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        vibrator?.hasAmplitudeControl() == true
    } else {
        false
    }

    private val supportsCompositionClick: Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        vibrator?.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK) == true
    } else {
        false
    }

    private val supportsCompositionTick: Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        vibrator?.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK) == true
    } else {
        false
    }

    @Volatile
    var enabled: Boolean = true

    @Volatile
    var intensityMultipler: Float = 1.0f

    @Volatile
    private var isGameRumbling: Boolean = false
    private var lastLargeMotor: Int = 0
    private var lastSmallMotor: Int = 0

    /**
     * Apply real-time Xbox rumble motor values (0–255) received over UDP from PC.
     * Stops immediately when both motors return to 0.
     */
    @Synchronized
    fun applyRumble(largeMotor: Int, smallMotor: Int) {
        val vib = vibrator ?: return
        val large = largeMotor.coerceIn(0, 255)
        val small = smallMotor.coerceIn(0, 255)

        if (!enabled || (large == 0 && small == 0) || intensityMultipler <= 0.01f) {
            stopRumble()
            return
        }

        // Avoid restarting an identical sustained rumble waveform
        if (isGameRumbling && large == lastLargeMotor && small == lastSmallMotor) {
            mainHandler.removeCallbacks(safetyStopRunnable)
            mainHandler.postDelayed(safetyStopRunnable, 2500L)
            return
        }

        lastLargeMotor = large
        lastSmallMotor = small
        isGameRumbling = true

        mainHandler.removeCallbacks(safetyStopRunnable)
        mainHandler.postDelayed(safetyStopRunnable, 2500L)

        val mul = intensityMultipler.coerceIn(0f, 1.5f)
        val largeAmp = (large * mul).toInt().coerceIn(0, 255)
        val smallAmp = (small * mul).toInt().coerceIn(0, 255)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val effect = buildMotorEffect(largeAmp, smallAmp)
            vib.vibrate(effect)
        } else {
            @Suppress("DEPRECATION")
            val duty = if (large >= small) longArrayOf(0, 45, 15) else longArrayOf(0, 14, 10)
            @Suppress("DEPRECATION")
            vib.vibrate(duty, 0)
        }
    }

    @Synchronized
    fun stopRumble() {
        mainHandler.removeCallbacks(safetyStopRunnable)
        if (isGameRumbling || lastLargeMotor != 0 || lastSmallMotor != 0) {
            isGameRumbling = false
            lastLargeMotor = 0
            lastSmallMotor = 0
            try {
                vibrator?.cancel()
            } catch (_: Exception) {}
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
    private fun buildMotorEffect(largeAmp: Int, smallAmp: Int): VibrationEffect {
        if (!hasAmplitudeControl) {
            val pattern = when {
                largeAmp > 0 && smallAmp > 0 -> longArrayOf(0, 35, 12, 16, 10)
                largeAmp > 0 -> longArrayOf(0, 45, 18)
                else -> longArrayOf(0, 14, 12)
            }
            return VibrationEffect.createWaveform(pattern, 0)
        }

        return when {
            // Dual-motor blend: deep low-frequency thump + sharp high-frequency buzz
            largeAmp > 0 && smallAmp > 0 -> {
                val tailAmp = (largeAmp * 0.38f).toInt().coerceIn(1, 255)
                VibrationEffect.createWaveform(
                    longArrayOf(0, 32, 8, 12, 8),
                    intArrayOf(0, largeAmp.coerceAtLeast(1), tailAmp, smallAmp.coerceAtLeast(1), 0),
                    0
                )
            }
            // Heavy low-frequency rumble (large motor): deep, weighty pulse
            largeAmp > 0 -> {
                val troughAmp = (largeAmp * 0.45f).toInt().coerceIn(1, 255)
                VibrationEffect.createWaveform(
                    longArrayOf(0, 44, 14),
                    intArrayOf(0, largeAmp.coerceAtLeast(1), troughAmp),
                    0
                )
            }
            // Sharp high-frequency buzz (small motor): crisp rapid staccato
            else -> {
                VibrationEffect.createWaveform(
                    longArrayOf(0, 12, 8),
                    intArrayOf(0, smallAmp.coerceAtLeast(1), 0),
                    0
                )
            }
        }
    }

    /**
     * Trigger subtle UI micro-haptics (10–15 ms) without interrupting active game rumble.
     */
    fun vibrate(pattern: Type) {
        if (!enabled || vibrator == null || isGameRumbling || intensityMultipler <= 0.01f) return
        val mul = intensityMultipler.coerceIn(0f, 1.5f)

        when (pattern) {
            Type.DPAD_TICK, Type.RUBBER_PRESS -> playMicroTick(durationMs = 12L, baseAmp = 155, mul = mul, strong = true)
            Type.RUBBER_RELEASE, Type.LIGHT_TICK -> playMicroTick(durationMs = 8L, baseAmp = 65, mul = mul, strong = false)
            Type.MEDIUM_CLICK -> playMicroTick(durationMs = 15L, baseAmp = 180, mul = mul, strong = true)
            Type.STRONG_SHOOT -> playOneShot(45L, (220 * mul).toInt().coerceIn(1, 255))
            Type.DAMAGE -> playOneShot(140L, (255 * mul).toInt().coerceIn(1, 255))
        }
    }

    private fun playMicroTick(durationMs: Long, baseAmp: Int, mul: Float, strong: Boolean) {
        val vib = vibrator ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val scale = mul.coerceIn(0.2f, 1.0f)
            if (strong && supportsCompositionClick) {
                vib.vibrate(
                    VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, scale)
                        .compose()
                )
                return
            } else if (!strong && supportsCompositionTick) {
                vib.vibrate(
                    VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, scale * 0.7f)
                        .compose()
                )
                return
            }
        }
        playOneShot(durationMs, (baseAmp * mul).toInt().coerceIn(1, 255))
    }

    private fun playOneShot(durationMs: Long, amp: Int) {
        val vib = vibrator ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val effect = if (hasAmplitudeControl) {
                VibrationEffect.createOneShot(durationMs, amp)
            } else {
                VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
            }
            vib.vibrate(effect)
        } else {
            @Suppress("DEPRECATION")
            vib.vibrate(durationMs)
        }
    }

    fun release() {
        stopRumble()
    }

    enum class Type {
        LIGHT_TICK, MEDIUM_CLICK, STRONG_SHOOT, DAMAGE, RUBBER_PRESS, RUBBER_RELEASE, DPAD_TICK
    }
}
