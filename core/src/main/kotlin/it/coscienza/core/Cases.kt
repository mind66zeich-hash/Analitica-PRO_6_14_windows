package it.coscienza.core

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Random
import kotlin.math.ln
import kotlin.math.sqrt

/*
 * Casi e memoria di sé.
 *
 * Un caso è un problema trattato come unità di lavoro: si apre, si analizza con una strategia, si verifica, si chiude
 * (o resta aperto) e può essere riaperto. La memoria di sé tiene, per ogni coppia tipo di problema × strategia,
 * quante volte la strategia ha funzionato DAVVERO: contano solo gli esiti verificati (test, esecuzione, conferma
 * dell'utente), non quello che il modello dichiara. Una riapertura entro la finestra di ricaduta trasforma un successo
 * in fallimento. La scelta della strategia usa il Thompson sampling sulla distribuzione Beta di ogni coppia.
 */

enum class CaseState(val label: String) {
    OPEN("aperto"), ANALYZING("in analisi"), VERIFYING("in verifica"),
    CLOSED("chiuso"), CLOSED_UNVERIFIED("chiuso non verificato"), REOPENED("riaperto");

    val isClosed: Boolean get() = this == CLOSED || this == CLOSED_UNVERIFIED
}

/** Come è stato verificato l'esito, in ordine di forza. NONE non conta come successo né come fallimento. */
enum class Verification(val label: String) {
    TESTS("test automatici"), RUN("esecuzione senza errori"), USER("conferma dell'utente"), NONE("nessuna verifica")
}

object ProblemTypes {
    val DEFAULT = listOf("logica", "concorrenza", "prestazioni", "configurazione", "dipendenze", "documento", "altro")
}

object Strategies {
    const val DIRECT = "diretta"
    const val DECOMPOSE = "scomposizione"
    const val MULTI_HYPOTHESIS = "ipotesi_multiple"
    const val RESEARCH = "ricerca_esterna"
    const val ASK_HUMAN = "chiedi_persona"

    /** Strategie che il sistema può scegliere da solo; chiedere a una persona è una decisione a parte (shouldAskHuman). */
    val AUTOMATIC = listOf(DIRECT, DECOMPOSE, MULTI_HYPOTHESIS, RESEARCH)
}

data class Hypothesis(
    val id: String,
    val text: String,
    val evidenceFor: MutableList<String> = ArrayList(),
    val evidenceAgainst: MutableList<String> = ArrayList(),
    /** aperta | confermata | scartata */
    var status: String = "aperta"
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "id" to id, "text" to text, "evidence_for" to evidenceFor, "evidence_against" to evidenceAgainst, "status" to status
    )

    companion object {
        fun fromMap(m: Map<String, Any?>): Hypothesis? {
            val id = m["id"].jStr() ?: return null
            return Hypothesis(
                id, m["text"].jStr() ?: "",
                m["evidence_for"].jList()?.mapNotNull { it.jStr() }?.toMutableList() ?: ArrayList(),
                m["evidence_against"].jList()?.mapNotNull { it.jStr() }?.toMutableList() ?: ArrayList(),
                m["status"].jStr() ?: "aperta"
            )
        }
    }
}

