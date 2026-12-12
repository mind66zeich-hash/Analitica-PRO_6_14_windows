package it.coscienza.core

import kotlinx.coroutines.CancellationException
import java.io.IOException
import kotlin.math.sqrt

/** Scoperta dei modelli offerti da un server locale (Ollama, llama.cpp, LM Studio e simili). */
object LocalDiscovery {
    fun normalizeType(raw: String): String = when (raw.trim().lowercase()) {
        "openai", "lmstudio", "lm studio" -> "openai"
        "llamacpp", "llama.cpp", "llama-cpp", "llama-server" -> "llamacpp"
        else -> "ollama"
    }

    class DiscoveryError(message: String) : Exception(message)

    /** Indirizzo da interrogare: Ollama /api/tags (senza /v1), gli altri /v1/models. */
    fun modelsUrl(serverType: String, baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        return if (normalizeType(serverType) == "ollama") base.removeSuffix("/v1").trimEnd('/') + "/api/tags"
        else if (base.endsWith("/v1")) "$base/models" else "$base/v1/models"
    }

    /** Elenco dei nomi dei modelli. Lancia DiscoveryError con un messaggio leggibile se il server non risponde. */
    suspend fun listModels(http: HttpTransport, serverType: String, baseUrl: String, timeoutMs: Int = 5000): List<String> {
        if (baseUrl.isBlank()) throw DiscoveryError("Indirizzo del server non impostato.")
        val url = try { modelsUrl(serverType, baseUrl).also { java.net.URI(it).toURL() } } catch (e: Exception) {
            throw DiscoveryError("Indirizzo non valido: $baseUrl")
        }
        val resp = try {
            http.request("GET", url, mapOf("Accept" to "application/json"), null, timeoutMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw DiscoveryError("Server non raggiungibile ($url): ${e.message ?: e.javaClass.simpleName}")
        }
        if (resp.code != 200) throw DiscoveryError("Il server ha risposto ${resp.code} a $url")
        val root = Json.parseOrNull(resp.body).jMap() ?: throw DiscoveryError("Risposta non valida da $url")
        val names = LinkedHashSet<String>()
        root["data"].jList()?.forEach { it.jMap()?.get("id").jStr()?.let(names::add) }               // OpenAI, llama.cpp, LM Studio
        root["models"].jList()?.forEach { m ->                                                       // Ollama (e llama.cpp recenti)
            val mm = m.jMap() ?: return@forEach
            (mm["name"].jStr() ?: mm["model"].jStr())?.let(names::add)
        }
        return names.filter { it.isNotBlank() }
    }

    /** Usa i campi (anche non ancora salvati) della configurazione: kind = "chat" (LOCAL_MODEL) o "embedding" (EMBEDDING). */
    suspend fun forConfig(http: HttpTransport, config: AppConfig, kind: String): List<String> =
        if (kind == "embedding") listModels(http, config.str("EMBEDDING.server_type", "llamacpp"), config.str("EMBEDDING.base_url", ""))
        else listModels(http, config.str("LOCAL_MODEL.server_type", "ollama"), config.str("LOCAL_MODEL.base_url", ""))
}

/**
 * Embedding da un server locale: llama.cpp (llama-server --embeddings) o server OpenAI (/v1/embeddings), oppure Ollama
 * (/api/embed). Con Nomic servono i prefissi «search_query: » e «search_document: », gli stessi della calibrazione
 * LTM-NUM-03 (nomic-v1.5-search-v1). I vettori sono rinormalizzati in L2; un vettore di dimensione diversa da
 * MEMORY_GEOMETRY.embedding_dim viene scartato (null) con un avviso.
 * L'identità (modelId) contiene modello e prefissi: cambiandoli la memoria viene rivettorizzata.
 */
class LocalEmbedder(private val http: HttpTransport, private val config: AppConfig) : Embedder {
    override val dim: Int get() = config.int("MEMORY_GEOMETRY.embedding_dim", 768)
    private val serverType get() = LocalDiscovery.normalizeType(config.str("EMBEDDING.server_type", "llamacpp"))
    private val model get() = config.str("EMBEDDING.model", "nomic-embed-text-v1.5").trim()
    private val queryPrefix get() = config.str("EMBEDDING.query_prefix", "search_query: ")
    private val documentPrefix get() = config.str("EMBEDDING.document_prefix", "search_document: ")
    private val maxChars get() = config.int("EMBEDDING.max_chars", 4000).coerceIn(200, 30000)
    private val timeoutMs get() = config.int("EMBEDDING.timeout_seconds", 60).coerceIn(5, 600) * 1000

    override val modelId: String get() = "local:$model|q=${queryPrefix.trim()}|d=${documentPrefix.trim()}"

    @Volatile private var warnedDim = false

    override suspend fun embed(text: String, task: EmbedTask): FloatArray? = embedBatch(listOf(text), task).firstOrNull()

    override suspend fun embedBatch(texts: List<String>, task: EmbedTask): List<FloatArray?> {
        val prefix = if (task == EmbedTask.QUERY) queryPrefix else documentPrefix
        val inputs = texts.map { prefix + Text.truncate(it, maxChars) }
        val out = ArrayList<FloatArray?>(texts.size)
        for (chunk in inputs.chunked(32)) {
            val batch = request(chunk)
            if (batch != null) { out.addAll(batch); continue }
            // un testo troppo lungo per il server fa fallire tutto il gruppo: si riprova uno alla volta
            if (chunk.size > 1) for (one in chunk) out.add(request(listOf(one))?.firstOrNull()) else out.add(null)
        }
        return out
    }

    private suspend fun request(inputs: List<String>): List<FloatArray?>? {
        val base = config.str("EMBEDDING.base_url", "").trim().trimEnd('/')
        if (base.isEmpty()) { CoreLog.w("⚠️ Embedding locale: indirizzo del server non impostato."); return null }
        val ollama = serverType == "ollama"
        val url = if (ollama) base.removeSuffix("/v1").trimEnd('/') + "/api/embed" else "$base/embeddings"
        val body = Json.stringify(mapOf("model" to model, "input" to inputs))
        val resp = try {
            http.request("POST", url, mapOf("Content-Type" to "application/json"), body, timeoutMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            CoreLog.w("⚠️ Embedding locale non raggiungibile ($url): ${e.message}")
            return null
        }
        if (resp.code != 200) {
            CoreLog.w("⚠️ Embedding locale: ${resp.code} ${Text.truncate(resp.body, 200)}")
            return null
        }
        val root = Json.parseOrNull(resp.body).jMap() ?: return null
        val raw: List<List<Any?>?> = if (ollama) root["embeddings"].jList()?.map { it.jList() } ?: return null
        else {
            val data = root["data"].jList()?.mapNotNull { it.jMap() } ?: return null
            data.sortedBy { it["index"].jInt() ?: 0 }.map { it["embedding"].jList() }
        }
        if (raw.size != inputs.size) return null
        return raw.map { v -> v?.let { toVector(it) } }
    }

    private fun toVector(values: List<Any?>): FloatArray? {
        if (values.size != dim) {
            if (!warnedDim) { warnedDim = true; CoreLog.w("⚠️ Embedding locale: il modello restituisce ${values.size} dimensioni, la memoria ne usa $dim (MEMORY_GEOMETRY.embedding_dim).") }
            return null
        }
        val v = FloatArray(dim) { (values[it].jDouble() ?: 0.0).toFloat() }
        var n = 0.0
        for (x in v) n += x * x
        n = sqrt(n)
        if (n <= 0.0 || n.isNaN()) return null
        for (i in v.indices) v[i] = (v[i] / n).toFloat()
        return v
    }
}
