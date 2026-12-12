package it.coscienza.app

import android.content.Context
import android.os.Build
import android.provider.Settings
import it.coscienza.core.AppConfig
import it.coscienza.core.ConfigSchema
import it.coscienza.core.CoreAssembly
import it.coscienza.core.CoreLog
import it.coscienza.core.EngineEvent
import it.coscienza.core.JavaHttpTransport
import it.coscienza.core.License
import it.coscienza.core.LicenseStatus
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

/** Registro scorrevole degli ultimi messaggi del nucleo (schermata Stato). */
class LogBuffer {
    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.ITALY)

    @Synchronized
    fun add(level: String, msg: String) {
        val line = "${fmt.format(Date())} ${level.take(1)} $msg"
        _lines.value = (_lines.value + line).takeLast(MAX)
    }

    companion object {
        const val MAX = 400
    }
}

/**
 * Contenitore dell'applicazione: configurazione su file, chiavi cifrate, cronologia, e il nucleo
 * (CoreAssembly) creato una sola volta per processo. Interfaccia e lavoro in background usano la stessa istanza,
 * quindi il mutex del motore serializza i cicli.
 */
class AppContainer(private val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val dataDir = File(context.filesDir, "coscienza").apply { mkdirs() }
    val secrets = SecretStore(context)
    val log = LogBuffer()
    val chat = ChatStore(File(dataDir, "chat.json"))
    val notifier = Notifier(context)

    private val configFile = File(dataDir, "config.json")
    private val licenseFile = File(dataDir, ".license.key")
    private val buildMutex = Mutex()
    /** Impostato da uno Sleep manuale: alla notifica «Sleep completato» la chat mostrata viene svuotata (una sola volta). */
    @Volatile var clearChatOnSleepNotice = false

    @Volatile private var assembly: CoreAssembly? = null
    @Volatile var config: AppConfig = loadConfig()
        private set

    private val _foreground = MutableStateFlow(false)
    val foreground: StateFlow<Boolean> = _foreground
    fun setForeground(v: Boolean) { _foreground.value = v }

    init {
        CoreLog.sink = { level, msg ->
            log.add(level, msg)
            when (level) {
                "ERROR" -> android.util.Log.e("Coscienza", msg)
                "WARN" -> android.util.Log.w("Coscienza", msg)
                else -> android.util.Log.i("Coscienza", msg)
            }
        }
    }

    private fun loadConfig(): AppConfig {
        if (!configFile.exists()) return AppConfig.defaults()
        return try {
            val saved = AppConfig.fromJson(configFile.readText(Charsets.UTF_8))
            val migrated = AppConfig.migrate(saved)
            if (migrated !== saved) {
                // nuova versione dei valori predefiniti: la vecchia configurazione resta come copia
                try { configFile.copyTo(File(dataDir, "config.v1.json"), overwrite = true) } catch (_: Exception) {}
                configFile.writeText(migrated.toJson(), Charsets.UTF_8)
            }
            migrated
        } catch (e: Exception) {
            // configurazione illeggibile: la si conserva come .bad e si riparte dai valori predefiniti
            try { configFile.copyTo(File(dataDir, "config.bad.json"), overwrite = true) } catch (_: Exception) {}
            AppConfig.defaults()
        }
    }

    /** Applica a `config` (oggetto vivo letto dal motore) i valori della copia modificata e li scrive su file. */
    fun applyConfig(edited: AppConfig) {
        for (f in ConfigSchema.fields) config.set(f.path, edited.get(f.path))
        config.set("SECURITY_REGULATION.LICENSE_KEY", edited.str("SECURITY_REGULATION.LICENSE_KEY", ""))
        saveConfigFile()
        DmnScheduler.apply(context, config)
    }

    fun resetConfig() {
        val d = AppConfig.defaults()
        for (f in ConfigSchema.fields) config.set(f.path, d.get(f.path))
        saveConfigFile()
        DmnScheduler.apply(context, config)
    }

    private fun saveConfigFile() {
        val tmp = File(configFile.path + ".tmp")
        tmp.writeText(config.toJson(), Charsets.UTF_8)
        if (!tmp.renameTo(configFile)) { configFile.delete(); tmp.renameTo(configFile) }
    }

    /** Nucleo pronto all'uso (avvio: carica lo stato, annulla transazioni orfane, verifica il registro). */
    suspend fun core(): CoreAssembly {
        assembly?.let { return it }
        return buildMutex.withLock {
            assembly ?: withContext(Dispatchers.IO) {
                val asm = CoreAssembly(
                    dir = dataDir, config = config, http = JavaHttpTransport(), keys = secrets,
                    interoception = AndroidInteroception(context), scope = scope
                )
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
                if (e.endogenous && !foreground.value) notifier.notifyThought(e.text)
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

    // ─── licenza ───

    private fun hardwareRaw(): String {
        val id = try { Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) } catch (_: Exception) { null } ?: "UNKNOWN"
        return id + Build.MANUFACTURER + Build.MODEL + Runtime.getRuntime().availableProcessors()
    }

    fun licenseStatus(enteredKey: String = ""): LicenseStatus {
        if (!BuildConfig.ENFORCE_LICENSE) return LicenseStatus.Activated("controllo disattivato in questa build")
        return License.check(licenseFile, hardwareRaw(), enteredKey.ifBlank { config.str("SECURITY_REGULATION.LICENSE_KEY", "") })
    }
}
