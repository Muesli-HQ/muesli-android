package com.phequals7.muesli.ui.components

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * Tactile feedback helpers ported from muesli-ios Shared/MuesliHaptics.swift.
 * Safe across API 24+. View-based cues respect the system haptics toggle without
 * requiring VIBRATE permission.
 */
object MuesliHaptics {

  /** Medium confirmation tap when dictation recording starts. */
  fun dictationStart(view: View) {
    val constant =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        HapticFeedbackConstants.CONFIRM
      } else {
        HapticFeedbackConstants.VIRTUAL_KEY
      }
    view.performHapticFeedback(constant)
  }

  /** Crisp rigid pulse when dictation recording stops. */
  fun dictationStop(view: View) {
    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
  }

  /** Subtle tick when switching navigation tabs. */
  fun tabSelect(view: View) {
    val constant =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        HapticFeedbackConstants.SEGMENT_TICK
      } else {
        HapticFeedbackConstants.CLOCK_TICK
      }
    view.performHapticFeedback(constant)
  }

  /**
   * Gentle ready cue once the transcription model finishes warming up.
   * No-ops cleanly if the device lacks a vibrator or VIBRATE permission is not granted.
   */
  @Suppress("DEPRECATION")
  fun modelReady(context: Context) {
    val vibrator: Vibrator? =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
      } else {
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
      }

    if (vibrator == null || !vibrator.hasVibrator()) return

    try {
      when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
          vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        }
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
          vibrator.vibrate(VibrationEffect.createOneShot(18L, 120))
        }
        else -> {
          vibrator.vibrate(18L)
        }
      }
    } catch (_: SecurityException) {
      // VIBRATE permission may not be declared in AndroidManifest.
    }
  }
}
