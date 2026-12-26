package com.xpander.launcher

import android.content.Context
import java.util.concurrent.TimeUnit

class OilTracker(context: Context) {
    private val prefs = context.getSharedPreferences("oil_tracker", Context.MODE_PRIVATE)

    var currentOdometerKm: Double
        get() = prefs.getFloat("current_odometer_km", 45500f).toDouble()
        set(value) = prefs.edit().putFloat("current_odometer_km", value.coerceAtLeast(0.0).toFloat()).apply()

    var oilIntervalKm: Double
        get() = prefs.getFloat("oil_interval_km", 10000f).toDouble()
        set(value) = prefs.edit().putFloat("oil_interval_km", value.coerceAtLeast(500.0).toFloat()).apply()

    var lastOilChangeOdometerKm: Double
        get() = prefs.getFloat("last_oil_odometer_km", currentOdometerKm.toFloat()).toDouble()
        set(value) = prefs.edit().putFloat("last_oil_odometer_km", value.coerceAtLeast(0.0).toFloat()).apply()

    var targetMonths: Int
        get() = prefs.getInt("target_months", 6)
        set(value) = prefs.edit().putInt("target_months", value.coerceAtLeast(1)).apply()

    var lastResetMillis: Long
        get() = prefs.getLong("last_reset_ms", System.currentTimeMillis())
        set(value) = prefs.edit().putLong("last_reset_ms", value).apply()

    fun addDistanceKm(deltaKm: Double) {
        if (deltaKm > 0.0) {
            currentOdometerKm += deltaKm
        }
    }

    fun getRemainingKm(): Double {
        val nextChangeOdometer = lastOilChangeOdometerKm + oilIntervalKm
        return (nextChangeOdometer - currentOdometerKm).coerceAtLeast(0.0)
    }

    fun getRemainingPercent(): Float {
        if (oilIntervalKm <= 0.0) return 0f
        return (getRemainingKm() / oilIntervalKm).toFloat().coerceIn(0f, 1f)
    }

    fun getRemainingMonths(): Int {
        val elapsedDays = TimeUnit.MILLISECONDS.toDays(System.currentTimeMillis() - lastResetMillis)
        val elapsedMonths = (elapsedDays / 30).toInt()
        return (targetMonths - elapsedMonths).coerceAtLeast(0)
    }

    fun resetOilChange(intervalKm: Double = oilIntervalKm, months: Int = targetMonths) {
        oilIntervalKm = intervalKm
        targetMonths = months
        lastOilChangeOdometerKm = currentOdometerKm
        lastResetMillis = System.currentTimeMillis()
    }
}
