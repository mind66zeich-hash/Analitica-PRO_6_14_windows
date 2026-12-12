package it.coscienza.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException

class LocalModelsTest {
    private val okOpenAI = """{"choices":[{"message":{"role":"assistant","content":"Risposta llama"},"finish_reason":"stop"}],"usage":{"prompt_tokens":5,"completion_tokens":5,"total_tokens":10}}"""

    private fun llamaSetup(type: String = "llamacpp"): Triple<LocalProvider, FakeHttp, Pair<AppConfig, ModelSpec>> {
        val cfg = testConfig()
        cfg.set("LOCAL_MODEL.enabled", true); cfg.set("LOCAL_MODEL.server_type", type)
        cfg.set("LOCAL_MODEL.base_url", "http://127.0.0.1:8080/v1"); cfg.set("LOCAL_MODEL.model", "qwen4-35b-a3b")
        val http = FakeHttp { _, _, _, _ -> HttpResponse(200, okOpenAI, emptyMap()) }
        val spec = ModelRouter(cfg, emptyMap(), ModelLimiter(FakeClock()), { "k" }).localSpec()!!
        return Triple(LocalProvider(http, cfg, FakeClock()) { _, _, _ -> true }, http, cfg to spec)
    }

    @Test fun llamacppTurnsThinkingOffForSubmodulesAndFollowsSettingForMain() = runBlocking {
        val (p, http, cs) = llamaSetup()
        val (cfg, spec) = cs
        assertEquals("Risposta llama", p.chat(spec, ChatRequest(listOf(ChatMessage("user", "U")), maxOutputTokens = 400, think = false), "").text)
        assertEquals("http://127.0.0.1:8080/v1/chat/completions", http.requests[0].second)
        val sub = Json.parseOrNull(http.requests[0].third!!).jMap()!!
        assertEquals(false, sub["chat_template_kwargs"].jMap()!!["enable_thinking"])
        assertEquals("qwen4-35b-a3b", sub["model"])
        p.chat(spec, ChatRequest(listOf(ChatMessage("user", "U"))), "")
        assertEquals(false, Json.parseOrNull(http.requests[1].third!!).jMap()!!["chat_template_kwargs"].jMap()!!["enable_thinking"])
        cfg.set("LOCAL_MODEL.think_main", true)
        p.chat(spec, ChatRequest(listOf(ChatMessage("user", "U"))), "")
        assertEquals(true, Json.parseOrNull(http.requests[2].third!!).jMap()!!["chat_template_kwargs"].jMap()!!["enable_thinking"])
    }

    @Test fun plainOpenAIServerGetsNoTemplateKwargs() = runBlocking {
        val (p, http, cs) = llamaSetup("openai")
        p.chat(cs.second, ChatRequest(listOf(ChatMessage("user", "U")), think = false), "")
        assertNull(Json.parseOrNull(http.requests[0].third!!).jMap()!!["chat_template_kwargs"])
        assertEquals("llamacpp", LocalDiscovery.normalizeType("llama.cpp"))
        assertEquals("ollama", LocalDiscovery.normalizeType("qualcosa"))
    }

    @Test fun discoveryReadsLlamaCppOllamaAndReportsErrors() = runBlocking {
        val http = FakeHttp { _, url, _, _ ->
            when {
                url == "http://127.0.0.1:8080/v1/models" -> HttpResponse(200, """{"object":"list","data":[{"id":"qwen4-35b-a3b","object":"model"}],"models":[{"name":"qwen4-35b-a3b","model":"qwen4-35b-a3b"}]}""", emptyMap())
                url == "http://127.0.0.1:11434/api/tags" -> HttpResponse(200, """{"models":[{"name":"qwen3.8:27b"},{"name":"nomic-embed-text:latest"}]}""", emptyMap())
                url.contains(":9999") -> throw IOException("Connection refused")
                else -> HttpResponse(404, "no", emptyMap())
            }
        }
        assertEquals(listOf("qwen4-35b-a3b"), LocalDiscovery.listModels(http, "llamacpp", "http://127.0.0.1:8080/v1"))
        assertEquals(listOf("qwen4-35b-a3b"), LocalDiscovery.listModels(http, "openai", "http://127.0.0.1:8080"))   // /v1 aggiunto
        assertEquals(listOf("qwen3.8:27b", "nomic-embed-text:latest"), LocalDiscovery.listModels(http, "ollama", "http://127.0.0.1:11434/v1"))
        val cfg = testConfig().also { it.set("LOCAL_MODEL.server_type", "llamacpp"); it.set("LOCAL_MODEL.base_url", "http://127.0.0.1:8080/v1") }
        assertEquals(listOf("qwen4-35b-a3b"), LocalDiscovery.forConfig(http, cfg, "chat"))
        for ((type, url, expect) in listOf(Triple("llamacpp", "http://127.0.0.1:9999/v1", "non raggiungibile"), Triple("llamacpp", "http://127.0.0.1:7000/v1", "404"), Triple("llamacpp", "", "non impostato"))) {
            try { LocalDiscovery.listModels(http, type, url); fail() } catch (e: LocalDiscovery.DiscoveryError) { assertTrue(e.message, e.message!!.contains(expect)) }
        }
    }

