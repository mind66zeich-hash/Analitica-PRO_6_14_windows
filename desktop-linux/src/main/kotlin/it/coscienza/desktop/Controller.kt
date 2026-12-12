package it.coscienza.desktop

import it.coscienza.core.AppConfig
import it.coscienza.core.CoreLog
import it.coscienza.core.CycleResult
import it.coscienza.core.EngineState
import it.coscienza.core.JavaHttpTransport
import it.coscienza.core.LocalDiscovery
import it.coscienza.core.MemoryRecord
import it.coscienza.core.ModelStats
import it.coscienza.core.Procedure
import it.coscienza.core.UsageSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class MemoryInfo(
    val total: Int = 0,
    val byLayer: Map<String, Int> = emptyMap(),
    val byStatus: Map<String, Int> = emptyMap(),
    val pendingEmbedding: Int = 0,
    val averageConfidence: Double = 0.0,
    val resonance: String = "",
    val records: List<MemoryRecord> = emptyList()
)

data class ModelRow(val id: String, val usage: UsageSnapshot, val stats: ModelStats, val hasKey: Boolean)

data class StatsSnapshot(
    val models: List<ModelRow> = emptyList(),
    val chains: Map<String, List<String>> = emptyMap(),
    val commits: Int = 0, val aborts: Int = 0, val rollbacks: Int = 0,
    val chainValid: Boolean = true, val chainEntries: Int = 0,
    val validatorExecutions: Int = 0, val contradictions: Int = 0, val instability: Double = 0.0
)

/** Logica dell'interfaccia (equivalente del MainViewModel Android), senza dipendenze dalla grafica. */
class Controller(val container: DesktopContainer) {
    private val scope = container.scope
    val chat = container.chat.messages
    val logLines = container.log.lines

    private val _engineState = MutableStateFlow<EngineState?>(null)
    val engineState: StateFlow<EngineState?> = _engineState
    private val _sending = MutableStateFlow(0)
    val sending: StateFlow<Int> = _sending
    private val _bootError = MutableStateFlow<String?>(null)
    val bootError: StateFlow<String?> = _bootError
    private val _memory = MutableStateFlow(MemoryInfo())
    val memory: StateFlow<MemoryInfo> = _memory
    private val _stats = MutableStateFlow(StatsSnapshot())
    val stats: StateFlow<StatsSnapshot> = _stats
    private val _toast = MutableStateFlow("")
    val toast: StateFlow<String> = _toast

    /** Copia di lavoro della configurazione (scheda Impostazioni). */
    var edit: AppConfig = container.config.copy()
        private set

    @Volatile private var lastActivity = System.currentTimeMillis()

    init {
        scope.launch {
            try {
                container.core().engine.state.collect { _engineState.value = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _bootError.value = "Avvio del nucleo non riuscito: ${e.message}"
                CoreLog.e("Avvio del nucleo non riuscito: ${e.message}")
            }
        }
        scope.launch { dmnLoop() }
    }

    private fun say(msg: String) { _toast.value = msg }

    // ─── chat ───

    fun send(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        lastActivity = System.currentTimeMillis()
        container.chat.add("user", t)
        if (t.lowercase() in setOf("dormi", "sleep", "vai in sleep")) container.clearChatOnSleepNotice = true
        scope.launch {
            _sending.value += 1
            try {
                val asm = container.core()
                val r = withContext(Dispatchers.Default) {
                    val res = asm.engine.processInteraction(t)
                    asm.saveLimiterState()
                    res
                }
                if (r is CycleResult.Failed) say(r.reason)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                container.clearChatOnSleepNotice = false
                container.chat.add("error", "Errore: ${e.message}")
            } finally {
                _sending.value -= 1
                lastActivity = System.currentTimeMillis()
            }
        }
    }

    fun sleepNow() = send("dormi")
    fun clearChat() = container.chat.clear()

    /** Default Mode Network: dopo il silenzio configurato, con la finestra aperta, un pensiero spontaneo. */
    private suspend fun dmnLoop() {
        while (true) {
            val cfg = container.config
            val timeoutMs = (cfg.dbl("DEFAULT_MODE_NETWORK.dmn_timeout_seconds", 800.0) * 1000).toLong().coerceAtLeast(30_000L)
            delay(10_000)
            if (System.currentTimeMillis() - lastActivity < timeoutMs) continue
            if (!cfg.bool("DEFAULT_MODE_NETWORK.enabled", true) || _sending.value > 0) continue
            try {
                val asm = container.core()
                lastActivity = System.currentTimeMillis()
                _sending.value += 1
                try {
                    asm.engine.thinkEndogenously()
                    asm.saveLimiterState()
                } finally {
                    _sending.value -= 1
                    lastActivity = System.currentTimeMillis()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CoreLog.w("DMN: ${e.message}")
            }
        }
    }

    // ─── memoria ───

    fun refreshMemory() {
        scope.launch {
            try {
                _memory.value = withContext(Dispatchers.IO) {
                    val m = container.core().memory
                    MemoryInfo(
                        m.size(), m.countsByLayer(), m.countsByStatus(), m.pendingEmbeddingCount(), m.averageConfidence(), m.resonanceInfo(),
                        m.records().sortedByDescending { it.timestamp }.take(1000)
                    )
                }
            } catch (e: Exception) { say("Memoria non leggibile: ${e.message}") }
        }
    }

    fun deleteRecord(id: String) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { container.core().memory.deleteRecord(id) }
            say(if (ok) "Nodo eliminato." else "Nodo non trovato.")
            refreshMemory()
        }
    }

