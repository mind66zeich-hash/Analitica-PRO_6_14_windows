package it.coscienza.app

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import it.coscienza.core.AppConfig
import it.coscienza.core.CoreLog
import it.coscienza.core.CycleResult
import it.coscienza.core.EngineState
import it.coscienza.core.JavaHttpTransport
import it.coscienza.core.LocalDiscovery
import it.coscienza.core.LicenseStatus
import it.coscienza.core.MemoryRecord
import it.coscienza.core.ModelStats
import it.coscienza.core.Procedure
import it.coscienza.core.UsageSnapshot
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
    val commits: Int = 0,
    val aborts: Int = 0,
    val rollbacks: Int = 0,
    val chainValid: Boolean = true,
    val chainEntries: Int = 0,
    val driftSeries: List<Double> = emptyList(),
    val validatorExecutions: Int = 0,
    val contradictions: Int = 0,
    val instability: Double = 0.0
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    val container: AppContainer = (app as CoscienzaApp).container

    val chat = container.chat.messages
    val logLines = container.log.lines

    private val _engineState = MutableStateFlow<EngineState?>(null)
    val engineState: StateFlow<EngineState?> = _engineState
    private val _sending = MutableStateFlow(0)
    val sending: StateFlow<Int> = _sending
    private val _license = MutableStateFlow(container.licenseStatus())
    val license: StateFlow<LicenseStatus> = _license
    private val _bootError = MutableStateFlow<String?>(null)
    val bootError: StateFlow<String?> = _bootError

    private val _memory = MutableStateFlow(MemoryInfo())
    val memory: StateFlow<MemoryInfo> = _memory
    private val _stats = MutableStateFlow(StatsSnapshot())
    val stats: StateFlow<StatsSnapshot> = _stats
    private val _scripts = MutableStateFlow<List<File>>(emptyList())
    val scripts: StateFlow<List<File>> = _scripts
    private val _toast = MutableStateFlow<String?>(null)
    val toast: StateFlow<String?> = _toast
    private val _embedProgress = MutableStateFlow<String?>(null)
    val embedProgress: StateFlow<String?> = _embedProgress

    /** Copia di lavoro della configurazione (schermata Impostazioni). */
    var edit: AppConfig = container.config.copy()
        private set
    private val _editVersion = MutableStateFlow(0)
    val editVersion: StateFlow<Int> = _editVersion
    private val _keysVersion = MutableStateFlow(0)
    val keysVersion: StateFlow<Int> = _keysVersion

    @Volatile private var lastActivity = System.currentTimeMillis()

    init {
        viewModelScope.launch {
            try {
                val asm = container.core()
                asm.engine.state.collect { _engineState.value = it }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _bootError.value = "Avvio del nucleo non riuscito: ${e.message}"
                CoreLog.e("Avvio del nucleo non riuscito: ${e.message}")
            }
        }
        viewModelScope.launch { dmnLoop() }
        // precarica le chiavi (decifratura Keystore) fuori dal thread principale
        viewModelScope.launch(Dispatchers.IO) {
            try { container.secrets.has("gemini"); container.secrets.has("groq") } catch (_: Exception) {}
        }
    }

    fun toastShown() { _toast.value = null }
    private fun say(msg: String) { _toast.value = msg }

    // ─── chat ───

    fun send(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        lastActivity = System.currentTimeMillis()
        container.chat.add("user", t)
        // Sleep manuale (pulsante o «dormi» scritto): a fine consolidamento la chat mostrata viene svuotata.
        val manualSleep = t.lowercase() in setOf("dormi", "sleep", "vai in sleep")
        if (manualSleep) container.clearChatOnSleepNotice = true
        viewModelScope.launch {
            _sending.value += 1
            try {
                val asm = container.core()
                val r = withContext(Dispatchers.Default) {
                    val res = asm.engine.processInteraction(t)
                    asm.saveLimiterState()
                    res
                }
                if (r is CycleResult.Failed) say(r.reason)
            } catch (e: kotlinx.coroutines.CancellationException) {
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

    /** layer = null: tutta la memoria a lungo termine. */
    fun clearMemory(layer: String?) {
        viewModelScope.launch {
            val n = withContext(Dispatchers.IO) { container.core().memory.clearLayer(layer) }
            say("Eliminati $n nodi" + (layer?.let { " del livello «$it»" } ?: "") + ".")
            refreshMemory()
        }
    }

    /** Default Mode Network in primo piano: dopo il silenzio configurato, un pensiero spontaneo. */
    private suspend fun dmnLoop() {
        while (true) {
            val cfg = container.config
            val timeoutMs = (cfg.dbl("DEFAULT_MODE_NETWORK.dmn_timeout_seconds", 800.0) * 1000).toLong().coerceAtLeast(30_000L)
            delay(10_000)
            val idle = System.currentTimeMillis() - lastActivity
            if (idle < timeoutMs) continue
            if (!cfg.bool("DEFAULT_MODE_NETWORK.enabled", true) || !container.foreground.value || _sending.value > 0) continue
            if (_license.value !is LicenseStatus.Activated) continue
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
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                CoreLog.w("DMN: ${e.message}")
            }
        }
    }

    // ─── licenza ───

    fun activate(key: String) {
        _license.value = container.licenseStatus(key)
    }

    // ─── memoria ───

    fun refreshMemory() {
        viewModelScope.launch {
            val info = withContext(Dispatchers.IO) {
                val m = container.core().memory
                MemoryInfo(
                    total = m.size(), byLayer = m.countsByLayer(), byStatus = m.countsByStatus(), pendingEmbedding = m.pendingEmbeddingCount(),
                    averageConfidence = m.averageConfidence(), resonance = m.resonanceInfo(),
                    records = m.records().sortedByDescending { it.timestamp }.take(400)
                )
            }
            _memory.value = info
        }
    }

    fun deleteRecord(id: String) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { container.core().memory.deleteRecord(id) }
            say(if (ok) "Nodo eliminato." else "Nodo non trovato.")
            refreshMemory()
        }
    }

    fun embedPending() {
        viewModelScope.launch {
            try {
                val m = container.core().memory
                val total = m.pendingEmbeddingCount()
                if (total == 0) { say("Nessun nodo da vettorizzare."); return@launch }
                _embedProgress.value = "0/$total"
                val done = withContext(Dispatchers.IO) {
                    val d = m.embedPending(200) { d, t -> _embedProgress.value = "$d/$t" }
                    m.persist()
                    d
                }
                say("Vettorizzati $done nodi. Rimasti: ${m.pendingEmbeddingCount()} (le quote gratuite possono richiedere più passaggi).")
            } catch (e: Exception) {
                say("Vettorizzazione interrotta: ${e.message}")
            } finally {
                _embedProgress.value = null
                refreshMemory()
            }
        }
    }

    fun exportMemory(uri: Uri) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val json = container.core().memory.exportPayloadJson()
                    getApplication<Application>().contentResolver.openOutputStream(uri, "wt")!!.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                }
                say("Memoria esportata.")
            } catch (e: Exception) {
                say("Esportazione fallita: ${e.message}")
            }
        }
    }

    /** Importa un payload JSON (anche quello della versione Python): i nodi senza vettore vengono vettorizzati in seguito. */
    fun importMemory(uri: Uri) {
        viewModelScope.launch {
            try {
                val added = withContext(Dispatchers.IO) {
                    val text = getApplication<Application>().contentResolver.openInputStream(uri)!!.use { String(it.readBytes(), Charsets.UTF_8) }
                    val m = container.core().memory
                    val n = m.importPayload(text)
                    m.persist()
                    n
                }
                say("Importati $added nodi. Usa «Vettorizza» per renderli ricercabili.")
            } catch (e: Exception) {
                say("Importazione fallita: ${e.message}")
            }
            refreshMemory()
        }
    }

    // ─── statistiche ───

    fun refreshStats() {
        viewModelScope.launch {
            val snap = withContext(Dispatchers.IO) {
                val asm = container.core()
                val specs = asm.router.models()
                val rs = asm.router.statsSnapshot()
                val rows = specs.values.map { s ->
                    ModelRow(s.id, asm.limiter.usage(s.id), rs[s.id] ?: ModelStats(), container.secrets.has(s.provider))
                }
                val chain = asm.eventLog.verify()
                StatsSnapshot(
                    models = rows,
                    chains = Procedure.values().associate { it.label to asm.router.chain(it).map { m -> m.id } },
                    commits = asm.tx.commits, aborts = asm.tx.aborts, rollbacks = asm.tx.rollbacks,
                    chainValid = chain.valid, chainEntries = chain.entries,
                    driftSeries = asm.reliability.driftSeries(),
                    validatorExecutions = asm.validator.executionCounts,
                    contradictions = asm.validator.metrics.contradictionCount,
                    instability = asm.validator.metrics.loopInstability
                )
            }
            _stats.value = snap
        }
    }

    // ─── copioni ───

    fun refreshScripts() {
        viewModelScope.launch {
            val files = withContext(Dispatchers.IO) {
                File(container.dataDir, "copioni").listFiles()?.filter { it.isFile }?.sortedByDescending { it.name }.orEmpty()
            }
            _scripts.value = files
        }
    }

    suspend fun readScript(f: File): String = withContext(Dispatchers.IO) { f.readText(Charsets.UTF_8) }

    fun deleteScript(f: File) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { f.delete() }
            refreshScripts()
        }
    }

    // ─── impostazioni ───

    /** Non incrementa la versione: i campi mantengono il proprio testo mentre si digita. */
    fun setField(path: String, value: Any?) {
        edit.set(path, value)
    }

    fun resetEdit() {
        edit = container.config.copy()
        _editVersion.value += 1
    }

    fun saveSettings() {
        val embeddingChanged = container.config.str("EMBEDDING.provider", "gemini") != edit.str("EMBEDDING.provider", "gemini")
        container.applyConfig(edit)
        edit = container.config.copy()
        _editVersion.value += 1
        say(if (embeddingChanged) "Impostazioni salvate. Chiudi e riapri l'app per passare al nuovo modello di embedding." else "Impostazioni salvate.")
    }

    /** «Trova modelli»: elenco dal server locale con i valori della scheda (anche non ancora salvati). kind = "chat" o "embedding". */
    suspend fun discoverModels(kind: String): Result<List<String>> {
        val snapshot = edit.copy()
        return runCatching { LocalDiscovery.forConfig(JavaHttpTransport(), snapshot, kind) }
    }

    fun restoreDefaults() {
        container.resetConfig()
        edit = container.config.copy()
        _editVersion.value += 1
        say("Valori predefiniti ripristinati.")
    }

    fun saveKey(provider: String, value: String) {
        try {
            container.secrets.put(provider, value)
            _keysVersion.value += 1
            say(if (value.isBlank()) "Chiave rimossa." else "Chiave salvata (cifrata).")
        } catch (e: Exception) {
            say("Impossibile salvare la chiave: ${e.message}")
        }
    }

    fun hasKey(provider: String): Boolean = container.secrets.has(provider)
}
