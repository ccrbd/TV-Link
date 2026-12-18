package com.tvlink.phone

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.flow.MutableStateFlow

/** A short buzz when a remote button is pressed, so the hand feels it took. Can be turned off in the menu. */
object Buzz {
    private lateinit var app: Context
    val on = MutableStateFlow(true)

    fun init(c: Context) { app = c.applicationContext; on.value = app.getSharedPreferences("ui", 0).getBoolean("buzz", true) }

    fun set(v: Boolean) { on.value = v; app.getSharedPreferences("ui", 0).edit().putBoolean("buzz", v).apply(); if (v) tap() }

    fun tap() {
        if (!on.value || !::app.isInitialized) return
        val v = if (Build.VERSION.SDK_INT >= 31) app.getSystemService(VibratorManager::class.java)?.defaultVibrator
            else @Suppress("DEPRECATION") app.getSystemService(Vibrator::class.java)
        if (v?.hasVibrator() != true) return
        runCatching { v.vibrate(if (Build.VERSION.SDK_INT >= 29) VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK) else VibrationEffect.createOneShot(15, 150)) }
    }
}
