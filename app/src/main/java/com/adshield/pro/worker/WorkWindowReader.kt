package com.adshield.pro.worker

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import com.adshield.pro.core.eval.WorkWindowPolicy

/**
 * Reads the device state both workers need (R8-06, Round 8).
 *
 * Duplicating battery, power-save, thermal and network reads in two workers is how they drift
 * apart and start disagreeing about whether work may run.
 */
fun Context.readWorkWindow(): WorkWindowPolicy.Reading {
    val battery = getSystemService(BatteryManager::class.java)
    val power = getSystemService(PowerManager::class.java)
    val connectivity = getSystemService(ConnectivityManager::class.java)

    val networkAvailable = runCatching {
        val active = connectivity?.activeNetwork ?: return@runCatching true
        val caps = connectivity.getNetworkCapabilities(active) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    return WorkWindowPolicy.Reading(
        batteryPercent = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100,
        charging = battery?.isCharging ?: false,
        powerSaveMode = power?.isPowerSaveMode ?: false,
        thermalStatus = power?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE,
        networkAvailable = networkAvailable,
    )
}
