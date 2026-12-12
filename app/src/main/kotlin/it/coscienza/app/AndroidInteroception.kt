package it.coscienza.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import it.coscienza.core.Interoception

/**
 * Interocezione del telefono. Equivalente fisico della GPU Linux della versione Python:
 *  - temperatura: sensore della batteria (°C); se il sistema segnala stato termico SEVERE o peggiore, vale almeno 43,5 °C;
 *  - CPU: tempo di CPU del processo dell'app rispetto al tempo reale trascorso, su scala 0–10;
 *  - RAM: pressione di memoria del dispositivo (1 − disponibile/totale), su scala 0–10.
 */
class AndroidInteroception(private val context: Context) : Interoception {
    private var lastCpu = Process.getElapsedCpuTime()
    private var lastWall = SystemClock.elapsedRealtime()

    @Synchronized
    override fun getHardwareSensation(): Interoception.Senses {
        val cpuNow = Process.getElapsedCpuTime()
        val wallNow = SystemClock.elapsedRealtime()
        val dWall = (wallNow - lastWall).coerceAtLeast(1L)
        val dCpu = (cpuNow - lastCpu).coerceAtLeast(0L)
        lastCpu = cpuNow
        lastWall = wallNow
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val cpu = (dCpu.toDouble() / dWall / cores * 10.0).coerceIn(0.0, 10.0)

        var ram = 0.0
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            if (mi.totalMem > 0) ram = ((1.0 - mi.availMem.toDouble() / mi.totalMem) * 10.0).coerceIn(0.0, 10.0)
        } catch (_: Exception) {
        }

        var temp = 30.0
        var percent: Int? = null
        var charging: Boolean? = null
        try {
            val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (i != null) {
                val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                if (t != Int.MIN_VALUE) temp = t / 10.0
                val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                if (level >= 0 && scale > 0) percent = level * 100 / scale
                val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            }
        } catch (_: Exception) {
        }

        var thermal: Int? = null
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
                thermal = pm.currentThermalStatus
                if (thermal >= PowerManager.THERMAL_STATUS_SEVERE) temp = maxOf(temp, 43.5)
            } catch (_: Exception) {
            }
        }
        return Interoception.Senses(cpu, ram, temp, 0.0, percent, charging, thermal)
    }
}
