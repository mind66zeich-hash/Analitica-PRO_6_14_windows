package it.coscienza.desktop

import it.coscienza.core.AppConfig
import it.coscienza.core.CoreLog
import it.coscienza.core.CycleResult
import it.coscienza.core.EngineState
import it.coscienza.core.JavaHttpTransport
import it.coscienza.core.LocalDiscovery
import it.coscienza.core.MemoryRecord
import it.coscienza.core.ModelStats
import it.coscienza.core.PendingChange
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

/** Riquadri della barra laterale: progetto, caso attivo, modello, memoria. */
data class SidebarInfo(
    val project: String? = null, val projectFiles: Int = 0,
    val caseId: String? = null, val caseTitle: String = "", val caseState: String = "", val caseDetail: String = "",
    val model: String = "", val modelDetail: String = "", val local: Boolean = false,
    val memoryNodes: Int = 0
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

    /** File scelti per il prossimo messaggio (pulsante Allega o trascinamento). */
    private val _attachments = MutableStateFlow<List<File>>(emptyList())
    val attachments: StateFlow<List<File>> = _attachments
    /** Modifiche proposte dal modello, in attesa di Applica / Scarta. */
    private val _pending = MutableStateFlow<List<PendingChange>>(emptyList())
    val pending: StateFlow<List<PendingChange>> = _pending
    private val _project = MutableStateFlow<String?>(null)
    val project: StateFlow<String?> = _project
    private val _sidebar = MutableStateFlow(SidebarInfo())
    val sidebar: StateFlow<SidebarInfo> = _sidebar

    /** Richieste dall'interfaccia (pulsanti del benvenuto, scheda modifiche), collegate dal pannello della chat. */
    var onAttachRequest: (() -> Unit)? = null
    var onProjectRequest: (() -> Unit)? = null
    var onReviewRequest: (() -> Unit)? = null
    /** Cambio di tema: la finestra ricrea i pannelli. */
    var onThemeChanged: (() -> Unit)? = null

    fun requestAttach() = onAttachRequest?.invoke()
    fun requestProject() = onProjectRequest?.invoke()
    fun reviewChanges() = onReviewRequest?.invoke()
    fun toastMessage(msg: String) = say(msg)

    /** Aggiorna i riquadri della barra laterale (dopo ogni messaggio, comando o salvataggio). */
    fun refreshSidebar() {
        scope.launch {
            try {
                val asm = container.core()
                val cfg = container.config
                val ff = asm.fileFlow
                val flow = asm.engine.cases
                val id = flow?.activeCaseId
                val case = id?.let { flow.book.get(it) }
                val local = cfg.bool("LOCAL_MODEL.enabled", false)
                val lastModel = container.chat.messages.value.lastOrNull { it.role == "agent" || it.role == "flagged" }?.meta?.split(" · ")?.lastOrNull().orEmpty()
                _sidebar.value = SidebarInfo(
                    project = ff.project?.name, projectFiles = ff.project?.files?.size ?: 0,
                    caseId = case?.id, caseTitle = case?.title.orEmpty(), caseState = case?.state?.label.orEmpty(),
                    caseDetail = listOfNotNull(case?.type, case?.strategy?.let { "strategia $it" }).joinToString(" · "),
                    model = if (local) cfg.str("LOCAL_MODEL.model", "") else lastModel.ifBlank { "Gemini / Groq" },
                    modelDetail = if (local) "Locale · " + cfg.str("LOCAL_MODEL.server_type", "") else "Cloud" + (if (lastModel.isNotBlank()) " · ultima risposta" else ""),
                    local = local,
                    memoryNodes = asm.memory.records().size
                )
            } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        }
    }

    /** Tema chiaro/scuro dalla barra laterale: si salva subito nella configurazione. */
    fun toggleTheme() {
        val dark = Theme.p.dark
        container.config.set("APPEARANCE.theme", if (dark) "chiaro" else "scuro")
        edit.set("APPEARANCE.theme", if (dark) "chiaro" else "scuro")
        container.applyConfig(container.config)
        onThemeChanged?.invoke()
    }

    /** true se la scheda Impostazioni ha modifiche non salvate. */
    fun isDirty(): Boolean = edit.toJson(false) != container.config.toJson(false)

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
        scope.launch {
            try {
                val ff = container.core().fileFlow
                launch { ff.pending.collect { _pending.value = it } }
                ff.projectName.collect { _project.value = it; refreshSidebar() }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {}
        }
        scope.launch { dmnLoop() }
    }

    private fun say(msg: String) { _toast.value = msg }

    // ─── chat ───

    fun addAttachments(files: List<File>) {
        val dirs = files.filter { it.isDirectory }
        if (dirs.isNotEmpty()) openProject(dirs.first())
        val add = files.filter { it.isFile }
        if (add.isEmpty()) return
        _attachments.value = (_attachments.value + add).distinctBy { it.absolutePath }.take(20)
    }

    fun removeAttachment(f: File) { _attachments.value = _attachments.value.filter { it != f } }
    fun clearAttachments() { _attachments.value = emptyList() }

    fun openProject(dir: File) = send("apri progetto ${dir.absolutePath}")

    /** Comandi sui file dai pulsanti (Applica / Scarta / Annulla): esito in chat, senza chiamare il modello. */
    fun fileCommand(cmd: String) {
        scope.launch {
            try {
                val out = withContext(Dispatchers.Default) { container.core().engine.fileCommand(cmd) } ?: return@launch
                container.chat.add("agent", out, "file")
                refreshSidebar()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                container.chat.add("error", "Errore: ${e.message}")
            }
        }
    }

    fun send(text: String) {
        val files = _attachments.value
        val t = text.trim().ifEmpty { if (files.isNotEmpty()) "Analizza questi file." else "" }
        if (t.isEmpty()) return
        _attachments.value = emptyList()
        lastActivity = System.currentTimeMillis()
        container.chat.add("user", if (files.isEmpty()) t else t + "\nAllegati: " + files.joinToString(", ") { it.name })
        if (t.lowercase() in setOf("dormi", "sleep", "vai in sleep")) container.clearChatOnSleepNotice = true
        scope.launch {
            _sending.value += 1
            try {
                val asm = container.core()
                val r = withContext(Dispatchers.Default) {
                    val atts = if (files.isEmpty()) emptyList() else asm.fileFlow.attach(files)
                    atts.filter { !it.ok || it.truncated }.forEach {
                        say(if (!it.ok) "${it.name}: ${it.note}" else "${it.name}: troppo lungo, inviata solo la prima parte")
                    }
                    val res = asm.engine.processInteraction(t, attachments = atts.filter { it.ok })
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
                refreshSidebar()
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
        val themeChanged = container.config.str("APPEARANCE.theme", "chiaro") != edit.str("APPEARANCE.theme", "chiaro")
        container.applyConfig(edit)
        edit = container.config.copy()
        refreshSidebar()
        if (themeChanged) onThemeChanged?.invoke()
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
