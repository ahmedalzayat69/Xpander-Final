package com.xpander.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import kotlin.math.roundToInt

class LocationSpeedManager(
    context: Context,
    private val onUpdate: (speedKmh: Int, isBraking: Boolean, deltaKm: Double) -> Unit
) {
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private var lastLocation: Location? = null
    private var lastSpeedKmh = 0
    private var active = false

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val speedKmh = if (location.hasSpeed()) {
                (location.speed * 3.6f).roundToInt().coerceAtLeast(0)
            } else {
                0
            }

            val deltaKm = lastLocation?.let { prev ->
                (prev.distanceTo(location) / 1000.0).coerceIn(0.0, 5.0)
            } ?: 0.0

            val isBraking = (lastSpeedKmh - speedKmh) >= 8
            lastSpeedKmh = speedKmh
            lastLocation = location
            onUpdate(speedKmh, isBraking, deltaKm)
        }

        @Deprecated("Deprecated in API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (active) return
        active = true
        try {
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, listener)
        } catch (_: Exception) { }
    }

    fun stop() {
        if (!active) return
        active = false
        try {
            locationManager.removeUpdates(listener)
        } catch (_: Exception) { }
    }
}
