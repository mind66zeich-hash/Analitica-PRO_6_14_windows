package it.coscienza.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FakeHttp(val handler: (String, String, Map<String, String>, String?) -> HttpResponse) : HttpTransport {
    val requests = ArrayList<Triple<String, String, String?>>()
    override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?, timeoutMs: Int): HttpResponse {
        requests.add(Triple(method, url, body))
        return handler(method, url, headers, body)
    }
}

class RoutingTest {
    private val spec = { id: String, search: String ->
        ModelSpec.fromMap(mapOf("id" to id, "provider" to "gemini", "kind" to "chat", "context_tokens" to 1000, "max_output_tokens" to 100,
            "temperature" to false, "thinking_level" to true, "reasoning_effort" to false, "search" to search, "rpm" to 10, "rpd" to 100, "tpm" to 0, "tpd" to 0))!!
    }

    @Test fun geminiBodyAndParse() {
        val p = GeminiProvider(FakeHttp { _, _, _, _ -> HttpResponse(200, "", emptyMap()) })
        val m = spec("gemini-3.8-flash", "google_search")
        val body = p.buildBody(m, ChatRequest(listOf(ChatMessage("system", "S"), ChatMessage("user", "U")), temperature = 0.5, effort = Effort.HIGH, search = true))
        val gen = body["generationConfig"].jMap()!!
        assertNull(gen["temperature"]) // Gemini 3.x: temperatura omessa
        assertEquals("high", gen["thinkingConfig"].jMap()!!["thinkingLevel"])
        assertNotNull(body["tools"]); assertNotNull(body["systemInstruction"])
        val ok = """{"candidates":[{"content":{"parts":[{"text":"pens","thought":true},{"text":"Ciao"}]},"groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://x.it","title":"X"}}]}}],"usageMetadata":{"promptTokenCount":5,"candidatesTokenCount":3,"thoughtsTokenCount":2,"totalTokenCount":10}}"""
        val r = p.parse(m, ok, 7)
        assertEquals("Ciao", r.text); assertEquals(10, r.totalTokens); assertEquals("https://x.it", r.sources[0].url)
        try { p.parse(m, """{"candidates":[{"finishReason":"SAFETY"}]}""", 1); fail() } catch (e: ProviderError.EmptyOutput) {}
    }

    @Test fun httpErrorsMapToTypedErrors() = runBlocking {
        val m = spec("g", "")
        suspend fun codeOf(code: Int, body: String = ""): Exception? = try {
            GeminiProvider(FakeHttp { _, _, _, _ -> HttpResponse(code, body, mapOf("retry-after" to "3")) }).chat(m, ChatRequest(listOf(ChatMessage("user", "x"))), "k"); null
        } catch (e: Exception) { e }
        val e429 = codeOf(429) as ProviderError.RateLimited
        assertEquals(3000L, e429.retryAfterMs)
        assertTrue(codeOf(403) is ProviderError.Auth)
        assertTrue(codeOf(503) is ProviderError.Unavailable)
        assertTrue(codeOf(400, "bad") is ProviderError.BadRequest)
    }

    @Test fun groqBodyRetryMinimalAndParse() = runBlocking {
        val m = ModelSpec.fromMap(mapOf("id" to "openai/gpt-oss-20b", "provider" to "groq", "kind" to "chat", "temperature" to true, "reasoning_effort" to true, "search" to "browser_search", "rpm" to 30))!!
        var n = 0
        val http = FakeHttp { _, _, _, body ->
            n++
            if (n == 1) HttpResponse(400, """{"error":{"message":"reasoning_effort is not supported"}}""", emptyMap())
            else { assertFalse(body!!.contains("reasoning_effort")); HttpResponse(200, """{"choices":[{"message":{"content":"<think>x</think>Fatto"},"finish_reason":"stop"}],"usage":{"total_tokens":42}}""", emptyMap()) }
        }
        val r = GroqProvider(http).chat(m, ChatRequest(listOf(ChatMessage("user", "x")), temperature = 0.2), "k")
        assertEquals("Fatto", r.text); assertEquals(42, r.totalTokens); assertEquals(2, n)
        val b = GroqProvider(http).buildBody(m, ChatRequest(listOf(ChatMessage("user", "x")), search = true, effort = Effort.LOW), false)
        assertEquals("low", b["reasoning_effort"]); assertNotNull(b["tools"])
    }

