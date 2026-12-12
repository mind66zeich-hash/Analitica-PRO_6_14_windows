package it.coscienza.core

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

data class RcogResult(
    /** Indice R_cog in [0,1]; null finché i campioni di drift non bastano a stimare il processo. */
    val value: Double?,
    val availability: Double,
    val txReliability: Double,
    val q: Double?,
    val sigma2: Double?,
    val chebyshevTerm: Double?,
    val samples: Int
)

/**
 * Indice di Affidabilità Cognitiva Spettrale:
 *   R_cog = A · R̄_tx · (1 − σ² / ((1 − q²) θ²))₊
 * - A: disponibilità termica (1 sotto la soglia morbida, 0 alla temperatura critica, lineare in mezzo);
 * - R̄_tx: quota di transazioni concluse con COMMIT, smorzata dalla latenza media di recovery;
 * - q, σ²: coefficiente e varianza d'innovazione di un processo AR(1) stimato sulla serie di drift d_t = 1 − cos(risposta, obiettivo);
 * - θ: deviazione tollerata del drift (disuguaglianza di Chebyshev sulla varianza stazionaria σ²/(1−q²)).
 * Gli ABORT dovuti allo stesso blocco R_cog non entrano in R̄_tx (altrimenti il blocco si autoalimenterebbe).
 */
class ReliabilityTracker(private val config: AppConfig) {
    private val drift = ArrayDeque<Double>()

    val mode: String get() = config.str("RELIABILITY.mode", "shadow")
    private val window get() = config.int("RELIABILITY.window", 30).coerceAtLeast(3)
    private val minSamples get() = config.int("RELIABILITY.min_samples", 10).coerceAtLeast(3)
    private val thetaDev get() = config.dbl("RELIABILITY.theta_dev", 0.25)
    private val threshold get() = config.dbl("RELIABILITY.threshold", 0.35)
    private val tauMs get() = config.dbl("RELIABILITY.tau_recovery_ms", 2000.0)
    private val tempSoft get() = config.dbl("RELIABILITY.temp_soft", 38.0)

    @Synchronized
    fun addDriftSample(d: Double) {
        if (d.isNaN() || d.isInfinite()) return
        drift.addLast(d)
        while (drift.size > window) drift.removeFirst()
    }

    @Synchronized
    fun driftSeries(): List<Double> = drift.toList()

    @Synchronized
    fun estimateAr1(): Pair<Double, Double>? {
        val x = drift.toList()
        val n = x.size
        if (n < minSamples) return null
        val mean = x.average()
        val y = x.map { it - mean }
        var num = 0.0
        var den = 0.0
        for (t in 1 until n) {
            num += y[t] * y[t - 1]
            den += y[t - 1] * y[t - 1]
        }
        if (den < 1e-12) return Pair(0.0, 0.0)
        val q = (num / den).coerceIn(-0.99, 0.99)
        var ss = 0.0
        for (t in 1 until n) {
            val e = y[t] - q * y[t - 1]
            ss += e * e
        }
        val sigma2 = ss / max(1, n - 2)
        return Pair(q, sigma2)
    }

    fun availability(tempC: Double, criticalC: Double): Double {
        if (tempC <= tempSoft) return 1.0
        if (tempC >= criticalC || criticalC <= tempSoft) return 0.0
        return 1.0 - (tempC - tempSoft) / (criticalC - tempSoft)
    }

    fun txReliability(outcomes: List<TxOutcome>): Double {
        val relevant = outcomes.filter { it.reason != "RCOG_BLOCK" }.takeLast(window)
        if (relevant.isEmpty()) return 1.0
        val ratio = relevant.count { it.committed }.toDouble() / relevant.size
        val recoveries = relevant.filter { !it.committed && it.recoveryMs > 0 }
        val meanRecovery = if (recoveries.isEmpty()) 0.0 else recoveries.map { it.recoveryMs.toDouble() }.average()
        return ratio * exp(-meanRecovery / max(1.0, tauMs))
    }

    fun compute(tempC: Double, criticalC: Double, outcomes: List<TxOutcome>): RcogResult {
        val a = availability(tempC, criticalC)
        val rtx = txReliability(outcomes)
        val ar = estimateAr1()
        val samples = synchronized(this) { drift.size }
        if (ar == null) return RcogResult(null, a, rtx, null, null, null, samples)
        val (q, s2) = ar
        val theta2 = thetaDev * thetaDev
        val cheb = max(0.0, 1.0 - s2 / ((1.0 - q * q) * theta2))
        val r = min(1.0, max(0.0, a * rtx * cheb))
        return RcogResult(r, a, rtx, q, s2, cheb, samples)
    }

    /** true se l'output può passare. In modalità shadow/off passa sempre; in enforce passa se R_cog ≥ soglia (o non ancora stimabile). */
    fun allows(r: RcogResult): Boolean {
        if (mode != "enforce") return true
        val v = r.value ?: return true
        return v >= threshold
    }
}
