package it.coscienza.desktop

/**
 * Markdown delle risposte → pezzi da mostrare: testo (HTML per JEditorPane, sottoinsieme che Swing sa disegnare)
 * e blocchi di codice (mostrati a parte, con scorrimento orizzontale e «Copia»).
 * Riconosce: titoli, grassetto, corsivo, codice in linea, elenchi puntati e numerati, citazioni, tabelle semplici,
 * link e indirizzi web, blocchi ``` e i blocchi di modifica (<<<<<<< CERCA … >>>>>>> FINE).
 */
object Markdown {
    sealed class Seg {
        data class Text(val md: String) : Seg()
        data class Code(val lang: String, val code: String, val label: String = "") : Seg()
    }

    private val FENCE = Regex("^\\s*(```+|~~~+)\\s*([\\w.+#-]*)\\s*$")
    private val EDIT_START = Regex("^\\s*<{5,9}\\s*(CERCA|SEARCH|ORIGINALE)?\\s*$", RegexOption.IGNORE_CASE)
    private val EDIT_END = Regex("^\\s*>{5,9}\\s*(FINE|SOSTITUISCI|REPLACE|END)?\\s*$", RegexOption.IGNORE_CASE)
    private val THINK = Regex("(?s)<think>.*?</think>")

    fun segments(markdown: String): List<Seg> {
        val lines = THINK.replace(markdown, "").replace("\r\n", "\n").trim('\n').split('\n')
        val out = ArrayList<Seg>()
        val text = ArrayList<String>()
        fun flush() { if (text.any { it.isNotBlank() }) out.add(Seg.Text(text.joinToString("\n").trim('\n'))); text.clear() }
        var i = 0
        while (i < lines.size) {
            val f = FENCE.matchEntire(lines[i])
            if (f != null) {
                val fence = f.groupValues[1]
                val body = ArrayList<String>(); var k = i + 1
                while (k < lines.size && lines[k].trim() != fence) { body.add(lines[k]); k++ }
                flush(); out.add(Seg.Code(f.groupValues[2], body.joinToString("\n"))); i = k + 1; continue
            }
            if (EDIT_START.matches(lines[i])) {
                val body = ArrayList<String>(); var k = i
                while (k < lines.size) { body.add(lines[k]); if (EDIT_END.matches(lines[k])) break; k++ }
                flush(); out.add(Seg.Code("", body.joinToString("\n"), "modifica proposta")); i = k + 1; continue
            }
            text.add(lines[i]); i++
        }
        flush()
        return out
    }

