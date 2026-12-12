package it.coscienza.core

import java.text.Normalizer
import java.util.Locale
import kotlin.math.sqrt

/**
 * Regole di selezione e astensione sui punteggi di TUTTI i candidati di uno scope (porting di
 * ltm_lab/algorithms/selection.py, LTM-NUM-03).
 *
 *  absolute  s_i ≥ t
 *  relative  s_i ≥ s_(1) − δ
 *  zscore    z_i = (s_i − μ)/σ ≥ t   (μ, σ di popolazione su tutti i candidati, per QUESTA domanda)
 *
 * Astensione: nessun risultato se z_(1) < abstainZ, oppure s_(1) < abstainAbs.
 * Con meno di [minCandidates] candidati (o σ = 0) lo z non si usa: la selezione z ripiega sull'assoluta con [floor]
 * (oppure, se [floor] è nullo, con [fallback]; se anche quello è nullo passano tutti) e l'astensione z è disattivata.
 * [fallback] non esiste nel Lab: serve al core per riprodurre la soglia storica quando i ricordi sono pochi.
 *
 * [zMaxFraction] (non esiste nel Lab, nullo = comportamento del Lab): con n candidati lo z massimo possibile è √(n−1)
 * (disuguaglianza di Samuelson). Se la soglia più alta in gioco (value, abstainZ) supera zMaxFraction·√(n−1), lo z
 * non viene usato: senza questo controllo una soglia di astensione 3,5 con 9 ricordi (z ≤ 2,83) si asterrebbe sempre.
 */
data class Selection(
    val mode: String = "absolute",
    val value: Double = 0.25,
    val abstainZ: Double? = null,
    val abstainAbs: Double? = null,
    val floor: Double? = null,
    val minCandidates: Int = 5,
    val fallback: Double? = null,
    val zMaxFraction: Double? = null
) {
    init {
        require(mode in MODES) { "modalità di selezione sconosciuta: $mode" }
        require(minCandidates >= 2) { "minCandidates deve essere ≥ 2" }
    }

    data class Info(
        val candidates: Int,
        val top1: Double?,
        val top1Z: Double?,
        val abstained: Boolean,
        val zUsed: Boolean,
        val mu: Double,
        val sd: Double
    )

    /** Indici scelti (punteggio decrescente, a parità per chiave) e diagnostica. */
    fun select(scores: DoubleArray, limit: Int, keys: List<String>? = null): Pair<List<Int>, Info> {
        val n = scores.size
        if (n == 0) return emptyList<Int>() to Info(0, null, null, false, false, 0.0, 0.0)
        val k = keys ?: List(n) { it.toString() }
        val order = (0 until n).sortedWith(compareBy<Int>({ -scores[it] }, { k[it] }))
        val (z, mu, sd) = standardize(scores)
        val zOk = n >= minCandidates && sd > 0 && zAttainable(n)
        val top = order[0]
        val top1Z = if (zOk) z[top] else null
        fun info(abstained: Boolean) = Info(n, scores[top], top1Z, abstained, zOk, mu, sd)
        if (abstainAbs != null && scores[top] < abstainAbs) return emptyList<Int>() to info(true)
        if (abstainZ != null && zOk && z[top] < abstainZ) return emptyList<Int>() to info(true)
        val keep = BooleanArray(n)
        when {
            mode == "absolute" -> for (i in 0 until n) keep[i] = scores[i] >= value
            mode == "zscore" && !zOk -> {
                val t = floor ?: fallback ?: Double.NEGATIVE_INFINITY
                for (i in 0 until n) keep[i] = scores[i] >= t
            }
            mode == "relative" -> for (i in 0 until n) keep[i] = scores[i] >= scores[top] - value
            else -> for (i in 0 until n) keep[i] = z[i] >= value
        }
        if (floor != null) for (i in 0 until n) keep[i] = keep[i] && scores[i] >= floor
        return order.filter { keep[it] }.take(limit) to info(false)
    }

    /** Le soglie z in gioco sono raggiungibili con n candidati (sempre vero se zMaxFraction è nullo). */
    fun zAttainable(n: Int): Boolean {
        val f = zMaxFraction ?: return true
        val needed = maxOf(if (mode == "zscore") value else 0.0, abstainZ ?: 0.0)
        return needed <= f * sqrt((n - 1).coerceAtLeast(0).toDouble())
    }

    companion object {
        val MODES = listOf("absolute", "relative", "zscore")

        /** z-score con deviazione standard di popolazione (come numpy std, ddof = 0). */
        fun standardize(scores: DoubleArray): Triple<DoubleArray, Double, Double> {
            if (scores.isEmpty()) return Triple(scores, 0.0, 0.0)
            val mu = scores.average()
            var v = 0.0
            for (s in scores) v += (s - mu) * (s - mu)
            val sd = sqrt(v / scores.size)
            val z = if (sd > 0) DoubleArray(scores.size) { (scores[it] - mu) / sd } else DoubleArray(scores.size)
            return Triple(z, mu, sd)
        }
    }
}