data class ProblemCase(
    val id: String,
    val project: String,
    val title: String,
    val description: String,
    var type: String,
    val files: List<String> = emptyList(),
    /** firma normalizzata dell'errore (vedi ErrorSignature), null se il problema non ha un messaggio d'errore */
    val errorSignature: String? = null,
    var state: CaseState = CaseState.OPEN,
    var strategy: String? = null,
    val hypotheses: MutableList<Hypothesis> = ArrayList(),
    var verification: Verification = Verification.NONE,
    var success: Boolean? = null,
    var outcome: String = "",
    val openedAtMs: Long,
    var closedAtMs: Long? = null,
    var reopenCount: Int = 0,
    /** id dei ricordi (episodici, eventi) nati durante il caso */
    val memoryIds: MutableList<String> = ArrayList(),
    var tokens: Long = 0,
    var durationMs: Long = 0
) {
    /** Testo usato per l'embedding e per il canale lessicale. */
    fun searchText(): String = buildString {
        append(title).append(". ").append(description)
        hypotheses.filter { it.status == "confermata" }.forEach { append(" ").append(it.text) }
        if (outcome.isNotBlank()) append(" ").append(outcome)
    }

    fun toMap(): Map<String, Any?> = linkedMapOf(
        "id" to id, "project" to project, "title" to title, "description" to description, "type" to type,
        "files" to files, "error_signature" to errorSignature, "state" to state.name, "strategy" to strategy,
        "hypotheses" to hypotheses.map { it.toMap() }, "verification" to verification.name, "success" to success,
        "outcome" to outcome, "opened_at_ms" to openedAtMs, "closed_at_ms" to closedAtMs, "reopen_count" to reopenCount,
        "memory_ids" to memoryIds, "tokens" to tokens, "duration_ms" to durationMs
    )

    companion object {
        fun fromMap(m: Map<String, Any?>): ProblemCase? {
            val id = m["id"].jStr() ?: return null
            return ProblemCase(
                id = id,
                project = m["project"].jStr() ?: "",
                title = m["title"].jStr() ?: "",
                description = m["description"].jStr() ?: "",
                type = m["type"].jStr() ?: "altro",
                files = m["files"].jList()?.mapNotNull { it.jStr() } ?: emptyList(),
                errorSignature = m["error_signature"].jStr(),
                state = runCatching { CaseState.valueOf(m["state"].jStr() ?: "OPEN") }.getOrDefault(CaseState.OPEN),
                strategy = m["strategy"].jStr(),
                hypotheses = m["hypotheses"].jList()?.mapNotNull { it.jMap()?.let(Hypothesis::fromMap) }?.toMutableList() ?: ArrayList(),
                verification = runCatching { Verification.valueOf(m["verification"].jStr() ?: "NONE") }.getOrDefault(Verification.NONE),
                success = m["success"].jBool(),
                outcome = m["outcome"].jStr() ?: "",
                openedAtMs = m["opened_at_ms"].jLong() ?: 0L,
                closedAtMs = m["closed_at_ms"].jLong(),
                reopenCount = m["reopen_count"].jInt() ?: 0,
                memoryIds = m["memory_ids"].jList()?.mapNotNull { it.jStr() }?.toMutableList() ?: ArrayList(),
                tokens = m["tokens"].jLong() ?: 0L,
                durationMs = m["duration_ms"].jLong() ?: 0L
            )
        }
    }
}

/**
 * Firma di un errore che non dipende da numeri di riga, indirizzi, percorsi o valori:
 * "NullPointerException at SaveManager.write(SaveManager.kt:118)" e la stessa eccezione alla riga 131 coincidono.
 */
object ErrorSignature {
    private val HEX = Regex("0x[0-9a-fA-F]+")
    private val QUOTED = Regex("\"[^\"]*\"|'[^']*'")
    private val PATH = Regex("(?:[A-Za-z]:)?(?:[\\\\/][^\\\\/\\s:()]+)+[\\\\/]([^\\\\/\\s:()]+)")
    private val NUM = Regex("\\d+")
    private val SPACES = Regex("\\s+")

    fun normalize(errorText: String?, maxLines: Int = 3): String? {
        if (errorText.isNullOrBlank()) return null
        val lines = errorText.lines().asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { line ->
                var l = HEX.replace(line, "#")
                l = QUOTED.replace(l, "\"\"")
                l = PATH.replace(l) { it.groupValues[1] }
                l = NUM.replace(l, "#")
                SPACES.replace(l, " ").lowercase()
            }
            .distinct()
            .take(maxLines)
            .toList()
        return if (lines.isEmpty()) null else lines.joinToString(" | ")
    }
}

