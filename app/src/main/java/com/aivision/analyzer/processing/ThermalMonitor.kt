package com.aivision.analyzer.processing

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager

data class ThermalAdvice(val pauseMs: Long, val message: String?)

/** Slows processing when the phone gets hot. Android 9 has no thermal API, so battery temperature is used. */
class ThermalMonitor(private val context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)

    fun advice(): ThermalAdvice {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return when (power.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_MODERATE -> ThermalAdvice(40, "Phone is warm: processing slightly slower")
                PowerManager.THERMAL_STATUS_SEVERE -> ThermalAdvice(250, "Phone is hot: processing slowed")
                PowerManager.THERMAL_STATUS_CRITICAL,
                PowerManager.THERMAL_STATUS_EMERGENCY,
                PowerManager.THERMAL_STATUS_SHUTDOWN -> ThermalAdvice(2000, "Phone is very hot: cooling down")
                else -> ThermalAdvice(0, null)
            }
        }
        val battery: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val celsius = (battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        return when {
            celsius >= 47 -> ThermalAdvice(2000, "Phone is very hot: cooling down")
            celsius >= 43 -> ThermalAdvice(250, "Phone is hot: processing slowed")
            else -> ThermalAdvice(0, null)
        }
    }
}