    @Test fun geminiEmbedderNormalizesAndTruncates() = runBlocking {
        val m = ModelSpec.fromMap(mapOf("id" to "gemini-embedding-001", "provider" to "gemini", "kind" to "embedding", "rpm" to 60))!!
        val http = FakeHttp { _, url, _, body ->
            assertTrue(url.endsWith(":batchEmbedContents"))
            val n = Json.parse(body!!).jMap()!!["requests"].jList()!!.size
            val vecs = (0 until n).map { """{"values":[3.0,4.0,0.0,0.0]}""" }
            HttpResponse(200, """{"embeddings":[${vecs.joinToString(",")}]}""", emptyMap())
        }
        val e = GeminiEmbedder(http, { "k" }, ModelLimiter(), m, 4)
        val v = e.embedBatch(listOf("a", "b"), EmbedTask.DOCUMENT)
        assertEquals(0.6f, v[0]!![0], 1e-6f); assertEquals(0.8f, v[1]!![1], 1e-6f)
    }

    // ─── router ───
    private fun router(handler: (ModelSpec, ChatRequest) -> Any, clock: FakeClock = FakeClock(), keys: KeyProvider = KeyProvider { "k" }): Pair<ModelRouter, FakeProvider> {
        val fp = FakeProvider(handler)
        val cfg = testConfig()
        return Pair(ModelRouter(cfg, mapOf("gemini" to fp, "groq" to fp), ModelLimiter(clock), keys, clock, sleeper = { clock.advance(it) }), fp)
    }

    @Test fun fallbackOnErrors() = runBlocking {
        val (r, fp) = router({ m, _ -> if (m.id == "openai/gpt-oss-120b") ProviderError.Unavailable(503, "giù") else "ok da ${m.id}" })
        val res = r.chat(Procedure.MAIN_GENERATION, ChatRequest(listOf(ChatMessage("user", "x"))))
        assertEquals("ok da gemini-3.8-flash", res.text)
        assertEquals(listOf("openai/gpt-oss-120b", "gemini-3.8-flash"), fp.calls.map { it.first })
        assertEquals(1, r.statsSnapshot()["openai/gpt-oss-120b"]!!.errors)
    }

    @Test fun validationUsesSmallModelFirst() = runBlocking {
        val (r, fp) = router({ m, _ -> "ok" })
        r.chat(Procedure.VALIDATION_SUBMODULE, ChatRequest(listOf(ChatMessage("user", "x"))))
        assertEquals("openai/gpt-oss-20b", fp.calls[0].first)
    }

    @Test fun largePromptSkipsGroqFreeTier() = runBlocking {
        // 8000 TPM: un prompt da ~30000 token non può passare su Groq, deve andare su Gemini
        val (r, fp) = router({ m, _ -> "ok" })
        r.chat(Procedure.VALIDATION_SUBMODULE, ChatRequest(listOf(ChatMessage("user", "parola ".repeat(30000)))))
        assertEquals("gemini-3.8-flash", fp.calls[0].first)
    }

    @Test fun rateLimitedModelIsSkippedThenWaits() = runBlocking {
        val clock = FakeClock()
        var first = true
        val (r, fp) = router({ m, _ ->
            if (m.id == "openai/gpt-oss-20b" && first) { first = false; ProviderError.RateLimited(2000, "429") } else "ok ${m.id}"
        }, clock)
        val res = r.chat(Procedure.VALIDATION_SUBMODULE, ChatRequest(listOf(ChatMessage("user", "x"))))
        assertEquals("ok qwen/qwen3.8-27b", res.text) // il 20b è in cooldown, passa al successivo
        assertTrue(fp.calls.map { it.first }.containsAll(listOf("openai/gpt-oss-20b", "qwen/qwen3.8-27b")))
    }

    @Test fun searchRoutesOnlyToNativeSearchModels() = runBlocking {
        val (r, fp) = router({ m, _ -> "ris" })
        r.chat(Procedure.WEB_SEARCH, ChatRequest(listOf(ChatMessage("user", "x")), search = true))
        assertEquals("openai/gpt-oss-120b", fp.calls.last().first) // predefinito: ricerca con gpt-oss-120b
        assertTrue(fp.calls.last().second.search)
        val (r2, fp2) = router({ m, _ -> if (m.id.startsWith("openai/gpt-oss-120b")) ProviderError.Unavailable(500, "x") else "ris" })
        r2.chat(Procedure.WEB_SEARCH, ChatRequest(listOf(ChatMessage("user", "x")), search = true))
        assertEquals("gemini-3.8-flash", fp2.calls.last().first) // ripiego su Google Search
    }

