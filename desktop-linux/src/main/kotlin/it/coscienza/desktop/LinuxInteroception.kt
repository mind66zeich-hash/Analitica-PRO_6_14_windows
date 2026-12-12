package it.coscienza.desktop

import it.coscienza.core.Interoception
import java.io.File
import java.lang.management.ManagementFactory

/**
 * Interocezione del PC (Linux; su Windows CPU e RAM da Java, temperatura non disponibile):
 *  - temperatura: la più alta tra le zone termiche (/sys/class/thermal), di solito il processore; 40 °C se non leggibile;
 *  - CPU: tempo di CPU del processo rispetto al tempo reale, scala 0–10;
 *  - RAM: pressione di memoria (1 − MemAvailable/MemTotal), scala 0–10;
 *  - batteria: /sys/class/power_supply (portatili).
 */
class LinuxInteroception(
    private val sysRoot: File = File("/sys"),
    private val procRoot: File = File("/proc")
) : Interoception {
    private val os = ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean
    private var lastCpu = os?.processCpuTime ?: 0L
    private var lastWall = System.nanoTime()

    @Synchronized
    override fun getHardwareSensation(): Interoception.Senses {
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val cpuNow = os?.processCpuTime ?: 0L
        val wallNow = System.nanoTime()
        val dWall = (wallNow - lastWall).coerceAtLeast(1L)
        val dCpu = (cpuNow - lastCpu).coerceAtLeast(0L)
        lastCpu = cpuNow; lastWall = wallNow
        val cpu = (dCpu.toDouble() / dWall / cores * 10.0).coerceIn(0.0, 10.0)
        return Interoception.Senses(cpu, ramStress(), temperature(), 0.0, batteryPercent(), charging(), null)
    }

    internal fun ramStress(): Double = if (!File(procRoot, "meminfo").exists()) ramStressFromJvm() else try {
        val kv = File(procRoot, "meminfo").readLines().associate { l -> l.substringBefore(':') to l.substringAfter(':').trim().substringBefore(' ').toLongOrNull() }
        val total = kv["MemTotal"] ?: 0L
        val avail = kv["MemAvailable"] ?: kv["MemFree"] ?: total
        if (total > 0) ((1.0 - avail.toDouble() / total) * 10.0).coerceIn(0.0, 10.0) else 0.0
    } catch (e: Exception) { 0.0 }

    /** Senza /proc (Windows, macOS): memoria fisica libera e totale dal sistema operativo, tramite la JVM. */
    internal fun ramStressFromJvm(): Double = try {
        val total = os?.totalMemorySize ?: 0L
        val free = os?.freeMemorySize ?: 0L
        if (total > 0) ((1.0 - free.toDouble() / total) * 10.0).coerceIn(0.0, 10.0) else 0.0
    } catch (e: Exception) { 0.0 }

    internal fun temperature(): Double {
        var best = Double.NaN
        try {
            File(sysRoot, "class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") }?.forEach { z ->
                val t = try { File(z, "temp").readText().trim().toDouble() / 1000.0 } catch (e: Exception) { Double.NaN }
                if (!t.isNaN() && t in 1.0..150.0 && (best.isNaN() || t > best)) best = t
            }
        } catch (e: Exception) { /* sensori non disponibili */ }
        return if (best.isNaN()) 40.0 else best
    }

    private fun battery(): File? = File(sysRoot, "class/power_supply").listFiles { f -> f.name.startsWith("BAT") }?.firstOrNull()

    internal fun batteryPercent(): Int? = try { battery()?.let { File(it, "capacity").readText().trim().toInt() } } catch (e: Exception) { null }

    internal fun charging(): Boolean? = try {
        battery()?.let { val s = File(it, "status").readText().trim(); s == "Charging" || s == "Full" }
    } catch (e: Exception) { null }
}