/** Statistiche di una coppia tipo × strategia: Beta(α, β) con prior uniforme Beta(1, 1). */
data class StrategyStats(
    var alpha: Double = 1.0,
    var beta: Double = 1.0,
    var attempts: Int = 0,
    var verifiedSuccesses: Int = 0,
    var verifiedFailures: Int = 0,
    var relapses: Int = 0,
    var unverified: Int = 0,
    var tokensTotal: Long = 0,
    var durationMsTotal: Long = 0
) {
    val mean: Double get() = alpha / (alpha + beta)
    /** Deviazione standard della Beta: con pochi casi è grande, cioè il sistema "sa di non sapere". */
    val uncertainty: Double get() { val s = alpha + beta; return sqrt(alpha * beta / (s * s * (s + 1))) }
    val observations: Int get() = (alpha + beta - 2.0).toInt()
    val averageTokens: Long get() = if (attempts > 0) tokensTotal / attempts else 0

    fun toMap(): Map<String, Any?> = linkedMapOf(
        "alpha" to alpha, "beta" to beta, "attempts" to attempts, "verified_successes" to verifiedSuccesses,
        "verified_failures" to verifiedFailures, "relapses" to relapses, "unverified" to unverified,
        "tokens_total" to tokensTotal, "duration_ms_total" to durationMsTotal
    )

    companion object {
        fun fromMap(m: Map<String, Any?>) = StrategyStats(
            m["alpha"].jDouble() ?: 1.0, m["beta"].jDouble() ?: 1.0, m["attempts"].jInt() ?: 0,
            m["verified_successes"].jInt() ?: 0, m["verified_failures"].jInt() ?: 0, m["relapses"].jInt() ?: 0,
            m["unverified"].jInt() ?: 0, m["tokens_total"].jLong() ?: 0L, m["duration_ms_total"].jLong() ?: 0L
        )
    }
}

/** Memoria di sé: affidabilità misurata dagli esiti, per tipo di problema e strategia. */
class SelfModel(private val stats: MutableMap<String, StrategyStats> = LinkedHashMap()) {
    private fun key(type: String, strategy: String) = "$type|$strategy"

    fun stats(type: String, strategy: String): StrategyStats = stats.getOrPut(key(type, strategy)) { StrategyStats() }
    fun all(): Map<String, StrategyStats> = stats.toMap()

    fun recordOutcome(type: String, strategy: String, verification: Verification, success: Boolean, tokens: Long = 0, durationMs: Long = 0) {
        val s = stats(type, strategy)
        s.attempts++; s.tokensTotal += tokens; s.durationMsTotal += durationMs
        if (verification == Verification.NONE) { s.unverified++; return }
        if (success) { s.alpha += 1.0; s.verifiedSuccesses++ } else { s.beta += 1.0; s.verifiedFailures++ }
    }

    /** Il problema è tornato: il successo registrato non ha retto e diventa un fallimento. */
    fun recordRelapse(type: String, strategy: String) {
        val s = stats(type, strategy)
        if (s.alpha > 1.0) { s.alpha -= 1.0; s.verifiedSuccesses = (s.verifiedSuccesses - 1).coerceAtLeast(0) }
        s.beta += 1.0; s.relapses++
    }

    /** Thompson sampling: un campione da ogni Beta, vince il più alto. Con pochi dati esplora, con molti sfrutta. */
    fun chooseStrategy(type: String, rnd: Random, candidates: List<String> = Strategies.AUTOMATIC): String =
        candidates.maxByOrNull { val s = stats(type, it); BetaSampler.sample(s.alpha, s.beta, rnd) } ?: Strategies.DIRECT

    /**
     * Vale la pena chiedere a una persona: ci sono abbastanza esiti verificati su questo tipo di problema e nessuna
     * strategia automatica supera [threshold] di affidabilità media.
     */
    fun shouldAskHuman(type: String, minObservations: Int = 5, threshold: Double = 0.3): Boolean {
        val list = Strategies.AUTOMATIC.map { stats(type, it) }
        if (list.sumOf { it.observations } < minObservations) return false
        return list.maxOf { it.mean } < threshold
    }

