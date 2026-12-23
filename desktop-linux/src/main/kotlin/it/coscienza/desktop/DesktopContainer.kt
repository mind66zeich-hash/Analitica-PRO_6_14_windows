package it.coscienza.desktop

import it.coscienza.core.AppConfig
import it.coscienza.core.ConfigSchema
import it.coscienza.core.CoreAssembly
import it.coscienza.core.CoreLog
import it.coscienza.core.EngineEvent
import it.coscienza.core.JavaHttpTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Registro scorrevole degli ultimi messaggi del nucleo (scheda Stato). */
class LogBuffer {
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.ITALY)

    @Synchronized
    fun add(level: String, msg: String) {
        _lines.value = (_lines.value + "${fmt.format(Date())} ${level.take(1)} $msg").takeLast(MAX)
    }

    companion object { const val MAX = 400 }
}

/**
 * Contenitore della versione desktop: dati in ~/.local/share/coscienza-analitica (o COSCIENZA_DIR / primo argomento),
 * configurazione su file, chiavi in un file con permessi 600, cronologia e nucleo creato una sola volta.
 */
class DesktopContainer(val dataDir: File = defaultDir()) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Ambito dei pannelli: si annulla e si ricrea quando la finestra ricostruisce l'interfaccia (cambio di tema). */
    @Volatile var uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private set

    fun resetUiScope() {
        uiScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
    val keys = FileKeyStore(File(dataDir, "chiavi.json"))
    val log = LogBuffer()
    val chat = ChatStore(File(dataDir, "chat.json"))

    private val configFile = File(dataDir, "config.json")
    private val buildMutex = Mutex()
    /** Impostato da uno Sleep manuale: alla notifica «Sleep completato» la chat mostrata viene svuotata (una sola volta). */
    @Volatile var clearChatOnSleepNotice = false
    @Volatile private var assembly: CoreAssembly? = null
    @Volatile var config: AppConfig = loadConfig()
        private set
    @Volatile var foreground = true

    init {
        dataDir.mkdirs()
        CoreLog.sink = { level, msg -> log.add(level, msg); if (level != "INFO") System.err.println("[$level] $msg") }
    }

    /** Limiti termici da PC: il processore lavora normalmente a 45–70 °C, non a 40 °C come un telefono. */
    private fun applyDesktopDefaults(c: AppConfig): AppConfig {
        for ((path, v) in DESKTOP_THERMAL) c.set(path, v)
        return c
    }

    private fun loadConfig(): AppConfig {
        if (!configFile.exists()) return applyDesktopDefaults(AppConfig.defaults())
        return try {
            val saved = AppConfig.fromJson(configFile.readText(Charsets.UTF_8))
            val migrated = AppConfig.migrate(saved)
            if (migrated !== saved) {
                try { configFile.copyTo(File(dataDir, "config.v1.json"), overwrite = true) } catch (_: Exception) {}
                configFile.writeText(migrated.toJson(), Charsets.UTF_8)
            }
            migrated
        } catch (e: Exception) {
            try { configFile.copyTo(File(dataDir, "config.bad.json"), overwrite = true) } catch (_: Exception) {}
            applyDesktopDefaults(AppConfig.defaults())
        }
    }

    fun applyConfig(edited: AppConfig) {
        for (f in ConfigSchema.fields) config.set(f.path, edited.get(f.path))
        saveConfigFile()
    }

    fun resetConfig() {
        val d = applyDesktopDefaults(AppConfig.defaults())
        for (f in ConfigSchema.fields) config.set(f.path, d.get(f.path))
        for ((path, v) in DESKTOP_THERMAL) config.set(path, v)
        saveConfigFile()
    }

    private fun saveConfigFile() {
        dataDir.mkdirs()
        val tmp = File(configFile.path + ".tmp")
        tmp.writeText(config.toJson(), Charsets.UTF_8)
        if (!tmp.renameTo(configFile)) { configFile.delete(); tmp.renameTo(configFile) }
    }

    suspend fun core(): CoreAssembly {
        assembly?.let { return it }
        return buildMutex.withLock {
            assembly ?: withContext(Dispatchers.IO) {
                val asm = CoreAssembly(dataDir, config, JavaHttpTransport(), keys, LinuxInteroception(), scope = scope)
                asm.fileFlow.imageLoader = AwtImages
                asm.fileFlow.pdfEngine = PdfBoxEngine
                asm.fileFlow.decompilerEngine = JadxEngine(config)
                val rep = asm.boot()
                CoreLog.i("Avvio: ${rep.load.records} nodi, transazioni orfane annullate: ${rep.recoveredTransactions.size}, catena eventi ${if (rep.chain.valid) "valida" else "NON valida"}.")
                rep.load.warnings.forEach { CoreLog.w(it) }
                if (!rep.chain.valid) chat.add("error", "Il registro eventi non supera la verifica dell'impronta (riga ${rep.chain.firstBadLine}): possibile manomissione o file danneggiato.")
                scope.launch { asm.engine.events.collect { onEvent(it) } }
                assembly = asm
                asm
            }
        }
    }

    fun coreOrNull(): CoreAssembly? = assembly

    private fun onEvent(e: EngineEvent) {
        when (e) {
            is EngineEvent.Reply -> {
                chat.add(if (e.endogenous) "endogenous" else if (e.flagged) "flagged" else "agent", e.text, "${e.stateName} · T ${e.temperature} · ${e.modelHint}")
                if (e.endogenous && !foreground) desktopNotify("Coscienza", e.text.take(160))
            }
            is EngineEvent.Notice -> {
                if (e.kind == "sleep" && clearChatOnSleepNotice && e.text.startsWith("Sleep completato")) {
                    clearChatOnSleepNotice = false
                    chat.clear()
                }
                chat.add(if (e.kind == "error") "error" else "notice", e.text, e.kind)
            }
        }
    }

    /** Salva quote e memoria prima di chiudere. */
    fun shutdown() {
        try { assembly?.let { it.saveLimiterState(); it.memory.persist() } } catch (e: Exception) { System.err.println("Chiusura: ${e.message}") }
    }

    @Volatile private var trayIcon: java.awt.TrayIcon? = null

    /** Notifica di sistema: notify-send su Linux, area di notifica (SystemTray) su Windows e dove notify-send manca. */
    private fun desktopNotify(title: String, body: String) {
        if (!IS_WINDOWS) {
            try { ProcessBuilder("notify-send", title, body).redirectErrorStream(true).start(); return } catch (_: Exception) {}
        }
        try {
            if (!java.awt.SystemTray.isSupported()) return
            val icon = trayIcon ?: synchronized(this) {
                trayIcon ?: run {
                    val img = java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB)
                    val g = img.createGraphics()
                    g.color = java.awt.Color(0x3B, 0x6E, 0xA8); g.fillOval(1, 1, 14, 14); g.dispose()
                    java.awt.TrayIcon(img, "Coscienza Analitica").also { it.isImageAutoSize = true; java.awt.SystemTray.getSystemTray().add(it); trayIcon = it }
                }
            }
            icon.displayMessage(title, body, java.awt.TrayIcon.MessageType.INFO)
        } catch (_: Exception) {}
    }

    companion object {
        val DESKTOP_THERMAL = mapOf(
            "THERMAL_HOMEOSTASIS.max_gpu_temperature_limit" to 85.0,
            "THERMAL_HOMEOSTASIS.temp_baseline_c" to 45.0,
            "CONSISTENCY_VALIDATOR_SOGLIE.critical_gpu_temp_escalation" to 90.0
        )

        val IS_WINDOWS: Boolean = System.getProperty("os.name").orEmpty().lowercase().startsWith("windows")

        /** Linux: ~/.local/share/coscienza-analitica (o XDG_DATA_HOME). Windows: %APPDATA%\CoscienzaAnalitica. */
        fun defaultDir(): File {
            System.getenv("COSCIENZA_DIR")?.takeIf { it.isNotBlank() }?.let { return File(it) }
            if (IS_WINDOWS) {
                val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() } ?: File(System.getProperty("user.home"), "AppData\\Roaming").path
                return File(appData, "CoscienzaAnalitica")
            }
            val base = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: (System.getProperty("user.home") + "/.local/share")
            return File(base, "coscienza-analitica")
        }
    }
}
