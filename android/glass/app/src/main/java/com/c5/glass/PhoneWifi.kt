package com.c5.glass

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings

data class PhoneAp(val ssid: String, val mac: String, val ch: Int, val rssi: Int, val auth: String)

object PhoneWifi {

    fun hasPermission(ctx: Context): Boolean {
        val fine = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= 33) {
            val nearby = ctx.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) ==
                PackageManager.PERMISSION_GRANTED
            return fine && nearby
        }
        return fine
    }

    fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(
            Manifest.permission.NEARBY_WIFI_DEVICES,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun locationEnabled(ctx: Context): Boolean = try {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
    } catch (_: Throwable) {
        true
    }

    fun locationSettings(ctx: Context) {
        try {
            ctx.startActivity(
                android.content.Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Throwable) {
        }
    }

    fun scan(ctx: Context): List<PhoneAp> {
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return emptyList()
        try {
            if (!wm.isWifiEnabled) return emptyList()
            wm.startScan()
            val results = wm.scanResults ?: return emptyList()
            return results.mapNotNull { r ->
                val f = r.frequency
                val ch = when {
                    f == 2484 -> 14
                    f in 2412..2472 -> (f - 2407) / 5
                    f >= 5000 -> (f - 5000) / 5
                    else -> 0
                }
                val caps = r.capabilities ?: ""
                val auth = when {
                    caps.contains("WPA3") -> "WPA3"
                    caps.contains("WPA2") -> "WPA2"
                    caps.contains("WPA") -> "WPA"
                    caps.contains("WEP") -> "WEP"
                    else -> "OPEN"
                }
                PhoneAp(r.SSID ?: "", r.BSSID ?: "", ch, r.level, auth)
            }.sortedByDescending { it.rssi }
        } catch (_: Throwable) {
            return emptyList()
        }
    }
}