    private fun embedConfig(type: String = "llamacpp", dim: Int = 4) = testConfig(dim).also {
        it.set("EMBEDDING.provider", "local"); it.set("EMBEDDING.server_type", type)
        it.set("EMBEDDING.base_url", if (type == "ollama") "http://127.0.0.1:11434" else "http://127.0.0.1:8081/v1")
    }

    @Test fun localEmbedderUsesPrefixesNormalizesAndKeepsOrder() = runBlocking {
        val http = FakeHttp { _, _, _, body ->
            val inputs = Json.parseOrNull(body!!).jMap()!!["input"].jList()!!
            // risposta in ordine inverso: l'embedder deve riordinare per index
            val data = inputs.indices.reversed().map { i -> mapOf("index" to i, "embedding" to listOf(3.0 * (i + 1), 4.0 * (i + 1), 0.0, 0.0)) }
            HttpResponse(200, Json.stringify(mapOf("data" to data)), emptyMap())
        }
        val e = LocalEmbedder(http, embedConfig())
        val v = e.embedBatch(listOf("alfa", "beta"), EmbedTask.DOCUMENT)
        assertEquals("http://127.0.0.1:8081/v1/embeddings", http.requests[0].second)
        assertEquals(listOf("search_document: alfa", "search_document: beta"), Json.parseOrNull(http.requests[0].third!!).jMap()!!["input"])
        assertEquals(0.6f, v[0]!![0], 1e-6f); assertEquals(0.8f, v[0]!![1], 1e-6f)
        assertEquals(1.0, Vec.norm(v[1]!!), 1e-6)
        e.embed("domanda", EmbedTask.QUERY)
        assertEquals(listOf("search_query: domanda"), Json.parseOrNull(http.requests[1].third!!).jMap()!!["input"])
        assertTrue(e.modelId.startsWith("local:nomic-embed-text-v1.5|q=search_query:"))
    }

    @Test fun localEmbedderHandlesOllamaWrongDimAndBatchFailure() = runBlocking {
        val ollama = FakeHttp { _, _, _, _ -> HttpResponse(200, """{"embeddings":[[1,0,0,0]]}""", emptyMap()) }
        val e1 = LocalEmbedder(ollama, embedConfig("ollama"))
        assertNotNull(e1.embed("x", EmbedTask.DOCUMENT))
        assertEquals("http://127.0.0.1:11434/api/embed", ollama.requests[0].second)

        val wrongDim = FakeHttp { _, _, _, _ -> HttpResponse(200, """{"data":[{"index":0,"embedding":[1,2,3]}]}""", emptyMap()) }
        assertNull(LocalEmbedder(wrongDim, embedConfig()).embed("x", EmbedTask.DOCUMENT))

        // il gruppo fallisce (testo troppo lungo): si riprova uno per uno e solo quello lungo resta senza vettore
        val picky = FakeHttp { _, _, _, body ->
            val inputs = Json.parseOrNull(body!!).jMap()!!["input"].jList()!!.map { it.jStr()!! }
            if (inputs.any { "LUNGO" in it }) HttpResponse(500, "input too large", emptyMap())
            else HttpResponse(200, Json.stringify(mapOf("data" to inputs.indices.map { mapOf("index" to it, "embedding" to listOf(1, 0, 0, 0)) })), emptyMap())
        }
        val r = LocalEmbedder(picky, embedConfig()).embedBatch(listOf("a", "LUNGO", "b"), EmbedTask.DOCUMENT)
        assertNotNull(r[0]); assertNull(r[1]); assertNotNull(r[2])

        val down = FakeHttp { _, _, _, _ -> throw IOException("Connection refused") }
        assertNull(LocalEmbedder(down, embedConfig()).embed("x", EmbedTask.DOCUMENT))
    }

