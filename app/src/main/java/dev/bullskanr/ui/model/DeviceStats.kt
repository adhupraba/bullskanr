package dev.bullskanr.ui.model

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Debug
import android.os.PowerManager

data class DeviceSnapshot(
    val pssMb: Long,
    val thermal: String,
    val batteryTempC: Double?,
    val batteryPct: Int?,
    val charging: Boolean,
) {
    override fun toString(): String =
        "RAM(PSS) $pssMb MB · thermal $thermal · battery ${batteryPct ?: "?"}%" +
            (if (charging) " ⚡" else "") + " · ${batteryTempC?.let { "%.1f°C".format(it) } ?: "?"}"
}

object DeviceStats {
    fun snapshot(context: Context): DeviceSnapshot {
        val pm = context.getSystemService(PowerManager::class.java)
        val thermal =
            when (pm.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "none"
                PowerManager.THERMAL_STATUS_LIGHT -> "light"
                PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
                PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
                PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
                else -> "?"
            }
        val battery: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp =
            battery
                ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                ?.takeIf { it != Int.MIN_VALUE }
                ?.let { it / 10.0 }
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        return DeviceSnapshot(
            pssMb = Debug.getPss() / 1024,
            thermal = thermal,
            batteryTempC = temp,
            batteryPct = if (level >= 0 && scale > 0) level * 100 / scale else null,
            charging = plugged,
        )
    }
}
