package it.coscienza.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.util.Random

/**
 * Cablaggio di tutti i moduli del nucleo a partire da una cartella dati. Usato dall'app e dai test.
 * File nella cartella: stato.csn (memoria), eventi.jsonl (registro transazioni), copioni/, quote.json, casi.json (casi e memoria di sé), modifiche/ (copie di sicurezza dei file modificati).
 */
class CoreAssembly(
    val dir: File,
    val config: AppConfig,
    val http: HttpTransport,
    val keys: KeyProvider,
    val interoception: Interoception,
    val clock: Clock = RealClock,
    val scope: CoroutineScope? = null,
    providersOverride: Map<String, ModelProvider>? = null,
    embedderOverride: Embedder? = null,
    rng: Random = Random()
) {
    val limiter = ModelLimiter(clock)
    val providers: Map<String, ModelProvider> = providersOverride ?: mapOf(
        "gemini" to GeminiProvider(http),
        "groq" to GroqProvider(http),
        "local" to LocalProvider(http, config, clock)
    )
    val router = ModelRouter(config, providers, limiter, keys, clock)

    val embedder: Embedder = embedderOverride ?: if (config.str("EMBEDDING.provider", "gemini").trim().lowercase() == "local") LocalEmbedder(http, config) else run {
        val spec = router.chain(Procedure.EMBEDDING).firstOrNull()
            ?: router.models().values.firstOrNull { it.kind == "embedding" }
            ?: throw IllegalStateException("Nessun modello di embedding configurato")
        GeminiEmbedder(http, keys, limiter, spec, config.int("MEMORY_GEOMETRY.embedding_dim", 768))
    }

    val store = StateStore(File(dir, "stato.csn"))
    val memory = StratifiedContextMemory(config, store, embedder, clock, scope)
    val eventLog = EventLog(File(dir, "eventi.jsonl"))
    val tx = LsnTransactionManager(eventLog, clock)
    val validator = ConsistencyValidator(config)
    val reliability = ReliabilityTracker(config)
    val pruner = StochasticPruner(config, rng)
    val forager = WebForager(router, config, DuckSearch(http), DdgsSearch(http, config))
    val rss = RssReader(http, config, clock)
    val scriptsDir = File(dir, "copioni")
    private val limiterFile = File(dir, "quote.json")
    val caseBook = CaseBook(CaseStore(File(dir, "casi.json")), clock,
        config.int("CASES.relapse_window_days", 30).coerceAtLeast(1) * 24L * 3600 * 1000)
    val caseFlow = CaseFlow(config, caseBook, embedder, clock, rng)
    val fileFlow = FileFlow(config, dir, clock)

    val engine = ConsciousnessEngine(
        config, memory, tx, validator, interoception, router, forager, rss, embedder,
        reliability, pruner, clock, scriptsDir, rng, caseFlow, fileFlow
    )

    data class BootReport(val load: LoadReport, val recoveredTransactions: List<String>, val chain: EventLog.ChainReport)

    /** Avvio: carica lo stato, annulla le transazioni orfane, verifica la catena di hash, ripristina le quote d'uso. */
    fun boot(): BootReport {
        dir.mkdirs()
        val load = memory.load()
        try { caseBook.load() } catch (e: Exception) { CoreLog.w("Casi non caricati: ${e.message}") }
        caseFlow.activeCaseId = memory.getMeta("active_case").jStr()
        // cartella di progetto aperta nella sessione precedente
        memory.getMeta("project_root").jStr()?.let { root ->
            try { if (File(root).isDirectory) fileFlow.openProject(root) else CoreLog.w("Progetto non più presente: $root") }
            catch (e: Exception) { CoreLog.w("Progetto non riaperto: ${e.message}") }
        }
        // Embedder locale e vettori da rigenerare (modello cambiato o nodi importati): si rivettorizza da soli in background.
        if (embedder is LocalEmbedder && load.pendingEmbedding > 0 && scope != null) {
            scope.launch(Dispatchers.Default) {
                CoreLog.i("🔄 [EMBEDDING] Rivettorizzazione di ${load.pendingEmbedding} nodi con ${embedder.modelId}...")
                val done = try { memory.embedPending(Int.MAX_VALUE) } catch (e: Exception) { CoreLog.w("Rivettorizzazione interrotta: ${e.message}"); 0 }
                CoreLog.i("🔄 [EMBEDDING] Rivettorizzati $done nodi su ${load.pendingEmbedding}.")
            }
        }
        val recovered = tx.recoverOrphans(memory)
        val chain = eventLog.verify()
        if (!chain.valid) CoreLog.e("🚨 [BOOT] Catena di hash del registro eventi non valida alla riga ${chain.firstBadLine}.")
        try {
            if (limiterFile.exists()) limiter.importState(limiterFile.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            CoreLog.w("Quote non ripristinate: ${e.message}")
        }
        return BootReport(load, recovered, chain)
    }

    fun saveLimiterState() {
        try {
            limiterFile.writeText(limiter.exportState(), Charsets.UTF_8)
        } catch (e: Exception) {
            CoreLog.w("Quote non salvate: ${e.message}")
        }
    }
}
