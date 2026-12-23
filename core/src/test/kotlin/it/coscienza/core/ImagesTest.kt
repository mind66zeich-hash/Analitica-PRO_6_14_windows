package it.coscienza.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Immagini allegate: lettura, formato per ogni tipo di server, messaggio al modello. */
class ImagesTest {
    private val img = ImageData("schermata.png", "image/png", "QUJD", 10, 20)
    private val msgs = listOf(ChatMessage("system", "S"), ChatMessage("user", "Cosa vedi?", listOf(img)))
    private val okOpenAI = """{"choices":[{"message":{"role":"assistant","content":"Vedo"},"finish_reason":"stop"}],"usage":{"prompt_tokens":5,"completion_tokens":5,"total_tokens":10}}"""

    private fun spec(id: String, provider: String) = ModelSpec.fromMap(mapOf("id" to id, "provider" to provider, "kind" to "chat", "context_tokens" to 100000,
        "max_output_tokens" to 4096, "temperature" to false, "thinking_level" to false, "reasoning_effort" to false, "search" to "", "rpm" to 10, "rpd" to 100, "tpm" to 0, "tpd" to 0))!!

    private fun local(type: String, http: FakeHttp): Pair<LocalProvider, ModelSpec> {
        val cfg = testConfig()
        cfg.set("LOCAL_MODEL.enabled", true); cfg.set("LOCAL_MODEL.server_type", type)
        cfg.set("LOCAL_MODEL.base_url", "http://127.0.0.1:8080/v1"); cfg.set("LOCAL_MODEL.model", "qwen4-35b-a3b")
        val spec = ModelRouter(cfg, emptyMap(), ModelLimiter(FakeClock()), { "k" }).localSpec()!!
        return LocalProvider(http, cfg, FakeClock()) { _, _, _ -> true } to spec
    }

    @Test fun llamacppGetsOpenAiImageParts() = runBlocking {
        val http = FakeHttp { _, _, _, _ -> HttpResponse(200, okOpenAI, emptyMap()) }
        val (p, s) = local("llamacpp", http)
        assertEquals("Vedo", p.chat(s, ChatRequest(msgs), "").text)
        val body = Json.parseOrNull(http.requests[0].third!!).jMap()!!
        val m = body["messages"].jList()!!
        assertEquals("S", m[0].jMap()!!["content"])
        val parts = m[1].jMap()!!["content"].jList()!!
        assertEquals(mapOf("type" to "text", "text" to "Cosa vedi?"), parts[0])
        assertEquals("data:image/png;base64,QUJD", parts[1].jMap()!!["image_url"].jMap()!!["url"])
    }

    @Test fun llamacppWithoutMmprojExplainsHowToFix() = runBlocking {
        val http = FakeHttp { _, _, _, _ -> HttpResponse(500, """{"error":{"message":"image input is not supported - hint: if this is unexpected, you may need to provide the mmproj"}}""", emptyMap()) }
        val (p, s) = local("llamacpp", http)
        val e = try { p.chat(s, ChatRequest(msgs), ""); null } catch (e: ProviderError) { e }
        assertTrue(e is ProviderError.BadRequest && e.message!!.contains("--mmproj"))
    }

    @Test fun ollamaGetsImagesArray() = runBlocking {
        val http = FakeHttp { _, _, _, _ -> HttpResponse(200, """{"message":{"content":"Vedo"},"prompt_eval_count":1,"eval_count":1}""", emptyMap()) }
        val (p, s) = local("ollama", http)
        p.chat(s, ChatRequest(msgs), "")
        val m = Json.parseOrNull(http.requests.last().third!!).jMap()!!["messages"].jList()!!
        assertEquals(listOf("QUJD"), m[1].jMap()!!["images"])
        assertNull(m[0].jMap()!!["images"])
    }