    @Test fun missingKeyAndAllFailed() = runBlocking {
        val (r, _) = router({ _, _ -> "ok" }, keys = KeyProvider { p -> if (p == "groq") null else "k" })
        val res = r.chat(Procedure.MAIN_GENERATION, ChatRequest(listOf(ChatMessage("user", "x"))))
        assertEquals("gemini-3.8-flash", res.modelId)
        val (r2, _) = router({ _, _ -> ProviderError.Unavailable(500, "x") })
        try { r2.chat(Procedure.MAIN_GENERATION, ChatRequest(listOf(ChatMessage("user", "x")))); fail() } catch (e: AllModelsFailed) { assertTrue(e.attempts.isNotEmpty()) }
    }

    // ─── modello locale (Ollama) ───
    private fun localRouter(enabled: Boolean, handler: (ModelSpec, ChatRequest) -> Any): Pair<ModelRouter, FakeProvider> {
        val fp = FakeProvider(handler)
        val clock = FakeClock()
        val cfg = testConfig()
        cfg.set("LOCAL_MODEL.enabled", enabled)
        // nessuna chiave per il locale: non deve servirne una
        val keys = KeyProvider { p -> if (p == "local") null else "k" }
        return Pair(ModelRouter(cfg, mapOf("gemini" to fp, "groq" to fp, "local" to fp), ModelLimiter(clock), keys, clock, sleeper = { clock.advance(it) }), fp)
    }

    @Test fun localModelOffByDefaultAndFirstWhenOn() = runBlocking {
        val (off, fpOff) = localRouter(false) { m, _ -> "ok ${m.id}" }
        assertNull(off.localSpec())
        off.chat(Procedure.MAIN_GENERATION, ChatRequest(listOf(ChatMessage("user", "x"))))
        assertEquals("openai/gpt-oss-120b", fpOff.calls[0].first)

        val (on, fpOn) = localRouter(true) { m, _ -> "ok ${m.id}" }
        for (proc in listOf(Procedure.MAIN_GENERATION, Procedure.SYNTHESIZER, Procedure.VALIDATION_SUBMODULE)) {
            assertEquals("qwen3.8:27b", on.chain(proc).first().id)
            assertEquals(1, on.chain(proc).count { it.id == "qwen3.8:27b" })
        }
        val res = on.chat(Procedure.MAIN_GENERATION, ChatRequest(listOf(ChatMessage("user", "x"))))
        assertEquals("qwen3.8:27b", res.modelId)
        assertEquals(listOf("qwen3.8:27b"), fpOn.calls.map { it.first })
        // ricerca web ed embedding non passano dal locale
        assertTrue(on.chain(Procedure.WEB_SEARCH).none { it.provider == "local" })
        assertTrue(on.chain(Procedure.EMBEDDING).none { it.provider == "local" })
    }

    @Test fun localModelFailureFallsBackToGroq() = runBlocking {
        val (r, fp) = localRouter(true) { m, _ -> if (m.provider == "local") ProviderError.Network("spento") else "ok ${m.id}" }
        val res = r.chat(Procedure.MAIN_GENERATION, ChatRequest(listOf(ChatMessage("user", "x"))))
        assertEquals("openai/gpt-oss-120b", res.modelId)
        assertEquals(listOf("qwen3.8:27b", "openai/gpt-oss-120b"), fp.calls.map { it.first })
    }

