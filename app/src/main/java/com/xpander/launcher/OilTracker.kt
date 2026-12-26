package com.xpander.launcher

import android.content.Context
import java.util.concurrent.TimeUnit

class OilTracker(context: Context) {
    private val prefs = context.getSharedPreferences("oil_tracker", Context.MODE_PRIVATE)

    var currentOdometerKm: Double
        get() = prefs.getFloat("current_odo_km", 45500f).toDouble()
        set(value) = prefs.edit().putFloat("current_odo_km", value.toFloat()).apply()

    var lastOilChangeKm: Double
        get() = prefs.getFloat("last_oil_km", currentOdometerKm.toFloat()).toDouble()
        set(value) = prefs.edit().putFloat("last_oil_km", value.toFloat()).apply()

    var lastOilChangeDateMs: Long
        get() = prefs.getLong("last_oil_date_ms", System.currentTimeMillis())
        set(value) = prefs.edit().putLong("last_oil_date_ms", value).apply()

    var oilIntervalKm: Double
        get() = prefs.getFloat("oil_interval_km", 10000f).toDouble()
        set(value) = prefs.edit().putFloat("oil_interval_km", value.toFloat()).apply()

    var targetMonths: Int
        get() = prefs.getInt("target_months", 6)
        set(value) = prefs.edit().putInt("target_months", value).apply()

    // بيتنادى تلقائي مع حركة العربية من GPS
    fun addDistanceKm(distKm: Double) {
        if (distKm > 0.0) {
            currentOdometerKm += distKm
        }
    }

    // حساب الباقي بالكيلومتر بناءً على آخر غيار زيت
    fun getRemainingKm(): Double {
        val drivenSinceOil = (currentOdometerKm - lastOilChangeKm).coerceAtLeast(0.0)
        return (oilIntervalKm - drivenSinceOil).coerceAtLeast(0.0)
    }

    // النسبة المئوية المتبقية لشريط التقدم
    fun getRemainingPercent(): Float {
        if (oilIntervalKm <= 0.0) return 0f
        return (getRemainingKm() / oilIntervalKm).toFloat().coerceIn(0f, 1f)
    }

    // حساب الشهور المتبقية بناءً على تاريخ آخر غيار زيت
    fun getRemainingMonths(): Int {
        val elapsedMs = (System.currentTimeMillis() - lastOilChangeDateMs).coerceAtLeast(0L)
        val elapsedDays = TimeUnit.MILLISECONDS.toDays(elapsedMs)
        val elapsedMonths = (elapsedDays / 30L).toInt()
        return (targetMonths - elapsedMonths).coerceAtLeast(0)
    }

    // تحديث يدوي لآخر غيار زيت (من الإعدادات)
    fun setLastOilChange(km: Double, dateMs: Long) {
        lastOilChangeKm = km
        lastOilChangeDateMs = dateMs
    }

    // عند الضغط على "تم غيار الزيت" النهاردة
    fun resetOilChange(newIntervalKm: Double, newMonths: Int) {
        oilIntervalKm = newIntervalKm
        targetMonths = newMonths
        lastOilChangeKm = currentOdometerKm
        lastOilChangeDateMs = System.currentTimeMillis()
    }
}