    @Test fun geminiInlineDataAndGroqTextOnly() {
        val g = GeminiProvider(FakeHttp { _, _, _, _ -> HttpResponse(200, "", emptyMap()) }).buildBody(spec("gemini-x", "gemini"), ChatRequest(msgs))
        val parts = g["contents"].jList()!![0].jMap()!!["parts"].jList()!!
        assertEquals("Cosa vedi?", parts[0].jMap()!!["text"])
        assertEquals(mapOf("mimeType" to "image/png", "data" to "QUJD"), parts[1].jMap()!!["inlineData"])
        val q = GroqProvider(FakeHttp { _, _, _, _ -> HttpResponse(200, "", emptyMap()) }).buildBody(spec("llama", "groq"), ChatRequest(msgs), false)
        val c = q["messages"].jList()!![1].jMap()!!["content"] as String
        assertTrue(c, c.startsWith("Cosa vedi?") && c.contains("non visibili a questo modello"))
    }

    @Test fun attachReadsImagesWithLoaderOrRawAndRespectsLimits() {
        val d = tmpDir()
        val png = File(d, "a.png").also { it.writeBytes(byteArrayOf(1, 2, 3)) }
        val ff = FileFlow(testConfig(), tmpDir())
        val raw = ff.attach(listOf(png)).single()
        assertEquals("image/png", raw.image!!.mime)
        assertEquals("AQID", raw.image!!.base64)
        ff.imageLoader = ImageLoader { f, max -> ImageData(f.name, "image/jpeg", "Wg==", max, max / 2) }
        val viaLoader = ff.attach(listOf(png)).single()
        assertEquals("image/jpeg", viaLoader.image!!.mime)
        assertEquals(1280, viaLoader.image!!.width)
        val many = ff.attach((1..5).map { File(d, "i$it.png").also { f -> f.writeBytes(byteArrayOf(1)) } })
        assertEquals(4, many.count { it.isImage })
        assertTrue(many.last().note.contains("troppe immagini"))
        // le immagini non sono file modificabili
        assertTrue(ff.propose("NUOVO FILE: a.png\n```\nx\n```").changes.isEmpty())
        assertTrue(FileReading.block(listOf(viaLoader)).contains("### Immagine: a.png (1280×640)"))
    }

    @Test fun engineSendsImagesOnlyWithTheUserMessage() {
        val seen = ArrayList<ChatRequest>()
        val provider = FakeProvider { _, req ->
            val sys = req.messages.first().content
            if ("modulo di" in sys || "giudice" in sys) "NESSUNA" else { seen.add(req); "Vedo un errore rosso." }
        }
        val cfg = testConfig(128).also { it.set("CONSISTENCY_VALIDATOR_SOGLIE.goal_alignment_check", false); it.set("INVESTIGATION_LOOP.auto_search", "keyword"); it.set("CASES.auto_detect", false) }
        val asm = CoreAssembly(tmpDir(), cfg, FakeHttp { _, _, _, _ -> HttpResponse(404, "", emptyMap()) }, { "k" }, FixedInteroception(Interoception.Senses(2.0, 2.0, 30.0)),
            clock = FakeClock(1_000_000_000_000L), providersOverride = mapOf("gemini" to provider, "groq" to provider), embedderOverride = FakeEmbedder(128)).also { it.boot() }
        val png = File(tmpDir(), "errore.png").also { it.writeBytes(byteArrayOf(9, 9)) }
        val atts = asm.fileFlow.attach(listOf(png))
        runBlocking { asm.engine.processInteraction("cosa mostra la schermata?", attachments = atts) }
        val user = seen.single().messages.last()
        assertEquals(1, user.images.size)
        assertTrue(user.content.contains("### Immagine: errore.png"))
        assertTrue(seen.single().messages.dropLast(1).all { it.images.isEmpty() })
        val epi = asm.memory.records().first { it.layer == "episodic" }.content
        assertTrue(epi, epi.contains("[file allegati: errore.png]") && !epi.contains("CQk="))
        // il turno successivo non rimanda l'immagine
        runBlocking { asm.engine.processInteraction("e adesso?") }
        assertTrue(seen.last().messages.all { it.images.isEmpty() })
    }
}
