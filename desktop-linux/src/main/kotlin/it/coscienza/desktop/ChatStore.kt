package it.coscienza.desktop

import it.coscienza.core.CoreLog
import it.coscienza.core.Json
import it.coscienza.core.jBool
import it.coscienza.core.jList
import it.coscienza.core.jLong
import it.coscienza.core.jMap
import it.coscienza.core.jStr
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/** role: user | agent | flagged | endogenous | notice | error */
data class UiMessage(val id: Long, val role: String, val text: String, val ts: Long, val meta: String = "")

/** Cronologia della chat, su file JSON (scrittura atomica). Condivisa tra interfaccia e lavoro in background. */
class ChatStore(private val file: File) {
    private val _messages = MutableStateFlow<List<UiMessage>>(emptyList())
    val messages: StateFlow<List<UiMessage>> = _messages
    private var nextId = 1L

    init {
        try {
            if (file.exists()) {
                val list = Json.parse(file.readText(Charsets.UTF_8)).jList().orEmpty().mapNotNull { m ->
                    val mm = m.jMap() ?: return@mapNotNull null
                    UiMessage(mm["id"].jLong() ?: return@mapNotNull null, mm["role"].jStr() ?: "notice", mm["text"].jStr() ?: "", mm["ts"].jLong() ?: 0L, mm["meta"].jStr() ?: "")
                }
                _messages.value = list
                nextId = (list.maxOfOrNull { it.id } ?: 0L) + 1
            }
        } catch (e: Exception) {
            CoreLog.w("Cronologia chat non leggibile: ${e.message}")
        }
    }

    @Synchronized
    fun add(role: String, text: String, meta: String = "") {
        val list = (_messages.value + UiMessage(nextId++, role, text, System.currentTimeMillis(), meta)).takeLast(MAX)
        _messages.value = list
        save(list)
    }

    @Synchronized
    fun clear() {
        _messages.value = emptyList()
        save(emptyList())
    }

    // Scrittura su un thread dedicato: mai su quello dell'interfaccia (con 300 messaggi bloccava la UI).
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "chat-writer").apply { isDaemon = true } }
    @Volatile private var pending: List<UiMessage>? = null

    private fun save(list: List<UiMessage>) {
        pending = list
        writer.execute { pending?.also { pending = null }?.let { saveNow(it) } }
    }

    private fun saveNow(list: List<UiMessage>) {
        try {
            val json = Json.stringify(list.map { linkedMapOf("id" to it.id, "role" to it.role, "text" to it.text, "ts" to it.ts, "meta" to it.meta) })
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        } catch (e: Exception) {
            CoreLog.w("Cronologia chat non salvata: ${e.message}")
        }
    }

    companion object {
        const val MAX = 300
    }
}
