package it.coscienza.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

enum class Procedure(val key: String, val label: String) {
    MAIN_GENERATION("main_generation", "Risposta principale"),
    SYNTHESIZER("synthesizer", "Sintetizzatore di ricerca"),
    VALIDATION_SUBMODULE("validation_submodule", "Sottomoduli di validazione"),
    WEB_SEARCH("web_search", "Ricerca web"),
    EMBEDDING("embedding", "Embedding")
}

data class ModelStats(
    val calls: Int = 0,
    val ok: Int = 0,
    val rateLimited: Int = 0,
    val errors: Int = 0,
    val tokens: Long = 0,
    val totalLatencyMs: Long = 0,
    val lastError: String = ""
) {
    val avgLatencyMs: Long get() = if (ok == 0) 0 else totalLatencyMs / ok
}

const val LOCAL_PROVIDER = "local"

class AllModelsFailed(val attempts: List<String>) :
    Exception("Nessun modello disponibile: " + attempts.joinToString("; "))

/**
 * Instrada ogni procedura su una catena ordinata di modelli. Per ogni candidato controlla la quota (finestre mobili),
 * salta i modelli che non possono servire la richiesta (troppo grande, quota esaurita, senza ricerca nativa, senza chiave),
 * prova il primo disponibile e, su errore 429/5xx/rete, passa al successivo. Se tutti sono in attesa di quota
 * aspetta il più vicino, entro il tetto di attesa configurato.
 */
class ModelRouter(
    private val config: AppConfig,
    private val providers: Map<String, ModelProvider>,
    val limiter: ModelLimiter,
    private val keys: KeyProvider,
    private val clock: Clock = RealClock,
    private val sleeper: suspend (Long) -> Unit = { delay(it) }
) {
    private val statsMap = HashMap<String, ModelStats>()

    /** Chiamato a ogni risposta riuscita (il motore somma i token consumati). */
    @Volatile var onResult: ((Procedure, ChatResult) -> Unit)? = null

    /** Modello locale (Ollama) se l'interruttore è acceso e indirizzo e nome sono impostati; senza quote. */
    fun localSpec(): ModelSpec? {
        if (!config.bool("LOCAL_MODEL.enabled", false)) return null
        val name = config.str("LOCAL_MODEL.model", "").trim()
        if (name.isEmpty() || config.str("LOCAL_MODEL.base_url", "").isBlank()) return null
        val ctx = config.int("LOCAL_MODEL.context_tokens", 32768).coerceAtLeast(2048)
        return ModelSpec(
            id = name, provider = LOCAL_PROVIDER, kind = "chat", contextTokens = ctx, maxOutputTokens = ctx / 2,
            supportsTemperature = true, supportsThinkingLevel = false, supportsReasoningEffort = false,
            nativeSearch = "", limits = RateLimits(0, 0, 0, 0)
        )
    }

    fun models(): Map<String, ModelSpec> {
        val out = LinkedHashMap<String, ModelSpec>()
        localSpec()?.let { out[it.id] = it; limiter.configure(it.id, it.limits) }
        for (m in config.mapList("MODEL_ROUTING.models")) {
            ModelSpec.fromMap(m)?.let {
                out[it.id] = it
                limiter.configure(it.id, it.limits)
            }
        }
        return out
    }

    fun chain(proc: Procedure): List<ModelSpec> {
        val all = models()
        val configured = config.strList("MODEL_ROUTING.procedures.${proc.key}").mapNotNull { all[it] }
        // il locale risponde per primo, tranne dove servono ricerca web ed embedding
        val local = if (proc == Procedure.WEB_SEARCH || proc == Procedure.EMBEDDING) null else localSpec()
        return if (local == null) configured else listOf(local) + configured.filter { it.id != local.id }
    }

    @Synchronized
    fun statsSnapshot(): Map<String, ModelStats> = HashMap(statsMap)

    @Synchronized
    private fun bump(id: String, f: (ModelStats) -> ModelStats) {
        statsMap[id] = f(statsMap[id] ?: ModelStats())
    }

    fun estimate(request: ChatRequest): Int {
        val input = request.messages.sumOf { Text.estimateTokens(it.content) + 8 }
        return input + request.maxOutputTokens
    }

    suspend fun chat(proc: Procedure, request: ChatRequest): ChatResult {
        val maxWait = config.int("MODEL_ROUTING.max_wait_seconds", 8) * 1000L
        val maxTotal = config.int("MODEL_ROUTING.max_total_wait_seconds", 75) * 1000L
        val started = clock.nowMs()
        val attempts = ArrayList<String>()
        var pass = 0
        val est = estimate(request)

        while (true) {
            var minWait = ModelLimiter.INFINITE
            val candidates = chain(proc)
            if (candidates.isEmpty()) throw AllModelsFailed(listOf("nessun modello configurato per ${proc.label}"))
            for (spec in candidates) {
                val provider = providers[spec.provider]
                if (provider == null) { attempts.add("${spec.id}: provider '${spec.provider}' sconosciuto"); continue }
                val key = (if (spec.provider == LOCAL_PROVIDER) "" else keys.key(spec.provider)).orEmpty()
                if (spec.provider != LOCAL_PROVIDER && key.isBlank()) { attempts.add("${spec.id}: chiave ${spec.provider} mancante"); continue }
                if (request.search && spec.nativeSearch.isBlank()) { attempts.add("${spec.id}: senza ricerca nativa"); continue }

                val wait = limiter.waitMs(spec.id, est)
                if (wait == ModelLimiter.INFINITE) { attempts.add("${spec.id}: richiesta troppo grande o quota giornaliera esaurita"); continue }
                if (wait > maxWait) {
                    minWait = minOf(minWait, wait)
                    attempts.add("${spec.id}: quota in attesa (${wait / 1000}s)")
                    continue
                }
                if (wait > 0) sleeper(wait)

                bump(spec.id) { it.copy(calls = it.calls + 1) }
                try {
                    val res = provider.chat(spec, request, key)
                    limiter.record(spec.id, if (res.totalTokens > 0) res.totalTokens else est)
                    bump(spec.id) { it.copy(ok = it.ok + 1, tokens = it.tokens + res.totalTokens, totalLatencyMs = it.totalLatencyMs + res.latencyMs) }
                    CoreLog.i("🤖 [${proc.label}] ${spec.id}: ${res.totalTokens} token in ${res.latencyMs} ms")
                    onResult?.invoke(proc, res)
                    return res
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ProviderError.RateLimited) {
                    limiter.noteRateLimited(spec.id, e.retryAfterMs)
                    minWait = minOf(minWait, e.retryAfterMs)
                    bump(spec.id) { it.copy(rateLimited = it.rateLimited + 1, lastError = e.message ?: "429") }
                    attempts.add(e.message ?: "${spec.id}: 429")
                } catch (e: ProviderError) {
                    bump(spec.id) { it.copy(errors = it.errors + 1, lastError = e.message ?: "errore") }
                    attempts.add(e.message ?: "${spec.id}: errore")
                    CoreLog.w("⚠️ [${proc.label}] ${e.message}")
                }
            }
            pass++
            val elapsed = clock.nowMs() - started
            if (minWait != ModelLimiter.INFINITE && pass < 3 && elapsed + minWait <= maxTotal) {
                CoreLog.i("⏳ [${proc.label}] Tutti i modelli sono in attesa di quota: attendo ${minWait / 1000}s.")
                sleeper(minWait)
                continue
            }
            throw AllModelsFailed(attempts)
        }
    }
}
