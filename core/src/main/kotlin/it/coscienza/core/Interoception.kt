package it.coscienza.core

/**
 * Interocezione: telemetria fisica del dispositivo.
 * Su Android la "temperatura" è quella del dispositivo (batteria / stato termico) e non quella di una GPU.
 */
interface Interoception {
    data class Senses(
        val cpuStress: Double,
        val ramStress: Double,
        val deviceTemperature: Double,
        val gpuUtilization: Double = 0.0,
        val batteryPercent: Int? = null,
        val charging: Boolean? = null,
        val thermalStatus: Int? = null
    )

    fun getHardwareSensation(): Senses
}

class FixedInteroception(var senses: Interoception.Senses) : Interoception {
    override fun getHardwareSensation(): Interoception.Senses = senses
}