    fun escape(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private val CODE_SPAN = Regex("`([^`]+)`")
    private val LINK = Regex("\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)")
    private val URL = Regex("(?<![\"'=>])\\bhttps?://[^\\s<]+[^\\s<.,;:!?)\\]'\"]")
    private val BOLD = Regex("\\*\\*(.+?)\\*\\*|__(.+?)__")
    private val ITALIC = Regex("(?<![\\w*])\\*(?!\\s)([^*]+?)(?<!\\s)\\*(?![\\w*])|(?<![\\w_])_(?!\\s)([^_]+?)(?<!\\s)_(?![\\w_])")

    /** Formattazione in linea: il codice si protegge prima del resto. */
    fun inline(src: String): String {
        val codes = ArrayList<String>()
        var s = CODE_SPAN.replace(src) { m -> codes.add(m.groupValues[1]); "\u0000${codes.size - 1}\u0000" }
        s = escape(s)
        val links = ArrayList<String>()
        s = LINK.replace(s) { m -> links.add("<a href=\"${m.groupValues[2]}\">${m.groupValues[1]}</a>"); "\u0001${links.size - 1}\u0001" }
        s = URL.replace(s) { m -> links.add("<a href=\"${m.value}\">${m.value}</a>"); "\u0001${links.size - 1}\u0001" }
        s = BOLD.replace(s) { m -> "<b>${m.groupValues[1].ifEmpty { m.groupValues[2] }}</b>" }
        s = ITALIC.replace(s) { m -> "<i>${m.groupValues[1].ifEmpty { m.groupValues[2] }}</i>" }
        s = Regex("\u0001(\\d+)\u0001").replace(s) { links[it.groupValues[1].toInt()] }
        s = Regex("\u0000(\\d+)\u0000").replace(s) { "<code>${escape(codes[it.groupValues[1].toInt()])}</code>" }
        return s
    }

    private val HEADING = Regex("^(#{1,6})\\s+(.*)$")
    private val BULLET = Regex("^\\s*[-*•+]\\s+(.*)$")
    private val NUMBER = Regex("^\\s*(\\d+)[.)]\\s+(.*)$")
    private val QUOTE = Regex("^\\s*>\\s?(.*)$")
    private val TABLE_SEP = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

    /** Corpo HTML di un pezzo di testo. */
    fun html(md: String): String {
        val lines = md.split('\n')
        val sb = StringBuilder()
        var i = 0
        val para = ArrayList<String>()
        // spazio solo fra un blocco e l'altro (Swing non conosce :last-child)
        fun gap(): String = if (sb.isEmpty()) "" else " style=\"margin-top: 8px\""
        fun flushPara() { if (para.isNotEmpty()) { sb.append("<p${gap()}>").append(para.joinToString("<br>") { inline(it) }).append("</p>"); para.clear() } }
        while (i < lines.size) {
            val l = lines[i]
            when {
                l.isBlank() -> { flushPara(); i++ }
                HEADING.matches(l) -> {
                    flushPara(); val m = HEADING.matchEntire(l)!!
                    val level = m.groupValues[1].length
                    sb.append("<p class=\"h${minOf(level, 3)}\"${gap()}>").append(inline(m.groupValues[2].trim('#', ' '))).append("</p>"); i++
                }
                BULLET.matches(l) || NUMBER.matches(l) -> {
                    flushPara()
                    val ordered = NUMBER.matches(l)
                    sb.append(if (ordered) "<ol${gap()}>" else "<ul${gap()}>")
                    while (i < lines.size && (if (ordered) NUMBER.matches(lines[i]) else BULLET.matches(lines[i]))) {
                        val item = if (ordered) NUMBER.matchEntire(lines[i])!!.groupValues[2] else BULLET.matchEntire(lines[i])!!.groupValues[1]
                        sb.append("<li>").append(inline(item)).append("</li>"); i++
                    }
                    sb.append(if (ordered) "</ol>" else "</ul>")
                }
                QUOTE.matches(l) -> {
                    flushPara(); val q = ArrayList<String>()
                    while (i < lines.size && QUOTE.matches(lines[i])) { q.add(QUOTE.matchEntire(lines[i])!!.groupValues[1]); i++ }
                    sb.append("<div class=\"quote\"${gap()}>").append(q.joinToString("<br>") { inline(it) }).append("</div>")
                }
                l.trim().startsWith("|") && i + 1 < lines.size && TABLE_SEP.matches(lines[i + 1]) -> {
                    flushPara()
                    fun cells(row: String) = row.trim().trim('|').split('|').map { it.trim() }
                    sb.append("<table cellspacing=\"0\" cellpadding=\"5\"${gap()}><tr>")
                    cells(l).forEach { sb.append("<th>").append(inline(it)).append("</th>") }
                    sb.append("</tr>"); i += 2
                    while (i < lines.size && lines[i].trim().startsWith("|")) {
                        sb.append("<tr>"); cells(lines[i]).forEach { sb.append("<td>").append(inline(it)).append("</td>") }; sb.append("</tr>"); i++
                    }
                    sb.append("</table>")
                }
                else -> { para.add(l); i++ }
            }
        }
        flushPara()
        return sb.toString()
    }

    private val KEYWORDS = setOf(
        "fun", "val", "var", "class", "object", "interface", "if", "else", "when", "for", "while", "return", "import", "package", "try", "catch",
        "finally", "throw", "null", "true", "false", "def", "self", "None", "True", "False", "from", "as", "in", "is", "not", "and", "or", "lambda",
        "function", "const", "let", "new", "this", "public", "private", "protected", "static", "void", "int", "boolean", "String", "synchronized",
        "async", "await", "with", "pass", "break", "continue", "elif", "yield", "struct", "enum", "override", "suspend", "data", "sealed", "internal"
    )
    private val TOKEN = Regex("(//.*$|#(?![!{\\[]).*$|\"(?:[^\"\\\\]|\\\\.)*\"|'(?:[^'\\\\]|\\\\.)*'|\\b\\d+(?:\\.\\d+)?\\b|\\b[A-Za-z_]\\w*\\b)")

    /** Colori semplici del codice: commenti, stringhe, numeri, parole chiave. kind: c=commento, s=stringa, n=numero, k=parola chiave. */
    fun tokens(line: String, lang: String): List<Triple<Int, Int, Char>> {
        val hashComments = lang.lowercase() in setOf("py", "python", "sh", "bash", "shell", "yaml", "yml", "toml", "ini", "r", "ruby", "rb", "")
        val out = ArrayList<Triple<Int, Int, Char>>()
        for (m in TOKEN.findAll(line)) {
            val t = m.value
            val kind = when {
                t.startsWith("//") -> 'c'
                t.startsWith("#") -> if (hashComments) 'c' else continue
                t.startsWith("\"") || t.startsWith("'") -> 's'
                t[0].isDigit() -> 'n'
                t in KEYWORDS -> 'k'
                else -> continue
            }
            out.add(Triple(m.range.first, m.range.last + 1, kind))
            if (kind == 'c') break
        }
        return out
    }
}