    /** Riepilogo leggibile, dalla coppia più affidabile alla meno affidabile, solo per le coppie con esiti. */
    fun report(): List<String> = stats.entries
        .filter { it.value.observations > 0 || it.value.unverified > 0 }
        .sortedByDescending { it.value.mean }
        .map { (k, s) ->
            val (type, strategy) = k.split('|', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            "$type · $strategy: %.0f%% ± %.0f%% (%d verificati, %d ricadute, %d non verificati, ~%d token)"
                .format(s.mean * 100, s.uncertainty * 100, s.verifiedSuccesses + s.verifiedFailures, s.relapses, s.unverified, s.averageTokens)
        }

    fun toMap(): Map<String, Any?> = stats.mapValues { it.value.toMap() }

    companion object {
        fun fromMap(m: Map<String, Any?>?) = SelfModel(
            LinkedHashMap<String, StrategyStats>().apply { m?.forEach { (k, v) -> v.jMap()?.let { put(k, StrategyStats.fromMap(it)) } } }
        )
    }
}

/** Campionamento Beta(α, β) = X/(X+Y) con X ~ Gamma(α), Y ~ Gamma(β) (Marsaglia–Tsang). */
object BetaSampler {
    fun sample(alpha: Double, beta: Double, rnd: Random): Double {
        val x = gamma(alpha, rnd); val y = gamma(beta, rnd)
        return if (x + y > 0) x / (x + y) else 0.5
    }

    fun gamma(shape: Double, rnd: Random): Double {
        if (shape < 1.0) return gamma(shape + 1.0, rnd) * Math.pow(rnd.nextDouble(), 1.0 / shape)
        val d = shape - 1.0 / 3.0
        val c = 1.0 / sqrt(9.0 * d)
        while (true) {
            var x: Double
            var v: Double
            do { x = rnd.nextGaussian(); v = 1.0 + c * x } while (v <= 0)
            v = v * v * v
            val u = rnd.nextDouble()
            if (u < 1 - 0.0331 * x * x * x * x) return d * v
            if (ln(u) < 0.5 * x * x + d * (1 - v + ln(v))) return d * v
        }
    }
}

/** Archivio dei casi e della memoria di sé: un file JSON, scrittura atomica con copia .bak. */
class CaseStore(val file: File) {
    private val backup = File(file.path + ".bak")
    private val tmp = File(file.path + ".tmp")

    data class Loaded(val cases: List<ProblemCase>, val selfModel: SelfModel, val source: String,
                      val vectors: Map<String, FloatArray> = emptyMap(), val embedder: String = "")

