package it.coscienza.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

enum class EmbedTask { QUERY, DOCUMENT }

interface Embedder {
    val dim: Int
    val modelId: String

    /** Vettore normalizzato di lunghezza [dim], oppure null se non disponibile (rete, quota, errore). */
    suspend fun embed(text: String, task: EmbedTask): FloatArray?

    suspend fun embedBatch(texts: List<String>, task: EmbedTask): List<FloatArray?> = texts.map { embed(it, task) }
}

data class Recall(val id: String, val content: String, val score: Double, val layer: String, val timestamp: String = "", val viaNeighbour: Boolean = false)

sealed class WriteOutcome {
    class Written(val record: MemoryRecord) : WriteOutcome()
    object Duplicate : WriteOutcome()
    object NoEmbedding : WriteOutcome()
}

data class LoadReport(val records: Int, val source: String, val warnings: List<String>, val pendingEmbedding: Int)

/**
 * Memoria a lungo termine stratificata (layer semantic/episodic/...): record + matrice di embedding,
 * recupero per coseno con risonanza spettrale, deduplicazione per layer, salvataggio atomico in un solo file.
 */
class StratifiedContextMemory(
    private val config: AppConfig,
    private val store: StateStore,
    private val embedder: Embedder,
    private val clock: Clock = RealClock,
    /** Se presente, il calcolo spettrale (pesante) gira in background su questo scope. */
    private val asyncScope: CoroutineScope? = null
) {
    private val lock = Any()
    private val records = ArrayList<MemoryRecord>()
    private val vectors = ArrayList<FloatArray>()
    private val meta = LinkedHashMap<String, Any?>()

    @Volatile private var band: ResonanceBand? = null
    private val computing = AtomicBoolean(false)

    val dim: Int get() = config.int("MEMORY_GEOMETRY.embedding_dim", 768)
    private fun dedupThresholdFor(layer: String) =
        if (layer == "event") config.dbl("MEMORY_GEOMETRY.event_deduplication_threshold", 0.95)
        else config.dbl("MEMORY_GEOMETRY.deduplication_threshold", 0.92)
    private val maxRecalls get() = config.int("MEMORY_GEOMETRY.max_top_k_recalls", 4)
    private val minScore get() = config.dbl("MEMORY_GEOMETRY.retrieval_min_score", 0.25)
    private val useResonant get() = config.bool("MEMORY_GEOMETRY.use_resonant_perturbation", true)

    /**
     * Regola di selezione dei ricordi (LTM-NUM-03, calibrata su Nomic 768D): z ≥ 3,0 con astensione se z₁ < 3,5.
     * Con meno di selection_min_candidates nodi nel layer lo z non è stimabile, e con pochi nodi le soglie z non sono
     * raggiungibili (z ≤ √(n−1): con astensione 3,5 servono circa 23 nodi, vedi selection_z_max_fraction): in questi casi
     * vale la soglia storica retrieval_min_score.
     * selection_mode = "absolute" ripristina il comportamento precedente (coseno ≥ retrieval_min_score).
     */
    internal fun selectionRule(): Selection {
        val mode = config.str("MEMORY_GEOMETRY.selection_mode", "zscore").ifBlank { "zscore" }
        if (mode == "absolute") return Selection("absolute", minScore)
        val abstain = config.dbl("MEMORY_GEOMETRY.selection_abstain_z", 3.5).takeIf { it > 0 }  // 0 = nessuna astensione
        val minCand = config.int("MEMORY_GEOMETRY.selection_min_candidates", 5).coerceAtLeast(2)
        val zFrac = config.dbl("MEMORY_GEOMETRY.selection_z_max_fraction", 0.75).takeIf { it > 0 }
        return if (mode == "relative")
            Selection("relative", config.dbl("MEMORY_GEOMETRY.selection_value", 0.0155), abstain, minCandidates = minCand, fallback = minScore, zMaxFraction = zFrac)
        else
            Selection("zscore", config.dbl("MEMORY_GEOMETRY.selection_value", 3.0), abstain, minCandidates = minCand, fallback = minScore, zMaxFraction = zFrac)
    }

    // ─── caricamento e salvataggio ───

    fun load(): LoadReport {
        val loaded = store.load()
        val warnings = ArrayList<String>(loaded.warnings)
        val snap = loaded.snapshot
        synchronized(lock) {
            records.clear(); vectors.clear(); meta.clear()
            if (snap != null) {
                records.addAll(snap.records)
                val savedEmbedder = snap.meta["embedder"].jStr()
                if (snap.dim == dim && savedEmbedder != null && savedEmbedder != embedder.modelId && snap.records.isNotEmpty()) {
                    // stessa dimensione ma spazio diverso (es. Gemini → Nomic): i vecchi vettori non sono confrontabili
                    warnings.add("Modello di embedding cambiato ($savedEmbedder → ${embedder.modelId}): ${snap.records.size} vettori da rigenerare.")
                    for (r in snap.records) vectors.add(FloatArray(dim))
                } else if (snap.dim == dim) {
                    vectors.addAll(snap.vectors)
                } else {
                    warnings.add("Dimensione embedding cambiata (${snap.dim} → $dim): i vettori vanno rigenerati.")
                    for (r in snap.records) vectors.add(FloatArray(dim))
                }
                meta.putAll(snap.meta)
            }
        }
        band = null
        val pending = pendingEmbeddingCount()
        CoreLog.i("💾 LTM inizializzata: ${size()} nodi caricati (${loaded.source}).")
        return LoadReport(size(), loaded.source, warnings, pending)
    }

    private val persistLock = Any()

    /** Istantanea e scrittura nello stesso ordine per tutti i thread: una scrittura vecchia non sovrascrive una più recente. */
    fun persist() = synchronized(persistLock) {
        val snap = synchronized(lock) {
            meta["embedder"] = embedder.modelId
            meta["dim"] = dim
            StateSnapshot(ArrayList(records), ArrayList(vectors), LinkedHashMap(meta), dim)
        }
        store.save(snap)
    }

    fun getMeta(key: String): Any? = synchronized(lock) { meta[key] }
    fun setMeta(key: String, value: Any?) = synchronized(lock) { meta[key] = value; Unit }

    // ─── lettura ───

    fun size(): Int = synchronized(lock) { records.size }
    fun contains(id: String): Boolean = synchronized(lock) { records.any { it.id == id } }
    fun records(): List<MemoryRecord> = synchronized(lock) { records.map { it.copy() } }
    fun vectorOf(id: String): FloatArray? = synchronized(lock) {
        val i = records.indexOfFirst { it.id == id }
        if (i < 0) null else vectors[i].copyOf()
    }

    fun indexOfId(id: String): Int = synchronized(lock) { records.indexOfFirst { it.id == id } }

    fun countsByLayer(): Map<String, Int> = synchronized(lock) { records.groupingBy { it.layer }.eachCount() }
    fun countsByStatus(): Map<String, Int> = synchronized(lock) { records.groupingBy { it.validationStatus }.eachCount() }
    fun pendingEmbeddingCount(): Int = synchronized(lock) { vectors.count { Vec.isZero(it) } }
    fun averageConfidence(): Double = synchronized(lock) { if (records.isEmpty()) 0.0 else records.map { it.confidence }.average() }
    fun resonanceInfo(): String = band?.let { "banda: ${it.size}/${it.dim} autovettori (${it.excluded} esclusi) su ${it.sourceRows} nodi (ω_r=%.4g, ρ=%.4g, ${it.solver})".format(it.omegaR, it.rho) }
        ?: "banda non ancora calcolata"

    // ─── risonanza spettrale ───

    private fun computeBandNow() {
        val rowsCopy = synchronized(lock) { ArrayList(vectors) }
        val fraction = config.dbl("MEMORY_GEOMETRY.resonance_band_std_fraction", 0.5)
        val b = try {
            ResonanceBand.compute(rowsCopy, dim, fraction, config.str("MEMORY_GEOMETRY.resonance_solver", "auto").ifBlank { "auto" })
        } catch (e: Exception) {
            CoreLog.e("⚠️ Fallimento calcolo spettrale: ${e.message}")
            null
        }
        if (b != null) band = b
    }

    /** Forza il ricalcolo sincrono della banda (test, import, sleep). */
    fun refreshResonanceBlocking() {
        if (size() >= 2) computeBandNow()
    }

    private fun bandFor(): ResonanceBand? {
        val rows = size()
        val cur = band
        val minNew = config.int("MEMORY_GEOMETRY.resonance_refresh_min_new_nodes", 10).coerceAtLeast(1)
        val stale = cur == null || (rows - cur.sourceRows) >= minNew
        if (!stale || rows < 2) return cur
        val scope = asyncScope
        if (scope == null) {
            computeBandNow()
            return band
        }
        if (computing.compareAndSet(false, true)) {
            scope.launch(Dispatchers.Default) {
                try { computeBandNow() } finally { computing.set(false) }
            }
        }
        return cur
    }

    /** Q_ε = ((1+εα) q_r + (1+εβ) q_⊥) / ‖·‖ ; se la banda non è disponibile ripiega su Q_0 normalizzata. */
    fun computeResonantPerturbation(q0: FloatArray): FloatArray {
        val n0 = Vec.norm(q0)
        val q0n = if (n0 > 0) Vec.normalized(q0) else q0
        if (!useResonant || size() < 2) return q0n
        val b = try { bandFor() } catch (e: Exception) { null } ?: return q0n
        if (b.dim != q0.size) return q0n
        return try {
            val eps = config.dbl("MEMORY_GEOMETRY.resonance_epsilon", 0.3)
            val alpha = config.dbl("MEMORY_GEOMETRY.resonance_alpha", 2.0)
            val beta = config.dbl("MEMORY_GEOMETRY.resonance_beta", 0.2)
            val q = DoubleArray(q0.size) { q0[it].toDouble() }
            val qr = b.project(q)
            val out = FloatArray(q.size)
            var norm = 0.0
            val tmp = DoubleArray(q.size)
            for (i in q.indices) {
                tmp[i] = (1.0 + eps * alpha) * qr[i] + (1.0 + eps * beta) * (q[i] - qr[i])
                norm += tmp[i] * tmp[i]
            }
            norm = Math.sqrt(norm)
            if (norm <= 0.0) return q0n
            for (i in q.indices) out[i] = (tmp[i] / norm).toFloat()
            out
        } catch (e: Exception) {
            CoreLog.e("⚠️ Fallimento calcolo risonanza spettrale, ripiego su Q_0: ${e.message}")
            q0n
        }
    }

    // ─── recupero ───

    suspend fun queryContextualRetrieval(queryText: String, activeGoal: String, layer: String): List<Recall> {
        val layerIdx = synchronized(lock) { records.indices.filter { records[it].layer == layer } }
        if (layerIdx.isEmpty()) return emptyList()

        val q0 = embedder.embed(Text.truncate("$queryText $activeGoal", 2000), EmbedTask.QUERY) ?: return emptyList()
        if (q0.size != dim) return emptyList()
        val q = computeResonantPerturbation(q0)

        val expandN = config.int("MEMORY_GEOMETRY.recall_expand", 2).coerceIn(0, 6)
        val expandMin = config.dbl("MEMORY_GEOMETRY.recall_expand_min_score", 0.55)
        val expandZ = config.dbl("MEMORY_GEOMETRY.recall_expand_z", 3.0)
        val chrono = config.bool("MEMORY_GEOMETRY.recall_chronological", true)
        val rule = selectionRule()

        val recalls = synchronized(lock) {
            val cand = ArrayList<Pair<Int, MemoryRecord>>()
            val scoreList = ArrayList<Double>()
            for (i in layerIdx) {
                if (i >= vectors.size || i >= records.size) continue
                val row = vectors[i]
                val n = Vec.norm(row)
                if (n <= 0.0) continue
                cand.add(i to records[i]); scoreList.add(Vec.dot(row, q) / n)
            }
            val scores = scoreList.toDoubleArray()
            val (chosen, info) = rule.select(scores, maxRecalls, cand.map { it.second.id })
            if (info.abstained) CoreLog.i("🧠 [SELEZIONE] Astensione nel layer '$layer': nessun ricordo spicca (z₁=%.2f).".format(info.top1Z ?: 0.0))
            val top = chosen.map { Triple(cand[it].first, scores[it], cand[it].second) }
            val out = ArrayList(top.map { Recall(it.third.id, it.third.content, it.second, it.third.layer, it.third.timestamp) })

            // Richiamo a catena: dai nodi trovati si risale ai loro vicini più prossimi (altre tracce dello stesso evento).
            // Con embedding anisotropi (Nomic: coseni fra ricordi qualsiasi 0,68–0,89) la soglia assoluta da sola
            // lascerebbe passare vicini qualunque: se il layer ha abbastanza nodi, il vicino deve anche spiccare (z ≥ recall_expand_z)
            // fra le somiglianze di tutti i nodi con il seme. Regola non calibrata dal Lab (manca la verità per le associazioni).
            if (expandN > 0 && top.isNotEmpty()) {
                val chosenIds = top.map { it.third.id }.toMutableSet()
                val extras = ArrayList<Recall>()
                for (seed in top.take(2)) {
                    val sv = vectors.getOrNull(seed.first) ?: continue
                    val sn = Vec.norm(sv)
                    if (sn <= 0.0) continue
                    val sims = layerIdx.asSequence()
                        .filter { it < vectors.size && it < records.size && it != seed.first && Vec.norm(vectors[it]) > 0.0 }
                        .map { j -> Triple(j, Vec.dot(vectors[j], sv) / (Vec.norm(vectors[j]) * sn), records[j]) }
                        .toList()
                    val (zs, _, sd) = Selection.standardize(sims.map { it.second }.toDoubleArray())
                    val zGate = expandZ > 0 && sims.size >= rule.minCandidates && sd > 0 &&
                        expandZ <= (rule.zMaxFraction ?: 1.0) * Math.sqrt((sims.size - 1).toDouble())
                    val near = sims.indices
                        .filter { sims[it].third.id !in chosenIds && sims[it].second >= expandMin && (!zGate || zs[it] >= expandZ) }
                        .map { sims[it] }
                        .sortedByDescending { it.second }
                        .take(expandN)
                    for (t in near) {
                        if (extras.size >= expandN) break
                        if (chosenIds.add(t.third.id)) extras.add(Recall(t.third.id, t.third.content, t.second, t.third.layer, t.third.timestamp, viaNeighbour = true))
                    }
                    if (extras.size >= expandN) break
                }
                out.addAll(extras)
            }
            // Ordine cronologico: dal ricordo più vecchio al più recente (a parità, quello più pertinente prima)
            if (chrono && out.size > 1) out.sortWith(compareBy<Recall> { it.timestamp }.thenByDescending { it.score })
            out
        }
        if (recalls.isNotEmpty()) CoreLog.i("🧠 [RISONANZA] Recuperati ${recalls.size} nodi nel layer '$layer' (${recalls.count { it.viaNeighbour }} per vicinanza).")
        return recalls
    }

    // ─── scrittura ───

    suspend fun writeStratifiedRecord(
        layer: String, content: String, sourceAgent: String, goalId: String, taskId: String,
        @Suppress("UNUSED_PARAMETER") version: Int, tx: LsnTransactionManager?,
        validationStatus: String = "VERIFIED", criticality: Double = 1.0
    ): WriteOutcome {
        val newVec = embedder.embed(content, EmbedTask.DOCUMENT) ?: return WriteOutcome.NoEmbedding
        if (newVec.size != dim) return WriteOutcome.NoEmbedding

        // deduplicazione geometrica limitata allo stesso layer
        val duplicate = synchronized(lock) {
            var best = -1.0
            for (i in records.indices) {
                if (records[i].layer != layer || i >= vectors.size) continue
                val n = Vec.norm(vectors[i])
                if (n <= 0.0) continue
                val nv = Vec.norm(newVec).let { if (it == 0.0) 1.0 else it }
                val s = Vec.dot(vectors[i], newVec) / (n * nv)
                if (s > best) best = s
            }
            best >= dedupThresholdFor(layer)
        }
        if (duplicate) {
            CoreLog.i("🌿 [DEDUPLICAZIONE] Traccia ridondante saltata.")
            return WriteOutcome.Duplicate
        }

        val record = MemoryRecord(
            id = Text.nodeId(), timestamp = Text.isoNow(), sourceAgent = sourceAgent, layer = layer, content = content,
            confidence = 1.0, ttl = 86400L * 30, supersededBy = null, validationStatus = validationStatus,
            contextHash = Text.stableHash(content), criticality = criticality, goalId = goalId, taskId = taskId,
            lastAccessMs = clock.nowMs(), accessCount = 0
        )
        synchronized(lock) {
            val index = records.size
            tx?.logModification("INSERT", layer, record.id, content, index)
            records.add(record)
            vectors.add(newVec)
        }
        try {
            persist()
        } catch (e: Exception) {
            CoreLog.e("🚨 [FAIL-CRITICAL] Fallimento nel consolidamento dell'engramma: ${e.message}")
            throw e
        }
        CoreLog.i("💾 [MEMORIA] Nodo '${record.id}' ($validationStatus) sincronizzato su disco, ${size()} nodi.")
        return WriteOutcome.Written(record)
    }

    /** Rimuove i nodi con questi id (righe di matrice incluse). Non salva: chiamare persist(). */
    fun removeByIds(ids: Set<String>): Int = synchronized(lock) {
        var removed = 0
        for (i in records.indices.reversed()) {
            if (records[i].id in ids) {
                records.removeAt(i)
                vectors.removeAt(i)
                removed++
            }
        }
        removed
    }

    fun insertRestored(record: MemoryRecord, vector: FloatArray, index: Int) = synchronized(lock) {
        val at = index.coerceIn(0, records.size)
        records.add(at, record)
        vectors.add(at, if (vector.size == dim) vector else FloatArray(dim))
        Unit
    }

    /** Eliminazione manuale dall'interfaccia (fuori transazione). */
    fun deleteRecord(id: String): Boolean {
        val removed = removeByIds(setOf(id)) > 0
        if (removed) persist()
        return removed
    }

    /** Segna come consolidati gli episodici già riassunti a Sleep (restano in memoria, ma non vengono riletti). */
    fun markConsolidated(ids: Set<String>): Int {
        if (ids.isEmpty()) return 0
        val n = synchronized(lock) {
            var c = 0
            for (r in records) if (r.id in ids && !r.consolidated) { r.consolidated = true; c++ }
            c
        }
        if (n > 0) persist()
        return n
    }

    /** Svuota un layer (o tutta la memoria se null). Azione manuale dell'utente, fuori transazione. */
    fun clearLayer(layer: String?): Int {
        val n = synchronized(lock) {
            val ids = records.filter { layer == null || it.layer == layer }.map { it.id }.toSet()
            removeByIds(ids)
        }
        band = null
        if (n > 0) persist()
        return n
    }

    /** Un ricordo richiamato dalla risonanza viene rinforzato (riattivazione ippocampale). */
    fun reactivate(ids: Collection<String>, boost: Double) {
        if (ids.isEmpty()) return
        val set = ids.toSet()
        val now = clock.nowMs()
        synchronized(lock) {
            for (r in records) {
                if (r.id in set) {
                    r.lastAccessMs = now
                    r.accessCount += 1
                    r.confidence = (r.confidence + boost).coerceAtMost(1.0)
                }
            }
        }
    }

    /** Applica a confidence i nuovi valori X (usato dal lossy pruning). */
    fun updateConfidence(values: Map<String, Double>) = synchronized(lock) {
        for (r in records) values[r.id]?.let { r.confidence = it }
    }

    // ─── import / export / migrazione ───

    /** Importa un payload JSON della versione Python (lista di record): i nuovi nodi restano senza vettore finché non vengono indicizzati. */
    fun importPayload(json: String): Int {
        val parsed = Json.parse(json)
        val list = parsed.jList() ?: parsed.jMap()?.get("records").jList() ?: throw Json.JsonException("Atteso un array di record")
        var added = 0
        synchronized(lock) {
            val known = records.map { it.id }.toHashSet()
            for (item in list) {
                val rec = item.jMap()?.let { MemoryRecord.fromMap(it) } ?: continue
                if (rec.id in known) continue
                records.add(rec)
                vectors.add(FloatArray(dim))
                known.add(rec.id)
                added++
            }
        }
        if (added > 0) persist()
        return added
    }

    fun exportPayloadJson(): String = Json.stringify(synchronized(lock) { records.map { it.toMap() } }, pretty = true)

    /** Genera i vettori mancanti (nodi importati o dimensione cambiata). Si ferma se il servizio non risponde (quota). */
    suspend fun embedPending(limit: Int, progress: (done: Int, total: Int) -> Unit = { _, _ -> }): Int {
        val pendingIds = synchronized(lock) { records.indices.filter { Vec.isZero(vectors[it]) }.map { records[it].id } }
        val targets = pendingIds.take(limit)
        var done = 0
        var consecutiveFailures = 0
        for (chunk in targets.chunked(20)) {
            val texts = chunk.map { id -> synchronized(lock) { records.firstOrNull { it.id == id }?.content ?: "" } }
            val result = embedder.embedBatch(texts, EmbedTask.DOCUMENT)
            synchronized(lock) {
                for ((k, id) in chunk.withIndex()) {
                    val v = result.getOrNull(k)
                    if (v != null && v.size == dim) {
                        val i = records.indexOfFirst { it.id == id }
                        if (i >= 0) { vectors[i] = v; done++ }
                        consecutiveFailures = 0
                    } else consecutiveFailures++
                }
            }
            progress(done, targets.size)
            if (consecutiveFailures >= 3) break
        }
        if (done > 0) { band = null; persist() }
        return done
    }
}