/** Canale lessicale del Lab (lexical-v1): token normalizzati, punteggio = |Q ∩ D| / |Q|. */
object Lexical {
    private val TOKEN = Regex("[\\p{L}\\p{N}_]+")
    private val MARKS = Regex("\\p{M}+")

    fun tokens(text: String): Set<String> {
        // casefold (con ß → ss come in Python) + NFKD senza segni diacritici
        val folded = text.lowercase(Locale.ROOT).replace("ß", "ss")
        val normalized = MARKS.replace(Normalizer.normalize(folded, Normalizer.Form.NFKD), "")
        return TOKEN.findAll(normalized).map { it.value }.toSet()
    }

    fun score(queryTokens: Set<String>, text: String): Double {
        if (queryTokens.isEmpty()) return 0.0
        val doc = tokens(text)
        return minOf(1.0, queryTokens.count { it in doc }.toDouble() / queryTokens.size)
    }

    /** Primi [pool] candidati con punteggio > 0 (ordine: −punteggio, id): indice → punteggio. */
    fun pool(queryText: String, contents: List<String>, ids: List<String>, pool: Int): Map<Int, Double> {
        val qt = tokens(queryText)
        if (qt.isEmpty()) return emptyMap()
        return contents.indices
            .map { score(qt, contents[it]) to it }
            .filter { it.first > 0 }
            .sortedWith(compareBy<Pair<Double, Int>>({ -it.first }, { ids[it.second] }))
            .take(pool)
            .associate { it.second to it.first }
    }
}

/**
 * Consenso fra un canale semantico e il canale lessicale (consensus_decision del Lab):
 * incluso se è nel pool semantico (z ≥ poolZ, primi [pool]) E nel pool lessicale con punteggio ≥ lexMin,
 * OPPURE se il suo z semantico ≥ strongZ (salva le parafrasi, dove il lessicale non vede nulla).
 * Ordine: punteggio semantico. Astensione: z₁ < abstainZ.
 */
object Consensus {
    data class Params(
        val pool: Int = 5,
        val poolZ: Double = 2.0,
        val lexMin: Double = 0.1,
        val strongZ: Double = 4.0,
        val abstainZ: Double? = 3.0,
        /** vedi Selection.zMaxFraction; nullo = comportamento del Lab */
        val zMaxFraction: Double? = null
    )

    data class Decision(val chosen: List<Int>, val info: Selection.Info, val consensus: Int, val strongRescue: Int)

    fun decide(scores: DoubleArray, ids: List<String>, lex: Map<Int, Double>, p: Params): Decision {
        val (poolIdx, info) = Selection("zscore", p.poolZ, p.abstainZ, zMaxFraction = p.zMaxFraction).select(scores, p.pool, ids)
        val sd = info.sd
        val z = DoubleArray(scores.size) { if (sd > 0) (scores[it] - info.mu) / sd else 0.0 }
        val both = poolIdx.filter { (lex[it] ?: -1.0) >= p.lexMin }.toSet()
        val strong = scores.indices.filter { info.zUsed && z[it] >= p.strongZ }.toSet()
        val chosen = if (info.abstained) emptyList()
        else (both + strong).sortedWith(compareBy<Int>({ -scores[it] }, { ids[it] }))
        return Decision(chosen, info, both.size, (strong - both).size)
    }
}

/** Punteggi spectral-v2 di una query su un insieme di vettori (stessa formula del Lab e di Memory.kt). */
object Spectral {
    data class Params(val epsilon: Double = 0.3, val alpha: Double = 2.0, val beta: Double = 0.2, val bandStdFraction: Double = 0.5, val solver: String = "auto")

    /** Q_ε normalizzata; senza banda (meno di 2 vettori) resta la query normalizzata. */
    fun perturb(q0: FloatArray, band: ResonanceBand?, p: Params): DoubleArray {
        val n0 = Vec.norm(q0)
        val q = DoubleArray(q0.size) { if (n0 > 0) q0[it] / n0 else q0[it].toDouble() }
        if (band == null || band.dim != q.size) return q
        val qr = band.project(q)
        val raw = DoubleArray(q.size) { (1 + p.epsilon * p.alpha) * qr[it] + (1 + p.epsilon * p.beta) * (q[it] - qr[it]) }
        val nr = sqrt(raw.sumOf { it * it })
        return if (nr > 0) DoubleArray(q.size) { raw[it] / nr } else q
    }

    /** Coseni fra Q_ε e ogni vettore (0 per vettori nulli o di dimensione diversa). */
    fun scores(query: FloatArray, rows: List<FloatArray>, p: Params = Params()): DoubleArray {
        val valid = rows.filter { it.size == query.size && Vec.norm(it) > 0.0 }
        val band = if (valid.size >= 2) ResonanceBand.compute(valid, query.size, p.bandStdFraction, p.solver) else null
        val tq = perturb(query, band, p)
        return DoubleArray(rows.size) { i ->
            val r = rows[i]
            val n = Vec.norm(r)
            if (r.size != query.size || n <= 0.0) 0.0
            else { var s = 0.0; for (k in r.indices) s += r[k] * tq[k]; s / n }
        }
    }
}
