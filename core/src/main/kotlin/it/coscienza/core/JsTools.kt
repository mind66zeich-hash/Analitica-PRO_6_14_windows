package it.coscienza.core

import java.io.File

/**
 * JavaScript compresso (minificato): riformattazione leggibile e lettura delle source map.
 * La riformattazione non cambia il significato del codice: serve solo a leggerlo (non è pensata per essere eseguita).
 */
object JsTools {
    /** Codice minificato: righe lunghissime o pochissime righe per tanto testo. */
    fun isMinified(text: String): Boolean {
        if (text.length < 2000) return false
        val lines = text.lineSequence().toList()
        val longest = lines.maxOf { it.length }
        return longest > 1000 || text.length / maxOf(1, lines.size) > 250
    }

    private val KEYWORDS_BEFORE_REGEX = setOf("return", "typeof", "instanceof", "in", "of", "new", "delete", "void", "throw", "case", "do", "else", "yield", "await")
    private val SPACED_OPS = setOf(
        "=", "==", "===", "!=", "!==", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "**=", "<<=", ">>=", ">>>=", "&&=", "||=", "??=",
        "=>", "&&", "||", "??", "?", "<", ">", "<=", ">=", "+", "-", "*", "/", "%", "**", "&", "|", "^", "<<", ">>", ">>>"
    )
    private val OPS = listOf(">>>=", "...", "===", "!==", "**=", "<<=", ">>=", ">>>", "&&=", "||=", "??=", "=>", "==", "!=", "<=", ">=", "&&", "||", "??",
        "?.", "++", "--", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "**", "<<", ">>")

    private enum class T { WORD, STR, COMMENT, PUNCT, REGEX }
    private data class Tok(val t: T, val s: String, val nlBefore: Boolean)

