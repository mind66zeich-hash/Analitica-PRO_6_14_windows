package it.coscienza.core

import java.util.Random
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sqrt

data class PruneCandidate(val id: String, val before: Double, val after: Double, val content: String)

data class PrunePlan(
    val newValues: Map<String, Double>,
    val evictIds: List<String>,
    val candidates: List<PruneCandidate>,
    val sampledNodes: Int
)

data class PruneReport(val dryRun: Boolean, val evicted: Int, val candidates: List<PruneCandidate>, val updated: Int)

/**
 * Decadimento sinaptico e oblio selettivo: per ogni nodo, X = confidence evolve secondo
 *   dX = −α X dt + σ X dB + (J − 1) X dN,   J = 1 − η,  N processo di Poisson di intensità λ,
 * con compensatore −λ(J−1) X dt opzionale (così E[X(t)] = X(0) e^{−αt}).
 * Soluzione esatta su un passo Δt (in giorni):
 *   X' = X · exp((−α − c·λ(J−1) − σ²/2) Δt + σ √Δt · Z) · J^{ΔN},   Z ~ N(0,1), ΔN ~ Poisson(λ Δt)
 * Il nodo viene espulso se X' < X_min, salvo criticità protetta, minimo di nodi da conservare e tetto di espulsioni per sleep.
 */
class StochasticPruner(private val config: AppConfig, private val rng: Random = Random()) {

    private val alpha get() = config.dbl("LOSSY_PRUNING.alpha_per_day", 0.05)
    private val sigma get() = config.dbl("LOSSY_PRUNING.sigma", 0.05)
    private val lambda get() = config.dbl("LOSSY_PRUNING.jump_rate_per_day", 0.05)
    private val eta get() = config.dbl("LOSSY_PRUNING.jump_eta", 0.1).coerceIn(0.0, 0.999)
    private val compensated get() = config.bool("LOSSY_PRUNING.compensated", true)
    private val xMin get() = config.dbl("LOSSY_PRUNING.x_min", 0.15)
    private val maxEvictions get() = config.int("LOSSY_PRUNING.max_evictions_per_sleep", 5)
    private val protectAt get() = config.dbl("LOSSY_PRUNING.protect_criticality_at_least", 1.5)
    private val minKeep get() = config.int("LOSSY_PRUNING.min_records_keep", 50)

    fun poisson(mean: Double): Int {
        if (mean <= 0.0) return 0
        if (mean < 30.0) {
            val limit = exp(-mean)
            var k = 0
            var p = 1.0
            do {
                k++
                p *= rng.nextDouble()
            } while (p > limit)
            return k - 1
        }
        return max(0, round(mean + sqrt(mean) * rng.nextGaussian()).toInt())
    }

    /** Un passo di evoluzione del valore X per un nodo esposto per [days] giorni. */
    fun evolve(x: Double, days: Double): Double {
        if (days <= 0.0) return x
        val j = 1.0 - eta
        val comp = if (compensated) 1.0 else 0.0
        val drift = (-alpha - comp * lambda * (j - 1.0) - sigma * sigma / 2.0) * days
        val diffusion = sigma * sqrt(days) * rng.nextGaussian()
        val jumps = poisson(lambda * days)
        var factor = exp(drift + diffusion)
        if (jumps > 0 && j > 0.0) factor *= exp(jumps * ln(j))
        return x * factor
    }

    fun plan(records: List<MemoryRecord>, nowMs: Long, lastPruneMs: Long): PrunePlan {
        val newValues = LinkedHashMap<String, Double>()
        val belowThreshold = ArrayList<PruneCandidate>()
        for (r in records) {
            val start = max(lastPruneMs, r.createdMs())
            val days = (nowMs - start) / 86_400_000.0
            if (days <= 0.0) continue
            val after = evolve(r.confidence, days)
            newValues[r.id] = after
            if (after < xMin && r.criticality < protectAt) {
                belowThreshold.add(PruneCandidate(r.id, r.confidence, after, r.content))
            }
        }
        val room = max(0, records.size - minKeep)
        val chosen = belowThreshold.sortedBy { it.after }.take(minOf(maxEvictions, room))
        return PrunePlan(newValues, chosen.map { it.id }, chosen, newValues.size)
    }
}

object PruningRunner {
    /** Esegue (o simula) il pruning nel contesto di una transazione già aperta. */
    fun run(
        config: AppConfig, memory: StratifiedContextMemory, tx: LsnTransactionManager?,
        pruner: StochasticPruner, clock: Clock
    ): PruneReport? {
        if (!config.bool("LOSSY_PRUNING.enabled", true)) return null
        val dry = config.bool("LOSSY_PRUNING.dry_run", true)
        val now = clock.nowMs()
        val last = memory.getMeta("last_prune_ms").jLong() ?: 0L
        val plan = pruner.plan(memory.records(), now, last)
        if (dry) {
            CoreLog.i("🧪 [PRUNING] Simulazione: ${plan.evictIds.size} nodi sarebbero espulsi su ${plan.sampledNodes} valutati.")
            return PruneReport(true, plan.evictIds.size, plan.candidates, 0)
        }
        // espulsione, con immagine precedente nel registro per poterla annullare
        var evicted = 0
        for (id in plan.evictIds) {
            val index = memory.indexOfId(id)
            if (index < 0) continue
            val rec = memory.records().firstOrNull { it.id == id } ?: continue
            val vec = memory.vectorOf(id) ?: continue
            tx?.logModification("DELETE", rec.layer, rec.id, rec.content, index, rec.toMap(), vec)
            if (memory.removeByIds(setOf(id)) > 0) evicted++
        }
        val survivors = plan.newValues.filterKeys { it !in plan.evictIds.toSet() }
        memory.updateConfidence(survivors)
        memory.setMeta("last_prune_ms", now)
        memory.persist()
        CoreLog.i("🧹 [PRUNING] Espulsi $evicted nodi; aggiornati ${survivors.size} valori di decadimento.")
        return PruneReport(false, evicted, plan.candidates, survivors.size)
    }
}