    @Test fun localProviderRequestAndParse() = runBlocking {
        val cfg = testConfig()
        cfg.set("LOCAL_MODEL.base_url", "http://192.168.1.50:11434/v1/")
        cfg.set("LOCAL_MODEL.server_type", "openai")
        val http = FakeHttp { _, _, _, _ ->
            HttpResponse(200, """{"choices":[{"message":{"content":"<think>ragiono</think>Risposta locale"},"finish_reason":"stop"}],"usage":{"prompt_tokens":4,"completion_tokens":6}}""", emptyMap())
        }
        val probes = ArrayList<Triple<String, Int, Int>>()
        val p = LocalProvider(http, cfg, FakeClock()) { h, port, t -> probes.add(Triple(h, port, t)); true }
        val spec = ModelRouter(cfg.also { it.set("LOCAL_MODEL.enabled", true) }, emptyMap(), ModelLimiter(FakeClock()), { "k" }).localSpec()!!
        val r = p.chat(spec, ChatRequest(listOf(ChatMessage("system", "S"), ChatMessage("user", "U")), temperature = 0.3, maxOutputTokens = 500, jsonMode = true), "")
        assertEquals("Risposta locale", r.text); assertEquals(10, r.totalTokens)
        assertEquals("http://192.168.1.50:11434/v1/chat/completions", http.requests[0].second)
        val body = Json.parseOrNull(http.requests[0].third!!).jMap()!!
        assertEquals("qwen3.8:27b", body["model"]); assertEquals(500, body["max_tokens"].jInt()); assertEquals(false, body["stream"])
        assertNotNull(body["response_format"])
        assertEquals(listOf(Triple("192.168.1.50", 11434, 3000)), probes)
        p.chat(spec, ChatRequest(listOf(ChatMessage("user", "U"))), "") // esito ricordato: nessuna nuova verifica
        assertEquals(1, probes.size)
    }

    @Test fun localProviderUnreachableSkipsHttpAndRemembers() = runBlocking {
        val cfg = testConfig(); cfg.set("LOCAL_MODEL.enabled", true)
        val clock = FakeClock()
        val http = FakeHttp { _, _, _, _ -> HttpResponse(200, "", emptyMap()) }
        var probes = 0
        var up = false
        val p = LocalProvider(http, cfg, clock) { _, _, _ -> probes++; up }
        val spec = ModelRouter(cfg, emptyMap(), ModelLimiter(clock), { "k" }, clock).localSpec()!!
        for (i in 1..2) {
            try { p.chat(spec, ChatRequest(listOf(ChatMessage("user", "x"))), ""); fail() } catch (e: ProviderError.Network) { assertTrue(e.message!!.contains("non raggiungibile")) }
        }
        assertEquals(1, probes); assertTrue(http.requests.isEmpty())
        clock.advance(50_000); up = true
        http.let { }
        try { p.chat(spec, ChatRequest(listOf(ChatMessage("user", "x"))), ""); fail() } catch (e: ProviderError.EmptyOutput) { /* server raggiunto, risposta vuota */ }
        assertEquals(2, probes); assertEquals(1, http.requests.size)
    }

    // ─── Ollama nativo ───
    private fun ollamaSetup(handler: (Int, String) -> HttpResponse): Triple<LocalProvider, FakeHttp, ModelSpec> {
        val cfg = testConfig(); cfg.set("LOCAL_MODEL.enabled", true); cfg.set("LOCAL_MODEL.base_url", "http://127.0.0.1:11434/v1")
        var n = 0
        val http = FakeHttp { _, url, _, _ -> handler(++n, url) }
        val spec = ModelRouter(cfg, emptyMap(), ModelLimiter(FakeClock()), { "k" }).localSpec()!!
        return Triple(LocalProvider(http, cfg, FakeClock()) { _, _, _ -> true }, http, spec)
    }
    private val okOllama = """{"message":{"role":"assistant","content":"Ciao dal locale","thinking":"…"},"done":true,"done_reason":"stop","prompt_eval_count":12,"eval_count":7}"""

    @Test fun ollamaNativeRequestSubmoduleNoThinking() = runBlocking {
        val (p, http, spec) = ollamaSetup { _, _ -> HttpResponse(200, okOllama, emptyMap()) }
        val r = p.chat(spec, ChatRequest(listOf(ChatMessage("system", "S"), ChatMessage("user", "U")), temperature = 0.2, maxOutputTokens = 400, think = false, jsonMode = true), "")
        assertEquals("Ciao dal locale", r.text); assertEquals(19, r.totalTokens)
        assertEquals("http://127.0.0.1:11434/api/chat", http.requests[0].second) // /v1 tolto
        val b = Json.parseOrNull(http.requests[0].third!!).jMap()!!
        assertEquals(false, b["think"]); assertEquals(false, b["stream"]); assertEquals("json", b["format"])
        val o = b["options"].jMap()!!
        assertEquals(400, o["num_predict"].jInt()); assertNull(o["num_ctx"]); assertEquals(0.2, o["temperature"].jDouble()!!, 1e-9)
    }