    private fun tokenize(src: String): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        val n = src.length
        var nl = false
        fun prevSignificant(): Tok? = out.lastOrNull { it.t != T.COMMENT }
        fun regexAllowed(): Boolean {
            val p = prevSignificant() ?: return true
            return when (p.t) {
                T.WORD -> p.s in KEYWORDS_BEFORE_REGEX
                T.STR, T.REGEX -> false
                T.PUNCT -> p.s !in setOf(")", "]", "}", "++", "--")
                else -> true
            }
        }
        while (i < n) {
            val c = src[i]
            when {
                c == '\n' -> { nl = true; i++ }
                c.isWhitespace() -> i++
                c == '/' && i + 1 < n && src[i + 1] == '/' -> {
                    val e = src.indexOf('\n', i).let { if (it < 0) n else it }
                    out.add(Tok(T.COMMENT, src.substring(i, e).trimEnd(), nl)); nl = true; i = e
                }
                c == '/' && i + 1 < n && src[i + 1] == '*' -> {
                    val e = src.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                    out.add(Tok(T.COMMENT, src.substring(i, e), nl)); nl = false; i = e
                }
                c == '"' || c == '\'' -> {
                    var j = i + 1
                    while (j < n && src[j] != c && src[j] != '\n') { if (src[j] == '\\') j++; j++ }
                    j = minOf(n, j + 1)
                    out.add(Tok(T.STR, src.substring(i, j), nl)); nl = false; i = j
                }
                c == '`' -> {
                    var j = i + 1
                    var depth = 0
                    while (j < n) {
                        val d = src[j]
                        if (d == '\\') { j += 2; continue }
                        if (depth == 0 && d == '`') break
                        if (d == '$' && j + 1 < n && src[j + 1] == '{') { depth++; j += 2; continue }
                        if (depth > 0 && d == '{') depth++
                        if (depth > 0 && d == '}') depth--
                        j++
                    }
                    j = minOf(n, j + 1)
                    out.add(Tok(T.STR, src.substring(i, j), nl)); nl = false; i = j
                }
                c == '/' && regexAllowed() -> {
                    var j = i + 1
                    var inClass = false
                    while (j < n && src[j] != '\n') {
                        val d = src[j]
                        if (d == '\\') { j += 2; continue }
                        if (d == '[') inClass = true else if (d == ']') inClass = false
                        else if (d == '/' && !inClass) break
                        j++
                    }
                    if (j < n && src[j] == '/') {
                        j++
                        while (j < n && src[j].isLetter()) j++
                        out.add(Tok(T.REGEX, src.substring(i, j), nl)); nl = false; i = j
                    } else { out.add(Tok(T.PUNCT, "/", nl)); nl = false; i++ }
                }
                c.isLetterOrDigit() || c == '_' || c == '$' || c == '#' || c == '@' || (c == '.' && i + 1 < n && src[i + 1].isDigit()) -> {
                    var j = i + 1
                    while (j < n && (src[j].isLetterOrDigit() || src[j] == '_' || src[j] == '$' ||
                            (src[j] == '.' && src[i].isDigit()) ||
                            ((src[j] == '+' || src[j] == '-') && src[i].isDigit() && (src[j - 1] == 'e' || src[j - 1] == 'E') && !src.startsWith("0x", i, true)))) j++
                    out.add(Tok(T.WORD, src.substring(i, j), nl)); nl = false; i = j
                }
                else -> {
                    val op = OPS.firstOrNull { src.startsWith(it, i) } ?: c.toString()
                    out.add(Tok(T.PUNCT, op, nl)); nl = false; i += op.length
                }
            }
        }
        return out
    }

    /** Riformatta il codice: a capo dopo «;», «{» e «}», rientri, spazi intorno agli operatori. */
    fun beautify(src: String, indentUnit: String = "  "): String {
        val toks = tokenize(src.replace("\r\n", "\n"))
        val sb = StringBuilder()
        var indent = 0
        var paren = 0                 // parentesi tonde aperte (dentro un for il «;» non va a capo)
        var ternary = 0               // «?» in attesa del loro «:»
        val parenAtBrace = ArrayList<Int>()
        val ternaryAtBrace = ArrayList<Int>()
        var lineStart = true
        fun newline() {
            while (sb.isNotEmpty() && sb.last() == ' ') sb.setLength(sb.length - 1)
            if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
            lineStart = true
        }
        fun write(s: String) {
            if (lineStart) { repeat(indent) { sb.append(indentUnit) }; lineStart = false }
            sb.append(s)
        }
        fun space() { if (!lineStart && sb.isNotEmpty() && sb.last() != ' ' && sb.last() != '\n') sb.append(' ') }
        var prev: Tok? = null
        for ((k, tok) in toks.withIndex()) {
            val next = toks.getOrNull(k + 1)
            if (tok.nlBefore && !lineStart && paren == 0 && tok.s != "}" && prev?.s != "{" && prev?.s != ",") newline()
            when (tok.t) {
                T.COMMENT -> {
                    if (tok.s.startsWith("//")) { if (!lineStart) space(); write(tok.s); newline() }
                    else { if (tok.nlBefore) newline() else space(); write(tok.s); if (tok.s.contains('\n')) newline() else space() }
                }
                T.WORD, T.STR, T.REGEX -> {
                    val p = prev
                    if (p != null && !lineStart && (p.t == T.WORD || p.t == T.STR || p.t == T.REGEX || (p.t == T.PUNCT && p.s in setOf(")", "]") && tok.t == T.WORD)))
                        space()
                    write(tok.s)
                }
                T.PUNCT -> when (tok.s) {
                    "{" -> {
                        space(); write("{"); indent++; parenAtBrace.add(paren); paren = 0; ternaryAtBrace.add(ternary); ternary = 0
                        if (next?.s == "}") { /* blocco vuoto: {} sulla stessa riga */ } else newline()
                    }
                    "}" -> {
                        indent = maxOf(0, indent - 1)
                        paren = parenAtBrace.removeLastOrNull() ?: 0
                        ternary = ternaryAtBrace.removeLastOrNull() ?: 0
                        if (prev?.s != "{") newline()
                        write("}")
                        when {
                            next == null -> newline()
                            next.t == T.WORD && next.s in setOf("else", "catch", "finally", "while") -> space()
                            next.t == T.PUNCT && next.s in setOf(")", ";", ",", ".", "]", "?.", "(", ":") -> {}
                            next.t == T.PUNCT && next.s in SPACED_OPS -> {}
                            else -> newline()
                        }
                    }
                    ";" -> { write(";"); ternary = 0; if (paren > 0) space() else newline() }
                    "(" -> {
                        val p = prev
                        if (p != null && p.t == T.WORD && p.s in setOf("if", "for", "while", "switch", "catch", "return", "typeof", "await", "in", "of")) space()
                        else if (p != null && p.t == T.PUNCT && p.s in SPACED_OPS + setOf(",", ":")) space()
                        write("("); paren++
                    }
                    ")" -> { write(")"); paren = maxOf(0, paren - 1) }
                    "[" -> { if (prev?.t == T.PUNCT && prev.s in SPACED_OPS + setOf(",", ":")) space(); write("[") }
                    "]", ".", "?." -> write(tok.s)
                    "," -> {
                        write(",")
                        // sequenze lunghe («var a=…, b=…, c=…» dei file minificati): a capo fuori dalle parentesi
                        if (paren == 0 && sb.length - sb.lastIndexOf("\n") > 120) newline() else space()
                    }
                    ":" -> { if (ternary > 0) { ternary--; space() }; write(":"); space() }
                    "!", "~", "...", "++", "--" -> {
                        if (prev?.t == T.PUNCT && prev.s in SPACED_OPS + setOf(",", ":")) space()
                        else if (prev?.t == T.WORD && prev.s in KEYWORDS_BEFORE_REGEX) space()
                        write(tok.s)
                    }
                    else -> {
                        val unary = (tok.s == "-" || tok.s == "+") && (prev == null || (prev.t == T.PUNCT && prev.s !in setOf(")", "]")) || (prev.t == T.WORD && prev.s in KEYWORDS_BEFORE_REGEX))
                        if (tok.s == "?") ternary++
                        if (tok.s in SPACED_OPS && !unary) { space(); write(tok.s); space() }
                        else { if (unary && prev?.t == T.PUNCT && prev.s in SPACED_OPS + setOf(",", ":")) space(); write(tok.s) }
                    }
                }
            }
            prev = if (tok.t == T.COMMENT) prev else tok
        }
        return sb.toString().replace(Regex("[ \\t]+\n"), "\n").trim() + "\n"
    }

    // ─── source map ───

    data class SourceMap(val file: String, val sources: List<String>, val contents: List<String?>, val names: Int) {
        val hasContents: Boolean get() = contents.any { !it.isNullOrEmpty() }
    }

    fun parseSourceMap(json: String): SourceMap? {
        val m = Json.parseOrNull(json).jMap() ?: return null
        val sections = m["sections"].jList()
        if (sections != null) {        // source map indicizzata: si uniscono le sezioni
            val parts = sections.mapNotNull { s -> s.jMap()?.get("map")?.let { parseSourceMap(Json.stringify(it)) } }
            if (parts.isEmpty()) return null
            return SourceMap(m["file"].jStr() ?: "", parts.flatMap { it.sources }, parts.flatMap { it.contents }, parts.sumOf { it.names })
        }
        val sources = m["sources"].jList()?.map { it.jStr() ?: "" } ?: return null
        val root = m["sourceRoot"].jStr().orEmpty()
        val contents = m["sourcesContent"].jList()?.map { it.jStr() } ?: emptyList()
        return SourceMap(m["file"].jStr() ?: "", sources.map { if (root.isNotEmpty() && !it.contains("://")) root.trimEnd('/') + "/" + it else it },
            sources.indices.map { contents.getOrNull(it) }, m["names"].jList()?.size ?: 0)
    }

    private val MAP_URL = Regex("[#@]\\s*sourceMappingURL\\s*=\\s*(\\S+)")

    /** Source map collegata al file JS: incorporata (data:…base64) o in un file accanto (nome.js.map o l'indirizzo indicato). */
    fun findSourceMap(jsFile: File, text: String): Pair<SourceMap, String>? {
        val tail = text.takeLast(4096) + "\n" + text.take(512)
        val url = MAP_URL.findAll(tail).lastOrNull()?.groupValues?.get(1)
        if (url != null && url.startsWith("data:")) {
            val comma = url.indexOf(',')
            if (comma > 0) {
                val meta = url.substring(5, comma)
                val payload = url.substring(comma + 1)
                val json = try {
                    if (meta.contains("base64")) String(java.util.Base64.getDecoder().decode(payload), Charsets.UTF_8)
                    else java.net.URLDecoder.decode(payload, "UTF-8")
                } catch (_: Exception) { null }
                json?.let { parseSourceMap(it) }?.let { return it to "incorporata nel file" }
            }
        }
        val candidates = ArrayList<File>()
        if (url != null && !url.contains("://") && !url.startsWith("data:")) candidates.add(File(jsFile.parentFile, url.substringBefore('?')))
        candidates.add(File(jsFile.path + ".map"))
        for (f in candidates) {
            if (!f.isFile || f.length() > 64L * 1024 * 1024) continue
            val sm = try { parseSourceMap(f.readText()) } catch (_: Exception) { null } ?: continue
            return sm to "dal file ${f.name}"
        }
        return null
    }

    /** Percorso sicuro (dentro la cartella di destinazione) per un sorgente della source map, es. «webpack:///./src/a.js» → «src/a.js». */
    fun safeSourcePath(source: String, index: Int): String {
        var s = source.substringAfter("://").replace('\\', '/')
        s = s.split('/').filter { it.isNotEmpty() && it != "." && it != ".." && !it.contains(':') }.joinToString("/")
        s = s.replace(Regex("[^\\w./@+-]"), "_")
        if (s.isEmpty()) s = "sorgente_$index.js"
        return s
    }

    /** Testo per un allegato .map: elenco dei sorgenti e il loro contenuto originale, se incluso. */
    fun describeSourceMap(sm: SourceMap, origin: String, maxChars: Int): String {
        val sb = StringBuilder("Source map ($origin): ${sm.sources.size} file originali" +
            (if (sm.file.isNotEmpty()) " per «${sm.file}»" else "") +
            (if (sm.hasContents) ", con il codice originale incluso." else ", senza il codice originale (solo i nomi dei file).") + "\n")
        val own = sm.sources.indices.sortedBy { if (sm.sources[it].contains("node_modules")) 1 else 0 }
        val paths = own.map { safeSourcePath(sm.sources[it], it) }
        val mine = paths.filter { !it.contains("node_modules") }
        var prefix = mine.firstOrNull()?.substringBeforeLast('/', "")?.let { if (it.isEmpty()) "" else "$it/" } ?: ""
        while (prefix.isNotEmpty() && !mine.all { it.startsWith(prefix) }) prefix = prefix.dropLast(1).substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        if (prefix.isNotEmpty()) sb.append("Cartella comune: $prefix\n")
        sb.append("File: ").append(Text.truncate(paths.take(150).joinToString(", ") { it.removePrefix(prefix) }, maxOf(500, maxChars / 6)))
        if (sm.sources.size > 150) sb.append(" … e altri ${sm.sources.size - 150}")
        sb.append("\n")
        if (sm.hasContents) {
            for (i in own) {
                val c = sm.contents[i] ?: continue
                if (sb.length > maxChars) { sb.append("\n[Altri file non inclusi per limite di lunghezza: scrivi «decompila» con il percorso del file per salvarli tutti in una cartella.]\n"); break }
                sb.append("\n--- ").append(safeSourcePath(sm.sources[i], i)).append(" ---\n").append(c.trimEnd()).append('\n')
            }
        }
        return sb.toString()
    }
}