    /** layer = null: tutta la memoria a lungo termine. */
    fun clearMemory(layer: String?) {
        scope.launch {
            val n = withContext(Dispatchers.IO) { container.core().memory.clearLayer(layer) }
            say("Eliminati $n nodi" + (layer?.let { " del livello «$it»" } ?: "") + ".")
            refreshMemory()
        }
    }

    fun embedPending() {
        scope.launch {
            try {
                val m = container.core().memory
                val total = m.pendingEmbeddingCount()
                if (total == 0) { say("Nessun nodo da vettorizzare."); return@launch }
                val done = withContext(Dispatchers.IO) {
                    val d = m.embedPending(200) { d, t -> say("Vettorizzazione $d/$t…") }
                    m.persist()
                    d
                }
                say("Vettorizzati $done nodi. Rimasti: ${m.pendingEmbeddingCount()}.")
            } catch (e: Exception) {
                say("Vettorizzazione interrotta: ${e.message}")
            } finally {
                refreshMemory()
            }
        }
    }

    fun exportMemory(file: File) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { file.writeText(container.core().memory.exportPayloadJson(), Charsets.UTF_8) }
                say("Memoria esportata in ${file.name}.")
            } catch (e: Exception) { say("Esportazione fallita: ${e.message}") }
        }
    }

    fun importMemory(file: File) {
        scope.launch {
            try {
                val added = withContext(Dispatchers.IO) {
                    val m = container.core().memory
                    val n = m.importPayload(file.readText(Charsets.UTF_8))
                    m.persist()
                    n
                }
                say("Importati $added nodi. Usa «Vettorizza» per renderli ricercabili.")
            } catch (e: Exception) { say("Importazione fallita: ${e.message}") }
            refreshMemory()
        }
    }

    // ─── statistiche e copioni ───

    fun refreshStats() {
        scope.launch {
            try {
                _stats.value = withContext(Dispatchers.IO) {
                    val asm = container.core()
                    val rs = asm.router.statsSnapshot()
                    val rows = asm.router.models().values.map { s ->
                        ModelRow(s.id, asm.limiter.usage(s.id), rs[s.id] ?: ModelStats(), s.provider == "local" || container.keys.has(s.provider))
                    }
                    val chain = asm.eventLog.verify()
                    StatsSnapshot(
                        rows, Procedure.values().associate { it.label to asm.router.chain(it).map { m -> m.id } },
                        asm.tx.commits, asm.tx.aborts, asm.tx.rollbacks, chain.valid, chain.entries,
                        asm.validator.executionCounts, asm.validator.metrics.contradictionCount, asm.validator.metrics.loopInstability
                    )
                }
            } catch (e: Exception) { say("Statistiche non disponibili: ${e.message}") }
        }
    }

    fun scripts(): List<File> =
        File(container.dataDir, "copioni").listFiles()?.filter { it.isFile }?.sortedByDescending { it.name }.orEmpty()

    // ─── impostazioni e chiavi ───

    fun setField(path: String, value: Any?) { edit.set(path, value) }

    fun resetEdit() { edit = container.config.copy() }

    fun saveSettings() {
        val embeddingChanged = container.config.str("EMBEDDING.provider", "gemini") != edit.str("EMBEDDING.provider", "gemini")
        container.applyConfig(edit)
        edit = container.config.copy()
        say(if (embeddingChanged) "Impostazioni salvate. Riavvia l'app per passare al nuovo modello di embedding: la memoria verrà rivettorizzata." else "Impostazioni salvate.")
    }

    /**
     * «Trova modelli»: chiede l'elenco al server locale con i valori della scheda (anche non ancora salvati).
     * kind = "chat" (Modello locale) o "embedding". La risposta arriva sul thread dell'interfaccia.
     */
    fun discoverModels(kind: String, done: (Result<List<String>>) -> Unit) {
        val snapshot = edit.copy()
        scope.launch {
            val r = runCatching { LocalDiscovery.forConfig(JavaHttpTransport(), snapshot, kind) }
            javax.swing.SwingUtilities.invokeLater { done(r) }
        }
    }

    fun restoreDefaults() {
        container.resetConfig()
        edit = container.config.copy()
        say("Valori predefiniti ripristinati.")
    }

    fun saveKey(provider: String, value: String) {
        try {
            container.keys.put(provider, value)
            say(if (value.isBlank()) "Chiave rimossa." else "Chiave salvata (file con permessi 600).")
        } catch (e: Exception) { say("Impossibile salvare la chiave: ${e.message}") }
    }
}
