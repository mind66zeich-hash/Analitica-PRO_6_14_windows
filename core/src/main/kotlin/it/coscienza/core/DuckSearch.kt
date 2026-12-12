package it.coscienza.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.net.URLDecoder
import java.net.URLEncoder

data class DuckResult(val title: String, val snippet: String, val url: String)

/**
 * Ricerca DuckDuckGo senza chiavi, equivalente a `DDGS().text()` della libreria Python ddgs: legge la pagina HTML dei
 * risultati (html.duckduckgo.com) e, se richiesto, scarica il testo delle prime pagine trovate.
 * Non è un'API ufficiale: se DuckDuckGo cambia la pagina o limita le richieste, restituisce un elenco vuoto e il
 * chiamante ripiega sulla ricerca dei modelli.
 */
/** Esito di una ricerca: i risultati e, se mancano, il motivo (mostrato nel registro e usato per decidere il ripiego). */
data class DuckOutcome(val results: List<DuckResult>, val reason: String = "")

/** Motore di ricerca web senza chiavi usato dal WebForager (DuckDuckGo diretto oppure server ddgs). */
interface WebEngine {
    val label: String
    suspend fun search(query: String, maxResults: Int, region: String, timeoutMs: Int): DuckOutcome
    suspend fun readPages(urls: List<String>, maxChars: Int, timeoutMs: Int): List<Pair<String, String>>
}

