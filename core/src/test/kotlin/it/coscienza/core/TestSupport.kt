package it.coscienza.core

import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong

class FakeClock(start: Long = 1_000_000_000_000L) : Clock {
    private val t = AtomicLong(start)
    override fun nowMs(): Long = t.get()
    fun advance(ms: Long) { t.addAndGet(ms) }
}

fun tmpDir(): File = Files.createTempDirectory("coscienza-test").toFile().also { it.deleteOnExit() }

/** Embedding deterministico: sacchetto di parole con hashing in dim dimensioni, normalizzato. */
class FakeEmbedder(override val dim: Int = 16) : Embedder {
    override val modelId = "fake"
    var failNext = false
    var calls = 0
    override suspend fun embed(text: String, task: EmbedTask): FloatArray? {
        calls++
        if (failNext) { failNext = false; return null }
        val v = FloatArray(dim)
        for (w in text.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }) {
            v[Math.floorMod(w.hashCode(), dim)] += 1f
        }
        if (Vec.isZero(v)) v[0] = 1f
        return Vec.normalized(v)
    }
}

fun testConfig(dim: Int = 16): AppConfig {
    val c = AppConfig.defaults()
    c.set("MEMORY_GEOMETRY.embedding_dim", dim)
    c.set("RSS_FEEDS.enabled", false)
    c.set("LOSSY_PRUNING.min_records_keep", 0)
    // i test storici verificano il validatore rigoroso; il comportamento permissivo ha test propri
    c.set("CONSISTENCY_VALIDATOR_SOGLIE.goal_alignment_check", true)
    c.set("CONSISTENCY_VALIDATOR_SOGLIE.llm_judge", true)
    c.set("CONSISTENCY_VALIDATOR_SOGLIE.max_contradictions_allowed", 4)
    c.set("DEFAULT_MODE_NETWORK.enabled", true)
    c.set("INVESTIGATION_LOOP.auto_search", "keyword")
    return c
}

/** Provider finto: risposte in coda per modello, oppure una funzione. */
class FakeProvider(val handler: (ModelSpec, ChatRequest) -> Any) : ModelProvider {
    val calls = ArrayList<Pair<String, ChatRequest>>()
    override suspend fun chat(model: ModelSpec, request: ChatRequest, apiKey: String): ChatResult {
        calls.add(Pair(model.id, request))
        val r = handler(model, request)
        if (r is ProviderError) throw r
        val text = r as String
        return ChatResult(text, 10, 20, 30, model.id, 5)
    }
}