    fun save(cases: List<ProblemCase>, selfModel: SelfModel, vectors: Map<String, FloatArray> = emptyMap(), embedder: String = "") {
        val bytes = Json.stringify(
            linkedMapOf(
                "version" to 1, "cases" to cases.map { it.toMap() }, "self_model" to selfModel.toMap(),
                "embedder" to embedder, "vectors" to vectors.mapValues { (_, v) -> v.map { it.toDouble() } }
            ), pretty = false
        ).toByteArray(Charsets.UTF_8)
        file.parentFile?.mkdirs()
        FileOutputStream(tmp).use { it.write(bytes); it.flush(); it.fd.sync() }
        if (file.exists()) Files.copy(file.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun load(): Loaded {
        for ((f, source) in listOf(file to "main", backup to "backup")) {
            if (!f.exists()) continue
            val root = runCatching { Json.parse(f.readText()).jMap() }.getOrNull() ?: continue
            val cases = root["cases"].jList()?.mapNotNull { it.jMap()?.let(ProblemCase::fromMap) } ?: continue
            val vectors = LinkedHashMap<String, FloatArray>()
            root["vectors"].jMap()?.forEach { (k, v) -> v.jList()?.let { l -> vectors[k] = FloatArray(l.size) { (l[it].jDouble() ?: 0.0).toFloat() } } }
            return Loaded(cases, SelfModel.fromMap(root["self_model"].jMap()), source, vectors, root["embedder"].jStr() ?: "")
        }
        return Loaded(emptyList(), SelfModel(), "none")
    }
}

/** Gestione dei casi: ciclo di vita, aggiornamento della memoria di sé, ricadute. Thread-safe. */
class CaseBook(
    private val store: CaseStore,
    private val clock: Clock = RealClock,
    /** una riapertura entro questa finestra dalla chiusura verificata conta come ricaduta */
    val relapseWindowMs: Long = 30L * 24 * 3600 * 1000
) {
    private val lock = Any()
    private val cases = ArrayList<ProblemCase>()
    private val vectors = LinkedHashMap<String, FloatArray>()
    private var embedderId = ""
    var selfModel = SelfModel(); private set
    private var seq = 0

    fun load(): String = synchronized(lock) {
        val l = store.load()
        cases.clear(); cases.addAll(l.cases); selfModel = l.selfModel
        vectors.clear(); vectors.putAll(l.vectors); embedderId = l.embedder
        seq = cases.mapNotNull { it.id.removePrefix("case_").toIntOrNull() }.maxOrNull() ?: cases.size
        l.source
    }

    private fun persist() = store.save(ArrayList(cases), selfModel, LinkedHashMap(vectors), embedderId)

    /** Vettore del testo del caso (per il richiamo dei casi simili). Cambiando modello di embedding i vecchi si scartano. */
    fun setVector(id: String, vector: FloatArray, embedder: String) = synchronized(lock) {
        if (embedder != embedderId) { vectors.clear(); embedderId = embedder }
        vectors[id] = vector; persist()
    }

    fun vector(id: String): FloatArray? = synchronized(lock) { vectors[id]?.copyOf() }

    /** Token e tempo spesi in un ciclo dedicato al caso. */
    fun addCost(id: String, tokens: Long, durationMs: Long) = mutate(id) { it.tokens += tokens; it.durationMs += durationMs }

    fun lastClosed(): ProblemCase? = synchronized(lock) { cases.filter { it.state.isClosed }.maxByOrNull { it.closedAtMs ?: 0L }?.copy() }

    fun all(): List<ProblemCase> = synchronized(lock) { cases.map { it.copy() } }
    fun get(id: String): ProblemCase? = synchronized(lock) { cases.firstOrNull { it.id == id }?.copy() }

    private fun mutate(id: String, block: (ProblemCase) -> Unit): ProblemCase = synchronized(lock) {
        val c = cases.firstOrNull { it.id == id } ?: throw IllegalArgumentException("caso inesistente: $id")
        block(c); persist(); c.copy()
    }

    fun open(project: String, title: String, description: String, type: String = "altro",
             files: List<String> = emptyList(), errorText: String? = null): ProblemCase = synchronized(lock) {
        seq++
        val c = ProblemCase(
            id = "case_%04d".format(seq), project = project, title = title, description = description,
            type = if (type in ProblemTypes.DEFAULT) type else "altro", files = files,
            errorSignature = ErrorSignature.normalize(errorText), openedAtMs = clock.nowMs()
        )
        cases.add(c); persist(); c.copy()
    }

    /**
     * Un caso chiuso con successo verificato, stesso progetto e stessa firma d'errore, chiuso da meno della finestra
     * di ricaduta: probabilmente il problema "risolto" è tornato. Il chiamante decide se riaprirlo.
     */
    fun relapseCandidate(project: String, errorText: String?): ProblemCase? {
        val sig = ErrorSignature.normalize(errorText) ?: return null
        val now = clock.nowMs()
        return synchronized(lock) {
            cases.filter { it.project == project && it.errorSignature == sig && it.state == CaseState.CLOSED && it.success == true }
                .filter { now - (it.closedAtMs ?: 0L) <= relapseWindowMs }
                .maxByOrNull { it.closedAtMs ?: 0L }?.copy()
        }
    }

    fun setType(id: String, type: String) = mutate(id) { it.type = if (type in ProblemTypes.DEFAULT) type else "altro" }

    fun startAnalysis(id: String, strategy: String) = mutate(id) { it.strategy = strategy; it.state = CaseState.ANALYZING }

    /** Strategia proposta dalla memoria di sé per il tipo del caso (Thompson sampling). */
    fun suggestStrategy(id: String, rnd: Random = Random()): String {
        val c = get(id) ?: throw IllegalArgumentException("caso inesistente: $id")
        return synchronized(lock) {
            if (selfModel.shouldAskHuman(c.type)) Strategies.ASK_HUMAN else selfModel.chooseStrategy(c.type, rnd)
        }
    }

    fun addHypothesis(id: String, text: String): Hypothesis {
        var h: Hypothesis? = null
        mutate(id) { c -> h = Hypothesis("h${c.hypotheses.size + 1}", text).also { c.hypotheses.add(it) } }
        return h!!
    }

    fun addEvidence(id: String, hypothesisId: String, evidence: String, supports: Boolean) = mutate(id) { c ->
        val h = c.hypotheses.firstOrNull { it.id == hypothesisId } ?: throw IllegalArgumentException("ipotesi inesistente: $hypothesisId")
        if (supports) h.evidenceFor.add(evidence) else h.evidenceAgainst.add(evidence)
    }

    fun resolveHypothesis(id: String, hypothesisId: String, confirmed: Boolean) = mutate(id) { c ->
        val h = c.hypotheses.firstOrNull { it.id == hypothesisId } ?: throw IllegalArgumentException("ipotesi inesistente: $hypothesisId")
        h.status = if (confirmed) "confermata" else "scartata"
        c.state = CaseState.VERIFYING
    }

    fun linkMemory(id: String, memoryId: String) = mutate(id) { if (memoryId !in it.memoryIds) it.memoryIds.add(memoryId) }

    /** Modifiche ai file applicate: il caso passa «in verifica» (la chiusura resta all'utente, con l'esito verificato). */
    fun markVerifying(id: String) = mutate(id) { c ->
        if (c.state == CaseState.OPEN || c.state == CaseState.ANALYZING || c.state == CaseState.REOPENED) c.state = CaseState.VERIFYING
    }

    /**
     * Chiude il caso. Con [verification] = NONE il caso è "chiuso non verificato" e la memoria di sé registra solo il
     * tentativo e il costo: un esito non verificato non rende una strategia più o meno affidabile.
     */
    fun close(id: String, verification: Verification, success: Boolean, outcome: String, tokens: Long = 0, durationMs: Long = 0) = mutate(id) { c ->
        c.verification = verification; c.success = success
        if (outcome.isNotBlank()) c.outcome = (c.outcome + "\n" + outcome).trim()
        c.tokens += tokens; c.durationMs += durationMs
        c.closedAtMs = clock.nowMs()
        c.state = if (verification == Verification.NONE) CaseState.CLOSED_UNVERIFIED else CaseState.CLOSED
        selfModel.recordOutcome(c.type, c.strategy ?: Strategies.DIRECT, verification, success, c.tokens, c.durationMs)
    }

    /** Riapre il caso; se era chiuso con successo verificato da meno della finestra di ricaduta, la strategia perde credito. */
    fun reopen(id: String, reason: String): Boolean {
        var relapse = false
        mutate(id) { c ->
            require(c.state.isClosed) { "il caso ${c.id} non è chiuso" }
            relapse = c.state == CaseState.CLOSED && c.success == true && clock.nowMs() - (c.closedAtMs ?: 0L) <= relapseWindowMs
            if (relapse) selfModel.recordRelapse(c.type, c.strategy ?: Strategies.DIRECT)
            c.state = CaseState.REOPENED; c.reopenCount++; c.success = null
            c.outcome = (c.outcome + "\n[riaperto] " + reason).trim()
        }
        return relapse
    }
}

/**
 * Richiamo dei casi passati simili: consenso spectral + lessicale (parametri calibrati su Nomic, LTM-NUM-03)
 * più un canale strutturale. Il canale strutturale c'è perché il Lab mostra che le parafrasi si ritrovano male con i
 * soli embedding (utilità 0,12–0,17 per tutti i metodi): lo stesso bug descritto con parole diverse va riconosciuto
 * dalla firma dell'errore e dai file coinvolti.
 */
object CaseRecall {
    data class Params(
        val consensus: Consensus.Params = Consensus.Params(pool = 5, poolZ = 2.0, lexMin = 0.1, strongZ = 4.0, abstainZ = 3.0, zMaxFraction = 0.75),
        val spectral: Spectral.Params = Spectral.Params(),
        val limit: Int = 5,
        /**
         * Con pochi casi nel progetto lo z non è stimabile o le soglie non sono raggiungibili (z ≤ √(n−1): con astensione 3,0
         * servono 17 casi). Allora passa un caso solo se condivide almeno smallScopeLexMin dei termini della domanda E il suo
         * punteggio semantico è entro smallScopeMargin dal migliore. Regola PROVVISORIA, non calibrata: i coseni assoluti
         * non si possono usare (con Nomic due testi qualsiasi hanno coseno 0,68–0,89).
         */
        val smallScopeLexMin: Double = 0.3,
        val smallScopeMargin: Double = 0.05,
        /** sovrapposizione minima dei file (Jaccard sui nomi) per il richiamo strutturale, insieme allo stesso tipo */
        val fileOverlap: Double = 0.5,
        /** una firma d'errore identica conta anche fra progetti diversi (stessa libreria, stesso errore) */
        val crossProjectSignature: Boolean = true
    )

    data class Hit(val case: ProblemCase, val score: Double, val reason: String)

    fun fileJaccard(a: List<String>, b: List<String>): Double {
        val sa = a.map { it.substringAfterLast('/').substringAfterLast('\\').lowercase() }.toSet()
        val sb = b.map { it.substringAfterLast('/').substringAfterLast('\\').lowercase() }.toSet()
        if (sa.isEmpty() || sb.isEmpty()) return 0.0
        return (sa intersect sb).size.toDouble() / (sa union sb).size
    }

    /**
     * @param query il nuovo caso (non ancora presente fra [cases], o escluso per id)
     * @param queryVector embedding di query.searchText()
     * @param vectors embedding di ogni caso di [cases], nello stesso ordine
     */
    fun similar(query: ProblemCase, queryVector: FloatArray, cases: List<ProblemCase>, vectors: List<FloatArray>, p: Params = Params()): List<Hit> {
        require(cases.size == vectors.size) { "casi e vettori disallineati" }
        val idx = cases.indices.filter { cases[it].id != query.id }
        val sameProject = idx.filter { cases[it].project == query.project }

        // canale strutturale
        val structural = LinkedHashMap<Int, String>()
        for (i in idx) {
            val c = cases[i]
            val sigMatch = query.errorSignature != null && c.errorSignature == query.errorSignature &&
                (c.project == query.project || p.crossProjectSignature)
            if (sigMatch) { structural[i] = "firma d'errore"; continue }
            if (c.project == query.project && c.type == query.type && fileJaccard(c.files, query.files) >= p.fileOverlap)
                structural[i] = "stesso tipo e stessi file"
        }

        // canale semantico + lessicale, nello scope del progetto
        val semantic = LinkedHashMap<Int, Double>()
        val reasons = HashMap<Int, String>()
        if (sameProject.isNotEmpty()) {
            val scores = Spectral.scores(queryVector, sameProject.map { vectors[it] }, p.spectral)
            val ids = sameProject.map { cases[it].id }
            val lex = Lexical.pool(query.searchText(), sameProject.map { cases[it].searchText() }, ids, p.consensus.pool)
            val zRule = Selection("zscore", p.consensus.poolZ, p.consensus.abstainZ, zMaxFraction = p.consensus.zMaxFraction)
            if (sameProject.size >= zRule.minCandidates && zRule.zAttainable(sameProject.size)) {
                val dec = Consensus.decide(scores, ids, lex, p.consensus)
                for (k in dec.chosen) {
                    semantic[sameProject[k]] = scores[k]
                    reasons[sameProject[k]] = if ((lex[k] ?: -1.0) >= p.consensus.lexMin) "consenso semantico + lessicale" else "semantico forte"
                }
            } else {
                val best = scores.maxOrNull() ?: 0.0
                for (k in sameProject.indices) if ((lex[k] ?: 0.0) >= p.smallScopeLexMin && scores[k] >= best - p.smallScopeMargin) {
                    semantic[sameProject[k]] = scores[k]; reasons[sameProject[k]] = "lessicale + semantico (pochi casi)"
                }
            }
        }

        val sig = structural.filterValues { it == "firma d'errore" }.keys
        val ordered = (structural.keys + semantic.keys).distinct().sortedWith(
            compareBy<Int>({ if (it in sig) 0 else if (it in structural) 1 else 2 }, { -(semantic[it] ?: 0.0) }, { cases[it].id })
        )
        return ordered.take(p.limit).map { i ->
            Hit(cases[i].copy(), semantic[i] ?: 0.0, listOfNotNull(structural[i], reasons[i]).joinToString(" + "))
        }
    }
}
