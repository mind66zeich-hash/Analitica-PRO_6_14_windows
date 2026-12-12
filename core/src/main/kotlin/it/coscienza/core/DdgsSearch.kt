package it.coscienza.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.IOException
import java.net.URLEncoder

/**
 * Ricerca tramite il server della libreria Python ddgs (`pip install "ddgs[api]"`, poi `ddgs api --host 127.0.0.1 --port 4479`).
 * È lo stesso motore di `DDGS().text()` della versione Python: interroga più motori (Wikipedia, Bing, Brave, DuckDuckGo,
 * Mojeek, Yahoo…) presentandosi come un browser vero (client primp), quindi non subisce i blocchi «HTTP 202» che
 * DuckDuckGo applica alle connessioni Java. Anche il testo delle pagine si legge dal server (/extract).
 *  GET {base}/search/text?query=…&region=…&max_results=…&backend=auto → {"results":[{"title","href","body"}]}
 *  GET {base}/extract?url=…&fmt=text_plain                             → {"url","content"}
 */
class DdgsSearch(private val http: HttpTransport, private val config: AppConfig) : WebEngine {
    override val label = "ddgs"

    private val base: String get() = config.str("INVESTIGATION_LOOP.ddgs_url", "http://127.0.0.1:4479").trim().trimEnd('/')
    private val backend: String get() = config.str("INVESTIGATION_LOOP.ddgs_backend", "auto").trim().ifEmpty { "auto" }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    override suspend fun search(query: String, maxResults: Int, region: String, timeoutMs: Int): DuckOutcome {
        CoreLog.i("   [DDGS] Cerco: '$query'")
        val url = "$base/search/text?query=${enc(query)}&max_results=$maxResults&backend=${enc(backend)}" +
            (if (region.isNotBlank()) "&region=${enc(region)}" else "")
        val resp = try {
            http.request("GET", url, mapOf("Accept" to "application/json"), null, timeoutMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val why = "server ddgs non raggiungibile su $base (avvialo con: ddgs api --host 127.0.0.1 --port 4479): ${e.message ?: e.javaClass.simpleName}"
            CoreLog.w("   [DDGS] $why")
            return DuckOutcome(emptyList(), why)
        }
        if (resp.code != 200) {
            val detail = Json.parseOrNull(resp.body).jMap()?.get("detail").jStr() ?: Text.truncate(resp.body, 160)
            val why = "server ddgs: HTTP ${resp.code} ($detail)"
            CoreLog.w("   [DDGS] $why")
            return DuckOutcome(emptyList(), why)
        }
        val items = Json.parseOrNull(resp.body).jMap()?.get("results").jList()
            ?: return DuckOutcome(emptyList(), "server ddgs: risposta non valida")
        val results = items.mapNotNull { it.jMap() }.mapNotNull { m ->
            val href = (m["href"].jStr() ?: m["url"].jStr()).orEmpty().trim()
            if (href.isEmpty()) null else DuckResult((m["title"].jStr() ?: href).trim(), (m["body"].jStr() ?: "").trim(), href)
        }.take(maxResults)
        if (results.isEmpty()) return DuckOutcome(emptyList(), "ddgs non ha trovato risultati per questa query")
        CoreLog.i("   [DDGS] ${results.size} risultati per '$query':")
        for (r in results) CoreLog.i("      • ${Text.truncate(r.title, 80)} — ${Text.truncate(r.url, 140)}")
        return DuckOutcome(results)
    }

    override suspend fun readPages(urls: List<String>, maxChars: Int, timeoutMs: Int): List<Pair<String, String>> = coroutineScope {
        urls.map { u ->
            async {
                val (text, why) = readOne(u, maxChars, timeoutMs)
                if (text != null) CoreLog.i("   [DDGS] Pagina letta: $u (${text.length} caratteri)") else CoreLog.w("   [DDGS] Pagina non letta: $u — $why")
                if (text != null) u to text else null
            }
        }.mapNotNull { it.await() }
    }

    private suspend fun readOne(u: String, maxChars: Int, timeoutMs: Int): Pair<String?, String> = try {
        val resp = http.request("GET", "$base/extract?url=${enc(u)}&fmt=text_plain", mapOf("Accept" to "application/json"), null, timeoutMs)
        if (resp.code != 200) null to "server ddgs: HTTP ${resp.code}"
        else {
            val content = Json.parseOrNull(resp.body).jMap()?.get("content").jStr().orEmpty()
            val text = Text.truncate(content.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n"), maxChars)
            if (text.length < 80) null to "poco testo leggibile (${text.length} caratteri)" else text to ""
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        null to "rete: ${e.message ?: e.javaClass.simpleName}"
    }
}
