package it.coscienza.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.URLDecoder

class DdgsSearchTest {
    private val searchJson = """{"results":[
        {"title":"Titolo A","href":"https://example.com/a?x=1&y=2","body":"Estratto A"},
        {"title":"Titolo B","href":"https://esempio.it/b","body":"Estratto B"},
        {"title":"Senza link","body":"scartato"},
        {"title":"Titolo C","href":"https://altro.org/c","body":"Estratto C"}]}"""
    private val pageText = "Primo paragrafo con informazioni utili sul tema.\n\n   \nSecondo paragrafo con altri dati e cifre da conservare nel testo estratto dalla pagina."

    private fun setup(engine: String = "ddgs", serverUp: Boolean = true): Triple<WebForager, FakeHttp, FakeProvider> {
        val cfg = testConfig()
        cfg.set("INVESTIGATION_LOOP.search_engine", engine)
        cfg.set("INVESTIGATION_LOOP.ddg_read_pages", 2)
        cfg.set("INVESTIGATION_LOOP.max_web_results", 3)
        val fp = FakeProvider { _, _ -> "- Fonte: Nativa (http://nativa.it) | Dettaglio: dato" }
        val http = FakeHttp { _, url, _, _ ->
            if (!serverUp && url.startsWith("http://127.0.0.1:4479")) throw IOException("Connection refused")
            when {
                url.startsWith("http://127.0.0.1:4479/search/text?") -> HttpResponse(200, searchJson, emptyMap())
                url.startsWith("http://127.0.0.1:4479/extract?") -> {
                    val target = URLDecoder.decode(url.substringAfter("url=").substringBefore("&fmt"), "UTF-8")
                    HttpResponse(200, Json.stringify(mapOf("url" to target, "content" to pageText)), emptyMap())
                }
                url.contains("duckduckgo.com") -> HttpResponse(202, "", emptyMap())
                else -> HttpResponse(404, "", emptyMap())
            }
        }
        val clock = FakeClock()
        val router = ModelRouter(cfg, mapOf("gemini" to fp, "groq" to fp, "local" to fp), ModelLimiter(clock), { "k" }, clock)
        return Triple(WebForager(router, cfg, DuckSearch(http), DdgsSearch(http, cfg)), http, fp)
    }

    @Test fun ddgsSearchesAndReadsPagesThroughTheServer() = runBlocking {
        val (f, http, fp) = setup()
        val out = f.searchAndExtract("Cerca: tasso euro dollaro")
        val search = http.requests.first { it.second.contains("/search/text") }.second
        assertTrue(search, search.contains("query=tasso+euro+dollaro") && search.contains("max_results=3") && search.contains("backend=auto") && search.contains("region=it-it"))
        assertTrue(out.contains("- Fonte: Titolo A (https://example.com/a?x=1&y=2) | Dettaglio: Estratto A"))
        assertTrue(out.contains("- Fonte: Titolo C (https://altro.org/c)"))   // il risultato senza link è scartato
        assertFalse(out.contains("scartato"))
        assertTrue(out.contains("[https://example.com/a?x=1&y=2]\nPrimo paragrafo")); assertTrue(out.contains("[https://esempio.it/b]"))
        assertFalse(out.contains("\n\n   \n"))                                  // righe vuote compattate
        assertEquals(2, http.requests.count { it.second.contains("/extract?") })
        assertTrue(http.requests.none { it.second.contains("duckduckgo.com") })
        assertTrue(fp.calls.isEmpty())
    }

    @Test fun serverDownFallsBackToModels() = runBlocking {
        val (f, _, fp) = setup(serverUp = false)
        val out = f.searchAndExtract("Cerca: tasso euro dollaro")
        assertTrue(out.contains("Nativa"))
        assertEquals(1, fp.calls.size)
    }

    @Test fun serverErrorAndEmptyResultsAreReported() = runBlocking {
        val cfg = testConfig()
        val err = FakeHttp { _, _, _, _ -> HttpResponse(500, """{"detail":"Search failed: No results found."}""", emptyMap()) }
        val o1 = DdgsSearch(err, cfg).search("x", 3, "it-it", 1000)
        assertTrue(o1.results.isEmpty()); assertTrue(o1.reason, o1.reason.contains("No results found"))
        val empty = FakeHttp { _, _, _, _ -> HttpResponse(200, """{"results":[]}""", emptyMap()) }
        assertTrue(DdgsSearch(empty, cfg).search("x", 3, "", 1000).reason.contains("non ha trovato"))
        cfg.set("INVESTIGATION_LOOP.ddgs_backend", "duckduckgo,brave")
        val seen = FakeHttp { _, _, _, _ -> HttpResponse(200, """{"results":[]}""", emptyMap()) }
        DdgsSearch(seen, cfg).search("x", 3, "", 1000)
        assertTrue(seen.requests[0].second.contains("backend=duckduckgo%2Cbrave"))
    }
}