    @Test fun ollamaMainThinkingFollowsSettingAndNumCtx() = runBlocking {
        val cfg = testConfig(); cfg.set("LOCAL_MODEL.enabled", true)
        val http = FakeHttp { _, _, _, _ -> HttpResponse(200, okOllama, emptyMap()) }
        val spec = ModelRouter(cfg, emptyMap(), ModelLimiter(FakeClock()), { "k" }).localSpec()!!
        val p = LocalProvider(http, cfg, FakeClock()) { _, _, _ -> true }
        p.chat(spec, ChatRequest(listOf(ChatMessage("user", "U"))), "")
        assertEquals(false, Json.parseOrNull(http.requests[0].third!!).jMap()!!["think"]) // predefinito: spento
        cfg.set("LOCAL_MODEL.think_main", true); cfg.set("LOCAL_MODEL.num_ctx", 16384)
        p.chat(spec, ChatRequest(listOf(ChatMessage("user", "U"))), "")
        val b = Json.parseOrNull(http.requests[1].third!!).jMap()!!
        assertEquals(true, b["think"]); assertEquals(16384, b["options"].jMap()!!["num_ctx"].jInt())
    }

    @Test fun ollamaEmptyForLengthRetriesWithMoreRoom() = runBlocking {
        val empty = """{"message":{"role":"assistant","content":"","thinking":"ragiono molto"},"done":true,"done_reason":"length"}"""
        val (p, http, spec) = ollamaSetup { n, _ -> HttpResponse(200, if (n == 1) empty else okOllama, emptyMap()) }
        val r = p.chat(spec, ChatRequest(listOf(ChatMessage("user", "U")), maxOutputTokens = 400), "")
        assertEquals("Ciao dal locale", r.text); assertEquals(2, http.requests.size)
        val b2 = Json.parseOrNull(http.requests[1].third!!).jMap()!!
        assertEquals(false, b2["think"]); assertEquals(2048, b2["options"].jMap()!!["num_predict"].jInt())
        // vuoto per altro motivo: nessun secondo tentativo
        val (p2, http2, spec2) = ollamaSetup { _, _ -> HttpResponse(200, """{"message":{"content":""},"done_reason":"stop"}""", emptyMap()) }
        try { p2.chat(spec2, ChatRequest(listOf(ChatMessage("user", "U"))), ""); fail() } catch (e: ProviderError.EmptyOutput) { assertEquals(1, http2.requests.size) }
    }

    @Test fun ollamaModelWithoutThinkingRetriesWithoutParameter() = runBlocking {
        val (p, http, spec) = ollamaSetup { n, _ -> if (n == 1) HttpResponse(400, """{"error":"\"llama3\" does not support thinking"}""", emptyMap()) else HttpResponse(200, okOllama, emptyMap()) }
        val r = p.chat(spec, ChatRequest(listOf(ChatMessage("user", "U")), think = false), "")
        assertEquals("Ciao dal locale", r.text)
        assertFalse(Json.parseOrNull(http.requests[1].third!!).jMap()!!.containsKey("think"))
    }

    // ─── RSS ───
    @Test fun rssParsingAndFilter() = runBlocking {
        val xml = """<?xml version="1.0"?><rss><channel><item><title>Nuovo chip quantistico</title><description>&lt;p&gt;Un chip&lt;/p&gt; molto veloce</description></item><item><title>Calcio</title><description>partita</description></item></channel></rss>"""
        val items = RssReader.parseFeed(xml)
        assertEquals(2, items.size); assertEquals("Un chip molto veloce", items[0].second.replace(Regex("\\s+"), " ").trim())
        val atom = """<feed><entry><title>Atom uno</title><summary>testo</summary></entry></feed>"""
        assertEquals("Atom uno", RssReader.parseFeed(atom)[0].first)
        // XXE: DOCTYPE rifiutato
        try { RssReader.parseFeed("""<?xml version="1.0"?><!DOCTYPE a [<!ENTITY x SYSTEM "file:///etc/passwd">]><rss><channel><item><title>&x;</title></item></channel></rss>"""); fail() } catch (e: Exception) {}
        val cfg = testConfig(); cfg.set("RSS_FEEDS.enabled", true); cfg.set("RSS_FEEDS.urls", listOf("http://f"))
        val rss = RssReader(FakeHttp { _, _, _, _ -> HttpResponse(200, xml, emptyMap()) }, cfg)
        val found = rss.search("cerca notizie quantistico")
        assertTrue(found.contains("chip quantistico")); assertFalse(found.contains("Calcio"))
    }
}