class DuckSearch(
    private val http: HttpTransport,
    private val baseUrl: String = "https://html.duckduckgo.com/html/",
    private val clock: Clock = RealClock,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val minGapMs: Long = 2500L
) : WebEngine {
    override val label = "DuckDuckGo"
    private enum class Kind { OK, NO_RESULTS, BLOCKED, HTTP_ERROR, NETWORK }
    private class Attempt(val results: List<DuckResult>, val kind: Kind, val reason: String)

    private val paceLock = Mutex()
    private var lastRequestAt = 0L

    /** Pausa minima tra due richieste a DuckDuckGo, per non farsi limitare. */
    private suspend fun pace() = paceLock.withLock {
        val wait = lastRequestAt + minGapMs - clock.nowMs()
        if (lastRequestAt > 0 && wait > 0) {
            CoreLog.i("   [DUCKDUCKGO] Pausa di ${"%.1f".format(wait / 1000.0)} s tra le ricerche (per non essere limitati).")
            sleeper(wait)
        }
        lastRequestAt = clock.nowMs()
    }

    /**
     * Cerca `query`; se DuckDuckGo risponde ma non trova nulla (di solito per virgolette, operatori o frasi troppo lunghe)
     * riprova una volta con la query semplificata. Con blocchi o errori di rete non riprova: peggiorerebbe il limite.
     */
    override suspend fun search(query: String, maxResults: Int, region: String, timeoutMs: Int): DuckOutcome {
        val first = attempt(query, maxResults, region, timeoutMs)
        if (first.results.isNotEmpty()) return DuckOutcome(first.results)
        val simple = simplifyQuery(query)
        if (first.kind != Kind.NO_RESULTS || simple.isBlank() || simple == query.trim()) return DuckOutcome(emptyList(), first.reason)
        CoreLog.i("   [DUCKDUCKGO] Riprovo con la query semplificata (senza virgolette né operatori, al massimo 10 parole): '$simple'")
        val second = attempt(simple, maxResults, region, timeoutMs)
        return if (second.results.isNotEmpty()) DuckOutcome(second.results)
        else DuckOutcome(emptyList(), "query originale: ${first.reason}; query semplificata: ${second.reason}")
    }

    private suspend fun attempt(query: String, maxResults: Int, region: String, timeoutMs: Int): Attempt {
        pace()
        CoreLog.i("   [DUCKDUCKGO] Cerco: '$query'")
        val form = "q=" + URLEncoder.encode(query, "UTF-8") + "&b=" + (if (region.isNotBlank()) "&kl=" + URLEncoder.encode(region, "UTF-8") else "")
        val resp = try {
            http.request("POST", baseUrl, BROWSER_HEADERS + mapOf("Content-Type" to "application/x-www-form-urlencoded"), form, timeoutMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            val why = "rete non raggiungibile o troppo lenta (${e.message ?: e.javaClass.simpleName})"
            CoreLog.w("   [DUCKDUCKGO] $why")
            return Attempt(emptyList(), Kind.NETWORK, why)
        }
        if (resp.code != 200) {
            val limited = resp.code == 202 || resp.code == 429
            val why = when {
                limited -> "DuckDuckGo ha limitato le richieste (HTTP ${resp.code}): blocco temporaneo"
                resp.code == 403 -> "accesso negato da DuckDuckGo (HTTP 403)"
                else -> "risposta HTTP ${resp.code} di DuckDuckGo"
            }
            CoreLog.w("   [DUCKDUCKGO] $why")
            return Attempt(emptyList(), if (limited || resp.code == 403) Kind.BLOCKED else Kind.HTTP_ERROR, why)
        }
        val results = parseResults(resp.body, maxResults)
        if (results.isNotEmpty()) {
            CoreLog.i("   [DUCKDUCKGO] HTTP 200: ${results.size} risultati per '$query':")
            for (r in results) CoreLog.i("      • ${Text.truncate(r.title, 80)} — ${Text.truncate(r.url, 140)}")
            return Attempt(results, Kind.OK, "")
        }
        val body = resp.body
        val (kind, why) = when {
            BLOCK_MARKERS.containsMatchIn(body) -> Kind.BLOCKED to "DuckDuckGo chiede una verifica anti-robot (blocco temporaneo)"
            NO_RESULTS_MARKERS.containsMatchIn(body) -> Kind.NO_RESULTS to "DuckDuckGo non ha trovato risultati per questa query"
            else -> Kind.NO_RESULTS to "pagina ricevuta (${body.length} caratteri, titolo «${pageTitle(body)}») ma senza risultati leggibili"
        }
        CoreLog.w("   [DUCKDUCKGO] Nessun risultato per '$query': $why")
        return Attempt(emptyList(), kind, why)
    }

    /** Scarica e riduce a testo le prime pagine (in parallelo); le pagine non leggibili sono saltate e il motivo va nel registro. */
    override suspend fun readPages(urls: List<String>, maxChars: Int, timeoutMs: Int): List<Pair<String, String>> = coroutineScope {
        urls.map { u ->
            async {
                val (text, why) = readOne(u, maxChars, timeoutMs)
                if (text != null) CoreLog.i("   [DUCKDUCKGO] Pagina letta: $u (${text.length} caratteri)")
                else CoreLog.w("   [DUCKDUCKGO] Pagina non letta: $u — $why")
                if (text != null) u to text else null
            }
        }.mapNotNull { it.await() }
    }

    private suspend fun readOne(u: String, maxChars: Int, timeoutMs: Int): Pair<String?, String> = try {
        val resp = http.request("GET", u, BROWSER_HEADERS, null, timeoutMs)
        val type = resp.headers["content-type"].orEmpty().lowercase()
        when {
            resp.code != 200 -> null to "HTTP ${resp.code}"
            type.isNotEmpty() && !type.contains("html") && !type.contains("text/plain") -> null to "non è una pagina web (${type.substringBefore(';')})"
            else -> {
                val text = if (type.contains("text/plain")) Text.truncate(resp.body.trim(), maxChars) else htmlToText(resp.body, maxChars)
                if (text.length < 80) null to "poco testo leggibile (${text.length} caratteri: pagina dinamica o protetta)" else text to ""
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        null to "rete: ${e.message ?: e.javaClass.simpleName}"
    } catch (e: Exception) {
        null to "errore: ${e.message ?: e.javaClass.simpleName}"
    }

    companion object {
        private val BLOCK_MARKERS = Regex("(?i)anomaly-modal|bots use duckduckgo|unusual traffic|captcha|challenge-form")
        private val NO_RESULTS_MARKERS = Regex("(?i)no\\s+(more\\s+)?results|nessun\\s+risultato|did not match any|class=\"no-results\"|no-results")
        private val TITLE = Regex("(?is)<title[^>]*>(.*?)</title>")

        private fun pageTitle(html: String): String = TITLE.find(html)?.groupValues?.get(1)?.let { plain(it) }?.take(60).orEmpty().ifEmpty { "senza titolo" }

        /** Query semplificata: senza virgolette, parentesi, operatori (AND, OR, NOT, -, site:…) e al massimo 10 parole. */
        fun simplifyQuery(q: String): String {
            var t = q.replace(Regex("[\"“”„()]"), " ")
            t = t.replace(Regex("\\b(AND|OR|NOT)\\b"), " ")
            t = t.replace(Regex("(?i)\\b(site|intitle|inurl|filetype|inbody):\\S*"), " ")
            t = t.replace(Regex("(^|\\s)-\\S+"), " ").replace(Regex("(^|\\s)\\++(?=\\S)"), "$1")
            return t.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(10).joinToString(" ")
        }

        private val BROWSER_HEADERS = mapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36",
            "Accept" to "text/html,application/xhtml+xml",
            "Accept-Language" to "it-IT,it;q=0.9,en;q=0.5"
        )
        private val ANCHOR = Regex("""<a\b([^>]*)>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        private val HREF = Regex("""href\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
        private val TAGS = Regex("""<[^>]+>""")
        private val DROP_BLOCKS = Regex(
            """<(script|style|noscript|svg|nav|header|footer|aside|form|iframe|template)\b.*?</\1\s*>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        private val COMMENTS = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
        private val MAIN_BLOCK = Regex("""<(main|article)\b[^>]*>(.*?)</\1\s*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        private val BREAKS = Regex("""</?(p|div|br|li|ul|ol|h[1-6]|tr|section|blockquote|pre|table)\b[^>]*>""", RegexOption.IGNORE_CASE)
        private val NUM_ENTITY = Regex("""&#(x?)([0-9a-fA-F]+);""")

        private val NAMED = mapOf(
            "egrave" to "è", "eacute" to "é", "agrave" to "à", "aacute" to "á", "igrave" to "ì", "iacute" to "í",
            "ograve" to "ò", "oacute" to "ó", "ugrave" to "ù", "uacute" to "ú", "Egrave" to "È", "Eacute" to "É",
            "Agrave" to "À", "Igrave" to "Ì", "Ograve" to "Ò", "Ugrave" to "Ù", "ecirc" to "ê", "acirc" to "â",
            "ccedil" to "ç", "ntilde" to "ñ", "ouml" to "ö", "uuml" to "ü", "auml" to "ä", "euml" to "ë", "iuml" to "ï",
            "euro" to "€", "pound" to "£", "yen" to "¥", "cent" to "¢", "copy" to "©", "reg" to "®", "trade" to "™",
            "deg" to "°", "plusmn" to "±", "times" to "×", "divide" to "÷", "middot" to "·", "bull" to "•", "sect" to "§",
            "ldquo" to "“", "rdquo" to "”", "sbquo" to "‚", "bdquo" to "„", "percnt" to "%"
        )
        private val NAMED_ENTITY = Regex("""&([A-Za-z]+);""")

        fun decodeEntities(s: String): String {
            var t = NUM_ENTITY.replace(s) {
                val cp = it.groupValues[2].toIntOrNull(if (it.groupValues[1].isEmpty()) 10 else 16)
                if (cp != null && cp in 1..0x10FFFF) String(Character.toChars(cp)) else " "
            }
            t = NAMED_ENTITY.replace(t) { NAMED[it.groupValues[1]] ?: it.value }
            t = t.replace("&nbsp;", " ").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&hellip;", "…").replace("&ndash;", "–").replace("&mdash;", "—")
                .replace("&laquo;", "«").replace("&raquo;", "»").replace("&rsquo;", "'").replace("&lsquo;", "'")
                .replace("&amp;", "&")
            return t
        }

        private fun plain(html: String): String = decodeEntities(TAGS.replace(html, "")).replace(Regex("\\s+"), " ").trim()

        /** Indirizzo reale: DuckDuckGo avvolge i link in //duckduckgo.com/l/?uddg=<indirizzo codificato>. */
        internal fun realUrl(href: String): String? {
            var h = decodeEntities(href.trim())
            if (h.startsWith("//")) h = "https:$h"
            if (h.contains("duckduckgo.com/y.js")) return null // inserzione
            if (h.contains("duckduckgo.com/l/")) {
                val q = h.substringAfter('?', "")
                val raw = q.split('&').firstOrNull { it.startsWith("uddg=") }?.substringAfter("uddg=") ?: return null
                h = try { URLDecoder.decode(raw, "UTF-8") } catch (e: Exception) { return null }
            }
            return if (h.startsWith("http://") || h.startsWith("https://")) h else null
        }

        fun parseResults(html: String, max: Int): List<DuckResult> {
            val out = ArrayList<DuckResult>()
            val seen = HashSet<String>()
            var title: String? = null
            var url: String? = null
            var snippet = ""
            var isAd = false
            fun flush() {
                val t = title; val u = url
                if (t != null && u != null && !isAd && seen.add(u)) out.add(DuckResult(t, snippet, u))
                title = null; url = null; snippet = ""; isAd = false
            }
            for (m in ANCHOR.findAll(html)) {
                val attrs = m.groupValues[1]
                val cls = Regex("""class\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE).find(attrs)?.groupValues?.get(1).orEmpty()
                val href = HREF.find(attrs)?.groupValues?.get(1).orEmpty()
                when {
                    cls.contains("result__a") -> {
                        flush()
                        val u = realUrl(href)
                        isAd = u == null
                        title = plain(m.groupValues[2]).ifEmpty { "Articolo" }
                        url = u ?: href
                    }
                    cls.contains("result__snippet") && title != null -> snippet = plain(m.groupValues[2])
                }
                if (out.size >= max) break
            }
            if (out.size < max) flush()
            return out.take(max)
        }

        /** Testo leggibile di una pagina: toglie script, menu e piè di pagina, preferisce <main>/<article>. */
        fun htmlToText(html: String, maxChars: Int): String {
            var h = COMMENTS.replace(html, " ")
            h = DROP_BLOCKS.replace(h, " ")
            val main = MAIN_BLOCK.findAll(h).map { it.groupValues[2] }.maxByOrNull { it.length }
            if (main != null && main.length > 400) h = main
            h = BREAKS.replace(h, "\n")
            val text = decodeEntities(TAGS.replace(h, " "))
            val lines = text.lines().map { it.replace(Regex("[ \\t\\u00A0]+"), " ").trim() }.filter { it.length >= 25 }
            return Text.truncate(lines.joinToString("\n"), maxChars)
        }
    }
}
