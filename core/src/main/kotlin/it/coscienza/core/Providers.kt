package it.coscienza.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.IOException
import kotlin.math.max
import kotlin.math.sqrt

enum class Effort(val key: String) { LOW("low"), MEDIUM("medium"), HIGH("high") }

/** Messaggio di chat; [images] solo per i messaggi dell'utente con immagini allegate (modelli che vedono le immagini). */
data class ChatMessage(val role: String, val content: String, val images: List<ImageData> = emptyList())

/** Formato OpenAI (llama.cpp, LM Studio, vLLM…): testo semplice, oppure testo + immagini come data URI. */
internal fun openAiContent(m: ChatMessage): Any =
    if (m.images.isEmpty()) m.content
    else listOf(mapOf("type" to "text", "text" to m.content)) +
        m.images.map { mapOf("type" to "image_url", "image_url" to mapOf("url" to it.dataUri())) }

/** Per i modelli che non vedono le immagini: il testo, con un avviso al posto delle immagini. */
internal fun textOnly(m: ChatMessage): String =
    if (m.images.isEmpty()) m.content
    else m.content + "\n\n[${m.images.size} immagini allegate (${m.images.joinToString(", ") { it.name }}) non visibili a questo modello: dillo all'utente.]"

data class ChatRequest(
    val messages: List<ChatMessage>,
    val temperature: Double? = null,
    val effort: Effort = Effort.MEDIUM,
    val maxOutputTokens: Int = 2048,
    val jsonMode: Boolean = false,
    val search: Boolean = false,
    val timeoutMs: Int = 120_000,
    /** Solo modello locale (Ollama): true/false accende/spegne il ragionamento; null = impostazione «Ragionamento nella risposta principale». */
    val think: Boolean? = null
)

data class WebSource(val title: String, val url: String)

data class ChatResult(
    val text: String,
    val promptTokens: Int,
    val completionTokens: Int,
    val totalTokens: Int,
    val modelId: String,
    val latencyMs: Long,
    val sources: List<WebSource> = emptyList()
)

data class ModelSpec(
    val id: String,
    val provider: String,
    val kind: String,
    val contextTokens: Int,
    val maxOutputTokens: Int,
    val supportsTemperature: Boolean,
    val supportsThinkingLevel: Boolean,
    val supportsReasoningEffort: Boolean,
    val nativeSearch: String,
    val limits: RateLimits
) {
    companion object {
        fun fromMap(m: Map<String, Any?>): ModelSpec? {
            val id = m["id"].jStr() ?: return null
            val provider = m["provider"].jStr() ?: return null
            return ModelSpec(
                id = id, provider = provider, kind = m["kind"].jStr() ?: "chat",
                contextTokens = m["context_tokens"].jInt() ?: 0,
                maxOutputTokens = m["max_output_tokens"].jInt() ?: 0,
                supportsTemperature = m["temperature"].jBool() ?: false,
                supportsThinkingLevel = m["thinking_level"].jBool() ?: false,
                supportsReasoningEffort = m["reasoning_effort"].jBool() ?: false,
                nativeSearch = m["search"].jStr() ?: "",
                limits = RateLimits(m["rpm"].jInt() ?: 0, m["rpd"].jInt() ?: 0, m["tpm"].jInt() ?: 0, m["tpd"].jInt() ?: 0)
            )
        }
    }
}

sealed class ProviderError(message: String) : Exception(message) {
    class RateLimited(val retryAfterMs: Long, message: String) : ProviderError(message)
    class Unavailable(val code: Int, message: String) : ProviderError(message)
    class BadRequest(val code: Int, message: String) : ProviderError(message)
    class TooLarge(message: String) : ProviderError(message)
    class Auth(message: String) : ProviderError(message)
    class Network(message: String) : ProviderError(message)
    class EmptyOutput(message: String) : ProviderError(message)
}

fun interface KeyProvider {
    fun key(provider: String): String?
}

interface ModelProvider {
    suspend fun chat(model: ModelSpec, request: ChatRequest, apiKey: String): ChatResult
}