    private class NamedEmbedder(override val modelId: String, override val dim: Int = 16) : Embedder {
        private val inner = FakeEmbedder(dim)
        override suspend fun embed(text: String, task: EmbedTask) = inner.embed(text, task)
    }

    @Test fun changingEmbedderMarksVectorsForRegeneration() = runBlocking {
        val dir = tmpDir()
        val cfg = testConfig()
        val m1 = StratifiedContextMemory(cfg, StateStore(File(dir, "s.csn")), NamedEmbedder("gemini-embedding-001"), FakeClock())
        m1.load()
        m1.writeStratifiedRecord("semantic", "gatto nero", "t", "g", "k", 1, null)
        m1.writeStratifiedRecord("semantic", "motore diesel", "t", "g", "k", 1, null)
        // stesso modello: niente da rigenerare
        val same = StratifiedContextMemory(cfg, StateStore(File(dir, "s.csn")), NamedEmbedder("gemini-embedding-001"), FakeClock())
        assertEquals(0, same.load().pendingEmbedding)
        // modello diverso con la stessa dimensione: tutti da rigenerare
        val m2 = StratifiedContextMemory(cfg, StateStore(File(dir, "s.csn")), NamedEmbedder("local:nomic"), FakeClock())
        val rep = m2.load()
        assertEquals(2, rep.pendingEmbedding)
        assertTrue(rep.warnings.any { "cambiato" in it })
        assertEquals(2, m2.embedPending(10))
        val m3 = StratifiedContextMemory(cfg, StateStore(File(dir, "s.csn")), NamedEmbedder("local:nomic"), FakeClock())
        assertEquals(0, m3.load().pendingEmbedding)
    }

    @Test fun assemblyWithLocalEmbeddingsRevectorizesInBackground() {
        val dir = tmpDir()
        val cfg1 = testConfig(4)
        val first = CoreAssembly(dir, cfg1, FakeHttp { _, _, _, _ -> HttpResponse(404, "", emptyMap()) }, { "k" },
            FixedInteroception(Interoception.Senses(2.0, 2.0, 30.0)), clock = FakeClock(), embedderOverride = NamedEmbedder("gemini-embedding-001", 4))
        first.boot()
        runBlocking {
            first.memory.writeStratifiedRecord("semantic", "uno", "t", "g", "k", 1, null)
            first.memory.writeStratifiedRecord("semantic", "due due", "t", "g", "k", 1, null)
        }
        val http = FakeHttp { _, url, _, body ->
            if (!url.endsWith("/embeddings")) return@FakeHttp HttpResponse(404, "", emptyMap())
            val n = Json.parseOrNull(body!!).jMap()!!["input"].jList()!!.size
            HttpResponse(200, Json.stringify(mapOf("data" to (0 until n).map { mapOf("index" to it, "embedding" to listOf(1, it + 1, 0, 0)) })), emptyMap())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val second = CoreAssembly(dir, embedConfig(dim = 4), http, { "k" }, FixedInteroception(Interoception.Senses(2.0, 2.0, 30.0)), clock = FakeClock(), scope = scope)
            assertTrue(second.embedder is LocalEmbedder)
            val rep = second.boot()
            assertEquals(2, rep.load.pendingEmbedding)
            val deadline = System.currentTimeMillis() + 10_000
            while (second.memory.pendingEmbeddingCount() > 0 && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertEquals(0, second.memory.pendingEmbeddingCount())
            assertEquals(second.embedder.modelId, second.memory.getMeta("embedder"))
        } finally {
            scope.cancel()
        }
    }
}
