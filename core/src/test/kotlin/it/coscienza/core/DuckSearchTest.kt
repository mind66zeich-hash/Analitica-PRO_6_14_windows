package it.coscienza.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DuckSearchTest {
    private val resultsHtml = """
        <html><body>
        <div class="result result--ad"><a class="result__a" href="https://duckduckgo.com/y.js?ad_domain=pub.it&amp;u=1">Inserzione</a>
          <a class="result__snippet" href="https://duckduckgo.com/y.js?x=1">Compra ora</a></div>
        <div class="result results_links web-result">
          <h2 class="result__title"><a rel="nofollow" class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fa%3Fx%3D1%26y%3D2&amp;rut=abc">Titolo <b>A</b></a></h2>
          <a class="result__snippet" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fa">Estratto &amp; dettagli di <b>A</b></a>
        </div>
        <div class="result results_links web-result">
          <h2 class="result__title"><a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fesempio.it%2Fb&amp;rut=def">Titolo B</a></h2>
          <a class="result__snippet" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fesempio.it%2Fb">Secondo estratto</a>
        </div>
        <div class="result results_links web-result">
          <h2 class="result__title"><a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Faltro.org%2Fc">Titolo C</a></h2>
          <a class="result__snippet" href="x">Terzo</a>
        </div>
        </body></html>"""

    private val pageHtml = """
        <html><head><title>t</title><script>var spam = "NON DEVE COMPARIRE";</script><style>.a{color:red}</style></head>
        <body><nav>Menu di navigazione che non serve a nessuno</nav>
        <article><h1>Un titolo abbastanza lungo per la pagina</h1>
        <p>Primo paragrafo con informazioni utili sul tema della ricerca, &egrave; lungo abbastanza da restare.</p>
        <p>Secondo paragrafo con altri dati, cifre e riferimenti &amp; fonti da conservare nel testo estratto.</p>
        ${"<p>Riempitivo di testo lungo abbastanza per superare la soglia minima di quattrocento caratteri.</p>".repeat(6)}
        </article><footer>Piè di pagina con cookie e note legali</footer></body></html>"""

    @Test fun parsesResultsSkippingAds() {
        val r = DuckSearch.parseResults(resultsHtml, 5)
        assertEquals(3, r.size)
        assertEquals("Titolo A", r[0].title); assertEquals("https://example.com/a?x=1&y=2", r[0].url)
        assertEquals("Estratto & dettagli di A", r[0].snippet)
        assertEquals("https://esempio.it/b", r[1].url)
        assertEquals(2, DuckSearch.parseResults(resultsHtml, 2).size)
    }

    @Test fun htmlToTextKeepsArticleOnly() {
        val t = DuckSearch.htmlToText(pageHtml, 3000)
        assertTrue(t.contains("Primo paragrafo")); assertTrue(t.contains("è lungo")); assertTrue(t.contains("dati, cifre e riferimenti & fonti".replace("dati, ", "")))
        assertFalse(t.contains("NON DEVE COMPARIRE")); assertFalse(t.contains("Menu di navigazione")); assertFalse(t.contains("Piè di pagina"))
        assertTrue(DuckSearch.htmlToText(pageHtml, 600).length <= 604)
    }

    private fun forager(engine: String, localOn: Boolean, pages: Int, ddgOk: Boolean = true): Triple<WebForager, FakeHttp, FakeProvider> {
        val cfg = testConfig()
        cfg.set("INVESTIGATION_LOOP.search_engine", engine)
        cfg.set("INVESTIGATION_LOOP.ddg_read_pages", pages)
        cfg.set("LOCAL_MODEL.enabled", localOn)
        val fp = FakeProvider { _, _ -> "- Fonte: Nativa (http://nativa.it) | Dettaglio: dato" }
        val http = FakeHttp { method, url, _, _ ->
            when {
                method == "POST" && url.contains("duckduckgo.com") -> if (ddgOk) HttpResponse(200, resultsHtml, emptyMap()) else HttpResponse(403, "", emptyMap())
                method == "GET" -> HttpResponse(200, pageHtml, mapOf("content-type" to "text/html; charset=utf-8"))
                else -> HttpResponse(404, "", emptyMap())
            }
        }
        val clock = FakeClock()
        val router = ModelRouter(cfg, mapOf("gemini" to fp, "groq" to fp, "local" to fp), ModelLimiter(clock), { "k" }, clock)
        return Triple(WebForager(router, cfg, DuckSearch(http)), http, fp)
    }

    @Test fun duckSearchReadsFirstTwoPages() = runBlocking {
        val (f, http, fp) = forager("duckduckgo", localOn = false, pages = 2)
        val out = f.searchAndExtract("Cerca: tasso euro dollaro")
        assertTrue(out.contains("- Fonte: Titolo A (https://example.com/a?x=1&y=2) | Dettaglio: Estratto & dettagli di A"))
        assertTrue(out.contains("Testo delle pagine")); assertTrue(out.contains("[https://example.com/a?x=1&y=2]")); assertTrue(out.contains("[https://esempio.it/b]"))
        assertFalse(out.contains("altro.org/c\n")) // la terza pagina non viene letta
        assertEquals(2, http.requests.count { it.first == "GET" })
        assertTrue(http.requests.first { it.first == "POST" }.third!!.startsWith("q=tasso+euro+dollaro"))
        assertTrue(fp.calls.isEmpty())
    }

    @Test fun duckSearchWithoutPageReading() = runBlocking {
        val (f, http, _) = forager("duckduckgo", localOn = false, pages = 0)
        val out = f.searchAndExtract("tasso euro")
        assertFalse(out.contains("Testo delle pagine")); assertEquals(0, http.requests.count { it.first == "GET" })
    }

    @Test fun autoModeFollowsLocalSwitch() = runBlocking {
        val (off, httpOff, fpOff) = forager("auto", localOn = false, pages = 0)
        assertTrue(off.searchAndExtract("tasso euro").contains("Nativa"))
        assertTrue(httpOff.requests.isEmpty()); assertEquals(1, fpOff.calls.size)
        val (on, httpOn, fpOn) = forager("auto", localOn = true, pages = 0)
        assertTrue(on.searchAndExtract("tasso euro").contains("Titolo A"))
        assertEquals(1, httpOn.requests.size); assertTrue(fpOn.calls.isEmpty())
    }

    @Test fun duckFailureFallsBackToModels() = runBlocking {
        val (f, _, fp) = forager("duckduckgo", localOn = false, pages = 2, ddgOk = false)
        val out = f.searchAndExtract("tasso euro")
        assertTrue(out.contains("Nativa")); assertEquals(1, fp.calls.size)
        assertTrue(fp.calls[0].second.search)
    }

    private val emptyHtml = "<html><head><title>DuckDuckGo</title></head><body><div class=\"no-results\">No results.</div></body></html>"

    @Test fun simplifyQueryStripsOperators() {
        assertEquals("prezzo bitcoin oggi", DuckSearch.simplifyQuery("\"prezzo bitcoin\" AND oggi"))
        assertEquals("tasso euro", DuckSearch.simplifyQuery("site:bce.europa.eu tasso (euro) OR -dollaro"))
        assertEquals(10, DuckSearch.simplifyQuery("a b c d e f g h i j k l m").split(" ").size)
    }

    @Test fun retriesWithSimplifiedQueryWhenNoResults() = runBlocking {
        val http = FakeHttp { _, _, _, body -> HttpResponse(200, if (body!!.contains("%22")) emptyHtml else resultsHtml, emptyMap()) }
        val d = DuckSearch(http, clock = FakeClock(), sleeper = {})
        val o = d.search("\"tasso euro\" AND oggi", 5, "it-it", 5000)
        assertEquals(3, o.results.size)
        assertEquals(2, http.requests.size)
        assertFalse(http.requests[1].third!!.contains("%22"))
    }

    @Test fun noRetryWhenBlockedOrNetwork() = runBlocking {
        val blocked = FakeHttp { _, _, _, _ -> HttpResponse(202, "", emptyMap()) }
        val o = DuckSearch(blocked, clock = FakeClock(), sleeper = {}).search("\"a b\"", 5, "it-it", 5000)
        assertTrue(o.results.isEmpty()); assertEquals(1, blocked.requests.size); assertTrue(o.reason.contains("202"))
        val forbidden = FakeHttp { _, _, _, _ -> HttpResponse(403, "", emptyMap()) }
        DuckSearch(forbidden, clock = FakeClock(), sleeper = {}).search("\"a b\"", 5, "it-it", 5000)
        assertEquals(1, forbidden.requests.size)
    }

    @Test fun reasonWhenBothAttemptsEmpty() = runBlocking {
        val http = FakeHttp { _, _, _, _ -> HttpResponse(200, emptyHtml, emptyMap()) }
        val o = DuckSearch(http, clock = FakeClock(), sleeper = {}).search("\"x y\"", 5, "it-it", 5000)
        assertTrue(o.results.isEmpty()); assertEquals(2, http.requests.size)
        assertTrue(o.reason.contains("query semplificata"))
    }

    @Test fun pausesBetweenSearches() = runBlocking {
        val clock = FakeClock(); val waits = ArrayList<Long>()
        val http = FakeHttp { _, _, _, _ -> HttpResponse(200, resultsHtml, emptyMap()) }
        val d = DuckSearch(http, clock = clock, sleeper = { waits.add(it); clock.advance(it) }, minGapMs = 2500)
        d.search("uno", 5, "it-it", 5000)
        assertTrue(waits.isEmpty())
        d.search("due", 5, "it-it", 5000)
        assertEquals(1, waits.size); assertTrue(waits[0] in 2400..2500)
    }

    @Test fun logsQueriesUrlsAndPageReasons() = runBlocking {
        val lines = ArrayList<String>(); val old = CoreLog.sink
        CoreLog.sink = { l, m -> lines.add("$l $m") }
        try {
            val http = FakeHttp { m, u, _, _ -> when {
                m == "POST" -> HttpResponse(200, resultsHtml, emptyMap())
                u.contains("example.com") -> HttpResponse(200, pageHtml, mapOf("content-type" to "text/html"))
                else -> HttpResponse(403, "", emptyMap())
            } }
            val d = DuckSearch(http, clock = FakeClock(), sleeper = {})
            val o = d.search("tasso euro", 5, "it-it", 5000)
            d.readPages(listOf(o.results[0].url, o.results[1].url), 3000, 5000)
        } finally { CoreLog.sink = old }
        val all = lines.joinToString("\n")
        assertTrue(all.contains("Cerco: 'tasso euro'"))
        assertTrue(all.contains("https://example.com/a?x=1&y=2"))
        assertTrue(all.contains("Pagina letta: https://example.com/a"))
        assertTrue(all.contains("Pagina non letta: https://esempio.it/b — HTTP 403"))
    }
}