private val RETRY_IN_BODY = Regex("(?i)try again in\\s+([0-9]+(?:\\.[0-9]+)?)\\s*(ms|s|m)\\b")
private val RETRY_DELAY_JSON = Regex("\"retryDelay\"\\s*:\\s*\"([0-9]+(?:\\.[0-9]+)?)s\"")

internal fun retryAfterMs(resp: HttpResponse): Long {
    resp.headers["retry-after"]?.toDoubleOrNull()?.let { return (it * 1000).toLong().coerceAtLeast(500L) }
    RETRY_IN_BODY.find(resp.body)?.let {
        val v = it.groupValues[1].toDouble()
        return when (it.groupValues[2].lowercase()) {
            "ms" -> v.toLong()
            "m" -> (v * 60_000).toLong()
            else -> (v * 1000).toLong()
        }.coerceAtLeast(500L)
    }
    RETRY_DELAY_JSON.find(resp.body)?.let { return (it.groupValues[1].toDouble() * 1000).toLong().coerceAtLeast(500L) }
    return 30_000L
}

private fun shortBody(body: String): String = body.replace(Regex("\\s+"), " ").take(300)

/** Gemini (Google AI Studio): generateContent, con ricerca Google integrata e livello di pensiero. */
class GeminiProvider(
    private val http: HttpTransport,
    private val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta"
) : ModelProvider {

    override suspend fun chat(model: ModelSpec, request: ChatRequest, apiKey: String): ChatResult {
        val body = buildBody(model, request)
        val started = System.currentTimeMillis()
        val resp = try {
            http.request(
                "POST", "$baseUrl/models/${model.id}:generateContent",
                mapOf("Content-Type" to "application/json", "x-goog-api-key" to apiKey), Json.stringify(body), request.timeoutMs
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ProviderError.Network("${model.id}: ${e.message ?: e.javaClass.simpleName}")
        }
        when (resp.code) {
            200 -> {}
            429 -> throw ProviderError.RateLimited(retryAfterMs(resp), "${model.id}: quota esaurita (429)")
            401, 403 -> throw ProviderError.Auth("${model.id}: chiave non valida o non autorizzata (${resp.code})")
            500, 502, 503, 504 -> throw ProviderError.Unavailable(resp.code, "${model.id}: servizio non disponibile (${resp.code})")
            else -> {
                if (resp.body.contains("API key not valid", ignoreCase = true)) throw ProviderError.Auth("${model.id}: chiave API non valida")
                throw ProviderError.BadRequest(resp.code, "${model.id}: ${resp.code} ${shortBody(resp.body)}")
            }
        }
        return parse(model, resp.body, System.currentTimeMillis() - started)
    }

    internal fun buildBody(model: ModelSpec, request: ChatRequest): Map<String, Any?> {
        val systemText = request.messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
        val contents = request.messages.filter { it.role != "system" }.map {
            mapOf("role" to if (it.role == "assistant") "model" else "user",
                "parts" to listOf(mapOf("text" to it.content)) + it.images.map { img -> mapOf("inlineData" to mapOf("mimeType" to img.mime, "data" to img.base64)) })
        }.ifEmpty { listOf(mapOf("role" to "user", "parts" to listOf(mapOf("text" to "."))) ) }

        val gen = LinkedHashMap<String, Any?>()
        // i token di pensiero rientrano nel tetto di uscita: si lascia margine perché la risposta visibile non venga tagliata
        gen["maxOutputTokens"] = max(request.maxOutputTokens, 8192)
        if (model.supportsThinkingLevel) gen["thinkingConfig"] = mapOf("thinkingLevel" to request.effort.key)
        if (model.supportsTemperature && request.temperature != null) gen["temperature"] = request.temperature
        if (request.jsonMode) gen["responseMimeType"] = "application/json"

        val body = LinkedHashMap<String, Any?>()
        if (systemText.isNotBlank()) body["systemInstruction"] = mapOf("parts" to listOf(mapOf("text" to systemText)))
        body["contents"] = contents
        body["generationConfig"] = gen
        if (request.search && model.nativeSearch == "google_search") body["tools"] = listOf(mapOf("google_search" to emptyMap<String, Any?>()))
        return body
    }

    internal fun parse(model: ModelSpec, text: String, latency: Long): ChatResult {
        val root = Json.parseOrNull(text).jMap() ?: throw ProviderError.EmptyOutput("${model.id}: risposta non JSON")
        root["promptFeedback"].jMap()?.get("blockReason").jStr()?.let {
            throw ProviderError.BadRequest(400, "${model.id}: richiesta bloccata ($it)")
        }
        val cand = root["candidates"].jList()?.firstOrNull().jMap()
        val parts = cand?.get("content").jMap()?.get("parts").jList().orEmpty()
        val out = StringBuilder()
        for (p in parts) {
            val pm = p.jMap() ?: continue
            if (pm["thought"].jBool() == true) continue
            pm["text"].jStr()?.let { out.append(it) }
        }
        val usage = root["usageMetadata"].jMap()
        val prompt = usage?.get("promptTokenCount").jInt() ?: 0
        val completion = (usage?.get("candidatesTokenCount").jInt() ?: 0) + (usage?.get("thoughtsTokenCount").jInt() ?: 0)
        val total = usage?.get("totalTokenCount").jInt() ?: (prompt + completion)
        val sources = ArrayList<WebSource>()
        cand?.get("groundingMetadata").jMap()?.get("groundingChunks").jList()?.forEach { c ->
            val web = c.jMap()?.get("web").jMap() ?: return@forEach
            val uri = web["uri"].jStr() ?: return@forEach
            sources.add(WebSource(web["title"].jStr() ?: uri, uri))
        }
        val result = Text.stripThink(out.toString())
        if (result.isBlank()) {
            val reason = cand?.get("finishReason").jStr() ?: "sconosciuto"
            throw ProviderError.EmptyOutput("${model.id}: nessun testo in uscita (finishReason=$reason)")
        }
        return ChatResult(result, prompt, completion, total, model.id, latency, sources)
    }
}

/** Groq: API compatibile OpenAI. Per i modelli gpt-oss: reasoning_effort e strumento browser_search. */
class GroqProvider(
    private val http: HttpTransport,
    private val baseUrl: String = "https://api.groq.com/openai/v1"
) : ModelProvider {

    override suspend fun chat(model: ModelSpec, request: ChatRequest, apiKey: String): ChatResult {
        return try {
            call(model, request, apiKey, minimal = false)
        } catch (e: ProviderError.BadRequest) {
            // un parametro opzionale non supportato dal modello: un solo nuovo tentativo senza opzioni
            if (e.code == 400 && looksLikeUnsupportedParam(e.message ?: "")) call(model, request, apiKey, minimal = true) else throw e
        }
    }

    private fun looksLikeUnsupportedParam(msg: String): Boolean {
        val l = msg.lowercase()
        return l.contains("reasoning_effort") || l.contains("temperature") || l.contains("response_format") ||
            l.contains("unsupported") || l.contains("not supported") || l.contains("unknown")
    }

    private suspend fun call(model: ModelSpec, request: ChatRequest, apiKey: String, minimal: Boolean): ChatResult {
        val started = System.currentTimeMillis()
        val resp = try {
            http.request(
                "POST", "$baseUrl/chat/completions",
                mapOf("Content-Type" to "application/json", "Authorization" to "Bearer $apiKey"),
                Json.stringify(buildBody(model, request, minimal)), request.timeoutMs
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw ProviderError.Network("${model.id}: ${e.message ?: e.javaClass.simpleName}")
        }
        when (resp.code) {
            200 -> {}
            429 -> throw ProviderError.RateLimited(retryAfterMs(resp), "${model.id}: limite raggiunto (429)")
            413 -> throw ProviderError.TooLarge("${model.id}: richiesta troppo grande (413)")
            401, 403 -> throw ProviderError.Auth("${model.id}: chiave non valida o non autorizzata (${resp.code})")
            500, 502, 503, 504 -> throw ProviderError.Unavailable(resp.code, "${model.id}: servizio non disponibile (${resp.code})")
            else -> throw ProviderError.BadRequest(resp.code, "${model.id}: ${resp.code} ${shortBody(resp.body)}")
        }
        return parse(model, resp.body, System.currentTimeMillis() - started)
    }

    internal fun buildBody(model: ModelSpec, request: ChatRequest, minimal: Boolean): Map<String, Any?> {
        val body = LinkedHashMap<String, Any?>()
        body["model"] = model.id
        body["messages"] = request.messages.map { mapOf("role" to it.role, "content" to textOnly(it)) }
        body["max_completion_tokens"] = request.maxOutputTokens
        body["stream"] = false
        if (!minimal) {
            if (model.supportsTemperature && request.temperature != null) body["temperature"] = request.temperature
            if (model.supportsReasoningEffort) body["reasoning_effort"] = request.effort.key
            if (request.jsonMode) body["response_format"] = mapOf("type" to "json_object")
        }
        if (request.search && model.nativeSearch == "browser_search") body["tools"] = listOf(mapOf("type" to "browser_search"))
        return body
    }

    internal fun parse(model: ModelSpec, text: String, latency: Long): ChatResult {
        val root = Json.parseOrNull(text).jMap() ?: throw ProviderError.EmptyOutput("${model.id}: risposta non JSON")
        val choice = root["choices"].jList()?.firstOrNull().jMap()
        val content = choice?.get("message").jMap()?.get("content").jStr().orEmpty()
        val usage = root["usage"].jMap()
        val prompt = usage?.get("prompt_tokens").jInt() ?: 0
        val completion = usage?.get("completion_tokens").jInt() ?: 0
        val total = usage?.get("total_tokens").jInt() ?: (prompt + completion)
        val result = Text.stripThink(content)
        if (result.isBlank()) {
            val reason = choice?.get("finish_reason").jStr() ?: "sconosciuto"
            throw ProviderError.EmptyOutput("${model.id}: nessun testo in uscita (finish_reason=$reason)")
        }
        return ChatResult(result, prompt, completion, total, model.id, latency)
    }
}

/**
 * Modello locale (Ollama, LM Studio, llama.cpp server...): API compatibile OpenAI su una rete locale.
 * Nessuna quota. Prima della richiesta verifica in 3 secondi che il server risponda (esito ricordato per 20 s per i
 * successi e 45 s per i fallimenti), così un PC spento non blocca la chat: il router passa subito al ripiego.
 */
class LocalProvider(
    private val http: HttpTransport,
    private val config: AppConfig,
    private val clock: Clock = RealClock,
    private val probe: suspend (host: String, port: Int, timeoutMs: Int) -> Boolean = ::tcpProbe
) : ModelProvider {

    @Volatile private var okUntil = 0L
    @Volatile private var downUntil = 0L

    /** ollama (API nativa) | openai (server compatibili OpenAI) | llamacpp (llama-server: OpenAI + chat_template_kwargs) */
    private val serverType get() = LocalDiscovery.normalizeType(config.str("LOCAL_MODEL.server_type", "ollama"))
    private val ollama get() = serverType == "ollama"

    override suspend fun chat(model: ModelSpec, request: ChatRequest, apiKey: String): ChatResult {
        val base = config.str("LOCAL_MODEL.base_url", "").trim().trimEnd('/')
        if (base.isEmpty()) throw ProviderError.Network("${model.id}: indirizzo del server locale non impostato")
        ensureReachable(model, base)
        return try {
            call(model, request, apiKey, base)
        } catch (e: ProviderError.EmptyOutput) {
            // testo vuoto per tetto di token raggiunto (tipico dei modelli che ragionano): un solo nuovo tentativo con più margine
            if (e.message?.contains("=length") != true) throw e
            val bigger = maxOf(request.maxOutputTokens * 3, 2048).coerceAtMost(8192)
            CoreLog.w("   [LOCALE] ${model.id}: tetto di token raggiunto senza testo: riprovo con $bigger token e senza ragionamento.")
            call(model, request.copy(maxOutputTokens = bigger, think = false), apiKey, base)
        }
    }

    private suspend fun call(model: ModelSpec, request: ChatRequest, apiKey: String, base: String): ChatResult {
        val timeoutMs = config.int("LOCAL_MODEL.timeout_seconds", 300).coerceIn(10, 3600) * 1000
        val started = clock.nowMs()
        val headers = LinkedHashMap<String, String>()
        headers["Content-Type"] = "application/json"
        if (apiKey.isNotBlank()) headers["Authorization"] = "Bearer $apiKey"
        val url = if (ollama) ollamaBase(base) + "/api/chat" else "$base/chat/completions"
        var withThink = ollama
        var resp = post(model, url, headers, if (ollama) buildOllamaBody(model, request, withThink) else buildBody(model, request, serverType == "llamacpp"), timeoutMs)
        if (ollama && resp.code == 400 && resp.body.contains("think", ignoreCase = true)) {
            // il modello non supporta il parametro «think»: nuovo tentativo senza
            withThink = false
            resp = post(model, url, headers, buildOllamaBody(model, request, false), timeoutMs)
        }
        if (resp.code != 200 && request.messages.any { it.images.isNotEmpty() } &&
            Regex("(?i)image|mmproj|multimodal|vision|clip").containsMatchIn(resp.body)) {
            throw ProviderError.BadRequest(resp.code, "${model.id}: il server locale non accetta immagini " +
                "(llama.cpp va avviato con --mmproj <file mmproj del modello>; con Ollama serve un modello vision). ${shortBody(resp.body)}")
        }
        when (resp.code) {
            200 -> {}
            404 -> throw ProviderError.BadRequest(404, "${model.id}: modello o indirizzo non trovato sul server locale (${shortBody(resp.body)})")
            401, 403 -> throw ProviderError.Auth("${model.id}: server locale: chiave non valida (${resp.code})")
            500, 502, 503, 504 -> throw ProviderError.Unavailable(resp.code, "${model.id}: server locale non disponibile (${resp.code}) ${shortBody(resp.body)}")
            else -> throw ProviderError.BadRequest(resp.code, "${model.id}: ${resp.code} ${shortBody(resp.body)}")
        }
        okUntil = clock.nowMs() + OK_MS
        val latency = clock.nowMs() - started
        return if (ollama) parseOllama(model, resp.body, latency) else parse(model, resp.body, latency)
    }

    private suspend fun post(model: ModelSpec, url: String, headers: Map<String, String>, body: Map<String, Any?>, timeoutMs: Int): HttpResponse =
        try {
            http.request("POST", url, headers, Json.stringify(body), timeoutMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            downUntil = clock.nowMs() + DOWN_MS
            throw ProviderError.Network("${model.id}: server locale: ${e.message ?: e.javaClass.simpleName}")
        }

    /** Con Ollama l'indirizzo si scrive senza /v1; se c'è, lo si toglie. */
    internal fun ollamaBase(base: String): String = base.trimEnd('/').removeSuffix("/v1").trimEnd('/')

    private suspend fun ensureReachable(model: ModelSpec, base: String) {
        val now = clock.nowMs()
        if (now < okUntil) return
        if (now < downUntil) throw ProviderError.Network("${model.id}: server locale non raggiungibile (nuovo tentativo tra ${(downUntil - now) / 1000}s)")
        val url = try { java.net.URI(base).toURL() } catch (e: Exception) {
            throw ProviderError.Network("${model.id}: indirizzo del server locale non valido")
        }
        val port = if (url.port > 0) url.port else url.defaultPort.takeIf { it > 0 } ?: 80
        val up = try { probe(url.host, port, 3000) } catch (e: CancellationException) { throw e } catch (e: Exception) { false }
        if (!up) {
            downUntil = now + DOWN_MS
            throw ProviderError.Network("${model.id}: server locale non raggiungibile (${url.host}:$port)")
        }
        okUntil = now + OK_MS
    }

    /** API nativa di Ollama (/api/chat): permette di spegnere il ragionamento (think) e di fissare contesto e tetto di uscita. */
    internal fun buildOllamaBody(model: ModelSpec, request: ChatRequest, withThink: Boolean): Map<String, Any?> {
        val body = LinkedHashMap<String, Any?>()
        body["model"] = model.id
        body["messages"] = request.messages.map {
            if (it.images.isEmpty()) mapOf("role" to it.role, "content" to it.content)
            else mapOf("role" to it.role, "content" to it.content, "images" to it.images.map { img -> img.base64 })
        }
        body["stream"] = false
        if (withThink) body["think"] = request.think ?: config.bool("LOCAL_MODEL.think_main", false)
        if (request.jsonMode) body["format"] = "json"
        val options = LinkedHashMap<String, Any?>()
        if (request.temperature != null) options["temperature"] = request.temperature
        options["num_predict"] = request.maxOutputTokens
        val numCtx = config.int("LOCAL_MODEL.num_ctx", 0)
        if (numCtx > 0) options["num_ctx"] = numCtx
        body["options"] = options
        return body
    }

    internal fun parseOllama(model: ModelSpec, text: String, latency: Long): ChatResult {
        val root = Json.parseOrNull(text).jMap() ?: throw ProviderError.EmptyOutput("${model.id}: risposta non JSON")
        root["error"].jStr()?.let { throw ProviderError.BadRequest(400, "${model.id}: $it") }
        val content = root["message"].jMap()?.get("content").jStr().orEmpty()
        val prompt = root["prompt_eval_count"].jInt() ?: 0
        val completion = root["eval_count"].jInt() ?: 0
        val result = Text.stripThink(content)
        if (result.isBlank()) {
            val reason = root["done_reason"].jStr() ?: "sconosciuto"
            throw ProviderError.EmptyOutput("${model.id}: nessun testo in uscita (done_reason=$reason)")
        }
        return ChatResult(result, prompt, completion, prompt + completion, model.id, latency)
    }

    internal fun buildBody(model: ModelSpec, request: ChatRequest, llamacpp: Boolean = false): Map<String, Any?> {
        val body = LinkedHashMap<String, Any?>()
        // llama-server: il ragionamento (Qwen 3.x/4) si accende o spegne per richiesta con chat_template_kwargs;
        // i sottomoduli chiedono think = false, la risposta principale segue «Ragionamento nella risposta principale».
        if (llamacpp) body["chat_template_kwargs"] = mapOf("enable_thinking" to (request.think ?: config.bool("LOCAL_MODEL.think_main", false)))
        body["model"] = model.id
        body["messages"] = request.messages.map { mapOf("role" to it.role, "content" to openAiContent(it)) }
        body["max_tokens"] = request.maxOutputTokens
        body["stream"] = false
        if (request.temperature != null) body["temperature"] = request.temperature
        if (request.jsonMode) body["response_format"] = mapOf("type" to "json_object")
        return body
    }

    internal fun parse(model: ModelSpec, text: String, latency: Long): ChatResult {
        val root = Json.parseOrNull(text).jMap() ?: throw ProviderError.EmptyOutput("${model.id}: risposta non JSON")
        val choice = root["choices"].jList()?.firstOrNull().jMap()
        val content = choice?.get("message").jMap()?.get("content").jStr().orEmpty()
        val usage = root["usage"].jMap()
        val prompt = usage?.get("prompt_tokens").jInt() ?: 0
        val completion = usage?.get("completion_tokens").jInt() ?: 0
        val total = usage?.get("total_tokens").jInt() ?: (prompt + completion)
        val result = Text.stripThink(content)
        if (result.isBlank()) {
            val reason = choice?.get("finish_reason").jStr() ?: "sconosciuto"
            throw ProviderError.EmptyOutput("${model.id}: nessun testo in uscita (finish_reason=$reason)")
        }
        return ChatResult(result, prompt, completion, total, model.id, latency)
    }

    companion object {
        private const val OK_MS = 20_000L
        private const val DOWN_MS = 45_000L

        suspend fun tcpProbe(host: String, port: Int, timeoutMs: Int): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                java.net.Socket().use { it.connect(java.net.InetSocketAddress(host, port), timeoutMs); true }
            } catch (e: IOException) {
                false
            }
        }
    }
}

/** Embedding Gemini (gemini-embedding-001) a dimensione ridotta (MRL), rinormalizzato in L2. */
class GeminiEmbedder(
    private val http: HttpTransport,
    private val keys: KeyProvider,
    private val limiter: ModelLimiter,
    private val spec: ModelSpec,
    override val dim: Int,
    private val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta",
    private val sleeper: suspend (Long) -> Unit = { delay(it) }
) : Embedder {
    override val modelId: String get() = spec.id

    override suspend fun embed(text: String, task: EmbedTask): FloatArray? = embedBatch(listOf(text), task).firstOrNull()

    override suspend fun embedBatch(texts: List<String>, task: EmbedTask): List<FloatArray?> {
        val result = ArrayList<FloatArray?>(texts.size)
        for (chunk in texts.chunked(50)) result.addAll(embedChunk(chunk, task))
        return result
    }

    private suspend fun embedChunk(chunk: List<String>, task: EmbedTask): List<FloatArray?> {
        val nulls = List<FloatArray?>(chunk.size) { null }
        val key = keys.key(spec.provider)
        if (key.isNullOrBlank()) {
            CoreLog.w("⚠️ Embedding: chiave Gemini mancante.")
            return nulls
        }
        val clean = chunk.map { Text.truncate(it, 6000) }
        val est = clean.sumOf { Text.estimateTokens(it) }
        var attempt = 0
        while (attempt < 2) {
            attempt++
            val wait = limiter.waitMs(spec.id, est, clean.size)
            if (wait == ModelLimiter.INFINITE || wait > 20_000L) {
                CoreLog.w("⚠️ Embedding: quota esaurita o troppo lunga da attendere.")
                return nulls
            }
            if (wait > 0) sleeper(wait)
            val taskType = if (task == EmbedTask.QUERY) "RETRIEVAL_QUERY" else "RETRIEVAL_DOCUMENT"
            val requests = clean.map {
                mapOf(
                    "model" to "models/${spec.id}",
                    "content" to mapOf("parts" to listOf(mapOf("text" to it))),
                    "taskType" to taskType,
                    "outputDimensionality" to dim
                )
            }
            val resp = try {
                http.request(
                    "POST", "$baseUrl/models/${spec.id}:batchEmbedContents",
                    mapOf("Content-Type" to "application/json", "x-goog-api-key" to key),
                    Json.stringify(mapOf("requests" to requests)), 30_000
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                CoreLog.e("⚠️ Errore nel modulo di embedding: ${e.message}")
                return nulls
            }
            when {
                resp.code == 200 -> {
                    limiter.record(spec.id, est, clean.size)
                    val list = Json.parseOrNull(resp.body).jMap()?.get("embeddings").jList() ?: return nulls
                    return chunk.indices.map { i -> parseVector(list.getOrNull(i)) }
                }
                resp.code == 429 -> {
                    val ra = retryAfterMs(resp)
                    limiter.noteRateLimited(spec.id, ra)
                    if (attempt < 2 && ra <= 10_000L) { sleeper(ra); continue }
                    CoreLog.w("⚠️ Embedding: limite raggiunto (429).")
                    return nulls
                }
                else -> {
                    CoreLog.e("⚠️ Embedding: errore ${resp.code} ${shortBody(resp.body)}")
                    return nulls
                }
            }
        }
        return nulls
    }

    private fun parseVector(item: Any?): FloatArray? {
        val values = item.jMap()?.get("values").jList() ?: return null
        if (values.size != dim) return null
        val v = FloatArray(dim)
        var n = 0.0
        for (i in 0 until dim) {
            val d = values[i].jDouble() ?: return null
            v[i] = d.toFloat()
            n += d * d
        }
        n = sqrt(n)
        if (n <= 0.0) return null
        for (i in 0 until dim) v[i] = (v[i] / n).toFloat()
        return v
    }
}
