package it.coscienza.core

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

// ════════════════════════════════════════════════════════════════════
//  Lettori dei formati di documento, senza librerie esterne:
//  fogli di calcolo (xlsx, ods), presentazioni (pptx, odp), RTF, EPUB,
//  archivi ZIP, email (eml), database SQLite, video (fotogrammi con ffmpeg).
//  Tutti producono testo per il modello; i video anche immagini.
// ════════════════════════════════════════════════════════════════════

/** Motore PDF della piattaforma (desktop: PDFBox). Senza motore si usa pdftotext, se installato. */
interface PdfEngine {
    /** Testo pagina per pagina; null se il file non si apre (danneggiato, protetto da password…). */
    fun pages(file: File): List<String>?
    /** Pagine (indici da 0) trasformate in immagini, per i PDF scansionati. */
    fun render(file: File, pages: List<Int>, maxSide: Int): List<ImageData>
}

object DocReaders {
    /** Byte massimi letti da una singola voce di un archivio (protezione dalle «zip bomb»). */
    const val MAX_ENTRY_BYTES = 40L * 1024 * 1024

    // ─── XML in streaming (SAX): regge anche fogli enormi; niente DTD né entità esterne ───

    private fun sax(input: InputStream, handler: DefaultHandler) {
        val f = SAXParserFactory.newInstance()
        f.isNamespaceAware = true
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) {}
        try { f.setFeature("http://xml.org/sax/features/external-general-entities", false) } catch (_: Exception) {}
        try { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false) } catch (_: Exception) {}
        f.newSAXParser().parse(InputSource(input), handler)
    }

    private fun entryBytes(z: ZipFile, name: String): ByteArray? {
        val e = z.getEntry(name) ?: return null
        z.getInputStream(e).use { return readLimited(it, MAX_ENTRY_BYTES) }
    }

    fun readLimited(input: InputStream, max: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(65536)
        var total = 0L
        while (true) {
            val n = input.read(buf); if (n < 0) break
            total += n
            if (total > max) throw IllegalStateException("contenuto troppo grande (oltre ${max / 1024 / 1024} MB)")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** Relazioni OOXML (file .rels): Id → destinazione, risolta rispetto alla cartella [base]. */
    private fun rels(z: ZipFile, relsPath: String, base: String): Map<String, Pair<String, String>> {
        val bytes = entryBytes(z, relsPath) ?: return emptyMap()
        val out = HashMap<String, Pair<String, String>>()
        sax(ByteArrayInputStream(bytes), object : DefaultHandler() {
            override fun startElement(uri: String?, local: String, q: String?, a: Attributes) {
                if (local == "Relationship") out[a.getValue("Id") ?: return] = Pair(resolve(base, a.getValue("Target") ?: ""), a.getValue("Type") ?: "")
            }
        })
        return out
    }

    private fun resolve(base: String, target: String): String {
        if (target.startsWith("/")) return target.removePrefix("/")
        val parts = ArrayList(base.split('/').filter { it.isNotEmpty() })
        for (p in target.split('/')) when (p) { ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1); ".", "" -> {}; else -> parts.add(p) }
        return parts.joinToString("/")
    }

    fun csvCell(s: String): String = if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    private fun colIndex(ref: String): Int {
        var n = 0
        for (ch in ref) { if (!ch.isLetter()) break; n = n * 26 + (ch.uppercaseChar() - 'A' + 1) }
        return n - 1
    }

    // ─── Excel (.xlsx) ───

    fun xlsx(file: File, maxRows: Int, maxCols: Int = 60): String {
        ZipFile(file).use { z ->
            val shared = ArrayList<String>()
            entryBytes(z, "xl/sharedStrings.xml")?.let { b ->
                sax(ByteArrayInputStream(b), object : DefaultHandler() {
                    val sb = StringBuilder(); var inSi = false; var inT = false; var inRph = false
                    override fun startElement(uri: String?, local: String, q: String?, a: Attributes) {
                        when (local) { "si" -> { inSi = true; sb.setLength(0) }; "t" -> inT = inSi && !inRph; "rPh" -> inRph = true }
                    }
                    override fun endElement(uri: String?, local: String, q: String?) {
                        when (local) { "si" -> { shared.add(sb.toString()); inSi = false }; "t" -> inT = false; "rPh" -> inRph = false }
                    }
                    override fun characters(ch: CharArray, start: Int, length: Int) { if (inT) sb.append(ch, start, length) }
                })
            }
            val wbRels = rels(z, "xl/_rels/workbook.xml.rels", "xl")
            val sheets = ArrayList<Pair<String, String>>()
            entryBytes(z, "xl/workbook.xml")?.let { b ->
                sax(ByteArrayInputStream(b), object : DefaultHandler() {
                    override fun startElement(uri: String?, local: String, q: String?, a: Attributes) {
                        if (local != "sheet") return
                        val rid = relId(a) ?: return
                        wbRels[rid]?.let { sheets.add(Pair(a.getValue("name") ?: "Foglio", it.first)) }
                    }
                })
            }
            if (sheets.isEmpty()) throw IllegalStateException("cartella di lavoro senza fogli")
            val sb = StringBuilder()
            for ((name, path) in sheets) {
                val bytes = entryBytes(z, path) ?: continue
                val rows = ArrayList<List<String>>()
                var totalRows = 0
                var widest = 0
                sax(ByteArrayInputStream(bytes), object : DefaultHandler() {
                    var row: Array<String?>? = null
                    var cellCol = 0; var cellType = ""; val value = StringBuilder(); var inV = false; var inIsT = false
                    override fun startElement(uri: String?, local: String, q: String?, a: Attributes) {
                        when (local) {
                            "row" -> { totalRows++; row = if (rows.size < maxRows) arrayOfNulls(maxCols) else null }
                            "c" -> { cellCol = a.getValue("r")?.let { colIndex(it) } ?: 0; cellType = a.getValue("t") ?: ""; value.setLength(0) }
                            "v" -> inV = true
                            "t" -> inIsT = cellType == "inlineStr"
                        }
                    }
                    override fun endElement(uri: String?, local: String, q: String?) {
                        when (local) {
                            "v" -> inV = false
                            "t" -> inIsT = false
                            "c" -> {
                                val r = row ?: return
                                if (cellCol !in 0 until maxCols) return
                                val raw = value.toString()
                                r[cellCol] = when (cellType) {
                                    "s" -> raw.trim().toIntOrNull()?.let { shared.getOrNull(it) } ?: raw
                                    "b" -> if (raw.trim() == "1") "VERO" else "FALSO"
                                    else -> raw
                                }
                            }
                            "row" -> {
                                val r = row ?: return
                                val last = r.indexOfLast { !it.isNullOrEmpty() }
                                if (last >= 0) { rows.add(r.take(last + 1).map { it ?: "" }); widest = maxOf(widest, last + 1) }
                                row = null
                            }
                        }
                    }
                    override fun characters(ch: CharArray, start: Int, length: Int) { if (inV || inIsT) value.append(ch, start, length) }
                })
                sb.append("## Foglio «$name»: $totalRows righe")
                if (totalRows > rows.size) sb.append(" (mostrate le prime ${rows.size} non vuote)")
                if (widest >= maxCols) sb.append(" (solo le prime $maxCols colonne)")
                sb.append('\n')
                for (r in rows) sb.append(r.joinToString(",") { csvCell(it) }).append('\n')
                sb.append('\n')
            }
            sb.append("(Le date compaiono come numeri seriali di Excel: 45000 = 15/03/2023.)")
            return sb.toString().trim()
        }
    }

    // ─── LibreOffice Calc (.ods) ───

    fun ods(file: File, maxRows: Int, maxCols: Int = 60): String {
        ZipFile(file).use { z ->
            val bytes = entryBytes(z, "content.xml") ?: throw IllegalStateException("documento senza content.xml")
            val sb = StringBuilder()
            sax(ByteArrayInputStream(bytes), object : DefaultHandler() {
                var tableName = ""; val rows = ArrayList<List<String>>(); var totalRows = 0
                var row: ArrayList<String>? = null; var rowRepeat = 1
                var cellRepeat = 1; val cell = StringBuilder(); var cellValue: String? = null; var inCell = false; var paragraphs = 0
                override fun startElement(uri: String?, local: String, q: String?, a: Attributes) {
                    when (local) {
                        "table" -> { tableName = attr(a, "name") ?: "Foglio"; rows.clear(); totalRows = 0 }
                        "table-row" -> { row = ArrayList(); rowRepeat = attr(a, "number-rows-repeated")?.toIntOrNull() ?: 1 }
                        "table-cell", "covered-table-cell" -> {
                            inCell = true; cell.setLength(0); paragraphs = 0
                            cellRepeat = (attr(a, "number-columns-repeated")?.toIntOrNull() ?: 1).coerceAtMost(maxCols)
                            val type = attr(a, "value-type")
                            cellValue = when (type) {
                                "float", "percentage", "currency" -> attr(a, "value")
                                "date" -> attr(a, "date-value"); "time" -> attr(a, "time-value"); "boolean" -> attr(a, "boolean-value")
                                else -> null
                            }
                        }
                        "p" -> if (inCell) { if (paragraphs++ > 0) cell.append(" / ") }
                    }
                }
                override fun endElement(uri: String?, local: String, q: String?) {
                    when (local) {
                        "table-cell", "covered-table-cell" -> {
                            inCell = false
                            val v = cellValue ?: cell.toString()
                            val r = row ?: return
                            repeat(cellRepeat) { if (r.size < maxCols) r.add(v) }
                        }
                        "table-row" -> {
                            val r = row ?: return
                            val last = r.indexOfLast { it.isNotEmpty() }
                            if (last >= 0) repeat(minOf(rowRepeat, 1000)) { totalRows++; if (rows.size < maxRows) rows.add(r.take(last + 1)) }
                            row = null
                        }
                        "table" -> {
                            sb.append("## Foglio «$tableName»: $totalRows righe non vuote")
                            if (totalRows > rows.size) sb.append(" (mostrate le prime ${rows.size})")
                            sb.append('\n')
                            rows.forEach { sb.append(it.joinToString(",") { c -> csvCell(c) }).append('\n') }
                            sb.append('\n')
                        }
                    }
                }
                override fun characters(ch: CharArray, start: Int, length: Int) { if (inCell) cell.append(ch, start, length) }
            })
            return sb.toString().trim()
        }
    }

    private fun attr(a: Attributes, local: String): String? = (0 until a.length).firstOrNull { a.getLocalName(it) == local }?.let { a.getValue(it) }

    /** Attributo r:id delle relazioni OOXML (da non confondere con un «id» senza spazio dei nomi). */
    private fun relId(a: Attributes): String? =
        (0 until a.length).firstOrNull { a.getLocalName(it) == "id" && !a.getURI(it).isNullOrEmpty() }?.let { a.getValue(it) }

    // ─── PowerPoint (.pptx) ───

    private fun drawingText(bytes: ByteArray): String {
        val sb = StringBuilder()
        sax(ByteArrayInputStream(bytes), object : DefaultHandler() {
            var inT = false; val line = StringBuilder()
            override fun startElement(uri: String?, local: String, q: String?, a: Attributes) { if (local == "t") inT = true; if (local == "br") line.append('\n') }
            override fun endElement(uri: String?, local: String, q: String?) {
                if (local == "t") inT = false
                if (local == "p") { if (line.isNotBlank()) sb.append(line.toString().trim()).append('\n'); line.setLength(0) }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) { if (inT) line.append(ch, start, length) }
        })
        return sb.toString().trim()
    }

    fun pptx(file: File): String {
        ZipFile(file).use { z ->
            val presRels = rels(z, "ppt/_rels/presentation.xml.rels", "ppt")
            val order = ArrayList<String>()
            entryBytes(z, "ppt/presentation.xml")?.let { b ->
                sax(ByteArrayInputStream(b), object : DefaultHandler() {
                    override fun startElement(uri: String?, local: String, q: String?, a: Attributes) {
                        if (local == "sldId") relId(a)?.let { id -> presRels[id]?.let { order.add(it.first) } }
                    }
                })
            }
            if (order.isEmpty()) {
                // ripiego: ordine per numero nel nome del file
                val names = z.entries().asSequence().map { it.name }.filter { Regex("ppt/slides/slide\\d+\\.xml").matches(it) }
                order.addAll(names.sortedBy { Regex("\\d+").find(it.substringAfterLast('/'))?.value?.toInt() ?: 0 })
            }
            val sb = StringBuilder()
            for ((i, path) in order.withIndex()) {
                val bytes = entryBytes(z, path) ?: continue
                sb.append("## Diapositiva ${i + 1}\n").append(drawingText(bytes).ifBlank { "(nessun testo)" }).append('\n')
                val dir = path.substringBeforeLast('/')
                val notesPath = rels(z, "$dir/_rels/${path.substringAfterLast('/')}.rels", dir).values.firstOrNull { it.second.endsWith("/notesSlide") }?.first
                notesPath?.let { entryBytes(z, it) }?.let { drawingText(it) }?.let { notes ->
                    val clean = notes.lines().filterNot { it.trim().matches(Regex("\\d+")) }.joinToString("\n").trim()
                    if (clean.isNotEmpty()) sb.append("Note del relatore: ").append(clean).append('\n')
                }
                sb.append('\n')
            }
            return sb.toString().trim()
        }
    }

    // ─── LibreOffice Impress (.odp) ───

    fun odp(file: File): String {
        ZipFile(file).use { z ->
            val bytes = entryBytes(z, "content.xml") ?: throw IllegalStateException("documento senza content.xml")
            val sb = StringBuilder()
            sax(ByteArrayInputStream(bytes), object : DefaultHandler() {
                var page = 0; var inNotes = false; val para = StringBuilder(); var inP = false; val notes = StringBuilder()
                override fun startElement(uri: String?, local: String, q: String?, a: Attributes) {
                    when (local) {
                        "page" -> { page++; sb.append("## Diapositiva $page").append(attr(a, "name")?.let { if (it.startsWith("page")) "" else " – $it" } ?: "").append('\n'); notes.setLength(0) }
                        "notes" -> inNotes = true
                        "p", "h" -> { inP = true; para.setLength(0) }
                        "line-break" -> para.append('\n'); "tab" -> para.append('\t'); "s" -> para.append(' ')
                    }
                }
                override fun endElement(uri: String?, local: String, q: String?) {
                    when (local) {
                        "p", "h" -> { inP = false; if (para.isNotBlank()) (if (inNotes) notes else sb).append(para.toString().trim()).append('\n') }
                        "notes" -> inNotes = false
                        "page" -> { if (notes.isNotBlank()) sb.append("Note del relatore: ").append(notes.toString().trim()).append('\n'); sb.append('\n') }
                    }
                }
                override fun characters(ch: CharArray, start: Int, length: Int) { if (inP) para.append(ch, start, length) }
            })
            return sb.toString().trim()
        }
    }

    // ─── RTF ───

    /** Testo di un RTF: toglie gruppi di servizio (font, colori, immagini…), comandi e decodifica \'hh e \uN. */
    fun rtf(src: String): String {
        val out = StringBuilder()
        val skipGroups = setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "object", "themedata", "colorschememapping", "latentstyles", "datastore", "xmlnstbl", "listtable", "listoverridetable", "rsidtbl", "generator", "header", "footer", "headerl", "headerr", "footerl", "footerr")
        var i = 0
        var depth = 0
        var skipDepth = -1
        var ucSkip = 1
        var pendingSkip = 0
        val cp1252 = Charset.forName("windows-1252")
        fun emit(s: String) { if (skipDepth < 0) out.append(s) }
        while (i < src.length) {
            val c = src[i]
            when {
                c == '{' -> { depth++; i++ }
                c == '}' -> { if (depth == skipDepth) skipDepth = -1; depth--; i++ }
                c == '\\' && i + 1 < src.length -> {
                    val n = src[i + 1]
                    when {
                        n == '\\' || n == '{' || n == '}' -> { emit(n.toString()); i += 2 }
                        n == '*' -> { if (skipDepth < 0) skipDepth = depth; i += 2 }
                        n == '\'' && i + 3 < src.length -> {
                            if (pendingSkip > 0) pendingSkip-- else src.substring(i + 2, i + 4).toIntOrNull(16)?.let { emit(String(byteArrayOf(it.toByte()), cp1252)) }
                            i += 4
                        }
                        n == '~' -> { emit("\u00A0"); i += 2 }
                        n == '-' || n == '_' -> { if (n == '_') emit("-"); i += 2 }
                        n == '\n' || n == '\r' -> { emit("\n"); i += 2 }
                        n.isLetter() -> {
                            var j = i + 1
                            while (j < src.length && src[j].isLetter()) j++
                            val word = src.substring(i + 1, j)
                            var k = j
                            if (k < src.length && (src[k] == '-' || src[k].isDigit())) { k++; while (k < src.length && src[k].isDigit()) k++ }
                            val param = src.substring(j, k).toIntOrNull()
                            if (k < src.length && src[k] == ' ') k++
                            when (word) {
                                "par", "line", "sect", "page" -> emit("\n")
                                "tab" -> emit("\t")
                                "cell" -> emit("\t"); "row" -> emit("\n")
                                "emdash" -> emit("—"); "endash" -> emit("–"); "bullet" -> emit("•")
                                "lquote" -> emit("‘"); "rquote" -> emit("’"); "ldblquote" -> emit("“"); "rdblquote" -> emit("”")
                                "uc" -> ucSkip = param ?: 1
                                "u" -> { param?.let { emit(((if (it < 0) it + 65536 else it)).toChar().toString()) }; pendingSkip = ucSkip }
                                else -> if (word in skipGroups && skipDepth < 0) skipDepth = depth
                            }
                            i = k
                        }
                        else -> i += 2
                    }
                }
                c == '\r' || c == '\n' -> i++
                else -> { if (pendingSkip > 0) pendingSkip-- else emit(c.toString()); i++ }
            }
        }
        return out.toString().replace(Regex("[ \\t]+\\n"), "\n").replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    // ─── HTML → testo (EPUB, email) ───

    fun htmlToText(html: String): String {
        var s = html.replace(Regex("(?is)<(script|style|head)[^>]*>.*?</\\1>"), "")
        s = s.replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(p|div|li|tr|h[1-6]|blockquote|section|article|table)>"), "\n")
            .replace(Regex("(?i)<li[^>]*>"), "• ")
            .replace(Regex("(?i)</t[dh]>"), "\t")
            .replace(Regex("<[^>]+>"), "")
        s = s.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'")
        s = Regex("&#(x?)([0-9a-fA-F]+);").replace(s) { m -> m.groupValues[2].toIntOrNull(if (m.groupValues[1].isEmpty()) 10 else 16)?.let { String(Character.toChars(it)) } ?: m.value }
        s = s.replace("&amp;", "&")
        return s.lines().joinToString("\n") { it.trim() }.replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    // ─── EPUB ───

    fun epub(file: File, maxChars: Int): String {
        ZipFile(file).use { z ->
            var opfPath: String? = null
            entryBytes(z, "META-INF/container.xml")?.let { b ->
                sax(ByteArrayInputStream(b), object : DefaultHandler() {
                    override fun startElement(uri: String?, local: String, q: String?, a: Attributes) { if (local == "rootfile" && opfPath == null) opfPath = a.getValue("full-path") }
                })
            }
            val opf = opfPath ?: throw IllegalStateException("EPUB senza container.xml")
            val base = opf.substringBeforeLast('/', "")
            val manifest = HashMap<String, String>(); val spine = ArrayList<String>()
            var title = ""; var author = ""
            entryBytes(z, opf)?.let { b ->
                sax(ByteArrayInputStream(b), object : DefaultHandler() {
                    var field = ""; val text = StringBuilder()
                    override fun startElement(uri: String?, local: String, q: String?, a: Attributes) {
                        when (local) {
                            "item" -> manifest[a.getValue("id") ?: return] = a.getValue("href") ?: return
                            "itemref" -> spine.add(a.getValue("idref") ?: return)
                            "title", "creator" -> { field = local; text.setLength(0) }
                        }
                    }
                    override fun endElement(uri: String?, local: String, q: String?) {
                        if (local == field) { if (local == "title" && title.isEmpty()) title = text.toString().trim(); if (local == "creator" && author.isEmpty()) author = text.toString().trim(); field = "" }
                    }
                    override fun characters(ch: CharArray, start: Int, length: Int) { if (field.isNotEmpty()) text.append(ch, start, length) }
                })
            }
            val sb = StringBuilder()
            if (title.isNotEmpty()) sb.append("# ").append(title).append(if (author.isNotEmpty()) " — $author" else "").append("\n\n")
            for (id in spine) {
                if (sb.length > maxChars) break
                val href = manifest[id] ?: continue
                val path = resolve(base, java.net.URLDecoder.decode(href.substringBefore('#'), "UTF-8"))
                val bytes = entryBytes(z, path) ?: continue
                val chapter = htmlToText(String(bytes, Charsets.UTF_8))
                if (chapter.isNotBlank()) sb.append(chapter).append("\n\n")
            }
            return sb.toString().trim()
        }
    }

    // ─── Archivi ZIP ───

    fun zip(file: File, maxChars: Int, readInner: ((String, ByteArray) -> String?)? = null): String {
        ZipFile(file).use { z ->
            val entries = z.entries().asSequence().filter { !it.isDirectory }.toList()
            val sb = StringBuilder("Archivio ZIP: ${entries.size} file\n")
            entries.take(300).forEach { e -> sb.append("  ").append(e.name).append("  (").append(sizeLabel(e.size)).append(")\n") }
            if (entries.size > 300) sb.append("  … altri ${entries.size - 300} file\n")
            sb.append('\n')
            for (e in entries) {
                if (sb.length > maxChars) { sb.append("[spazio finito: gli altri file non sono stati letti]\n"); break }
                if (e.size > 2L * 1024 * 1024) continue
                val ext = e.name.substringAfterLast('.', "").lowercase()
                if (ext in Project.BINARY_EXT) continue
                val bytes = try { z.getInputStream(e).use { readLimited(it, 2L * 1024 * 1024) } } catch (_: Exception) { continue }
                val text = readInner?.invoke(e.name, bytes) ?: if (FileReading.looksBinary(bytes)) null else FileReading.decode(bytes)
                if (text.isNullOrBlank()) continue
                sb.append("### ").append(e.name).append('\n').append(text.trim()).append("\n\n")
            }
            return sb.toString().trim()
        }
    }

    private fun sizeLabel(n: Long) = when { n < 0 -> "?"; n < 1024 -> "$n B"; n < 1024 * 1024 -> "${n / 1024} KB"; else -> "%.1f MB".format(n / 1048576.0) }

    // ─── Email (.eml) ───

    private val ENCODED_WORD = Regex("=\\?([^?]+)\\?([BbQq])\\?([^?]*)\\?=")

    fun decodeHeader(v: String): String = ENCODED_WORD.replace(v.replace(Regex("\\?=\\s+=\\?"), "?==?")) { m ->
        val cs = try { Charset.forName(m.groupValues[1]) } catch (_: Exception) { Charsets.UTF_8 }
        val data = m.groupValues[3]
        try {
            if (m.groupValues[2].equals("B", true)) String(java.util.Base64.getMimeDecoder().decode(data), cs)
            else String(quotedPrintable(data.replace('_', ' ')), cs)
        } catch (_: Exception) { m.value }
    }

    fun quotedPrintable(s: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val t = s.replace(Regex("=\\r?\\n"), "")
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c == '=' && i + 2 < t.length) {
                val h = t.substring(i + 1, i + 3).toIntOrNull(16)
                if (h != null) { out.write(h); i += 3; continue }
            }
            out.write(c.code and 0xFF); i++
        }
        return out.toByteArray()
    }

    private data class Part(val headers: Map<String, String>, val body: String)

    private fun splitPart(raw: String): Part {
        val sep = Regex("\\r?\\n\\r?\\n").find(raw)
        val head = if (sep != null) raw.substring(0, sep.range.first) else raw
        val body = if (sep != null) raw.substring(sep.range.last + 1) else ""
        val headers = LinkedHashMap<String, String>()
        var last: String? = null
        for (line in head.split(Regex("\\r?\\n"))) {
            if ((line.startsWith(" ") || line.startsWith("\t")) && last != null) { headers[last] = headers[last] + " " + line.trim(); continue }
            val k = line.substringBefore(':', "").trim().lowercase()
            if (k.isEmpty()) continue
            headers[k] = line.substringAfter(':').trim(); last = k
        }
        return Part(headers, body)
    }

    private fun param(header: String?, name: String): String? =
        header?.let { Regex("(?i)\\b$name\\*?=\\s*(?:\"([^\"]*)\"|([^;\\s]+))").find(it) }?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }

    fun eml(bytes: ByteArray): String {
        val raw = String(bytes, Charsets.ISO_8859_1)
        val top = splitPart(raw)
        val texts = ArrayList<String>(); val htmls = ArrayList<String>(); val attachments = ArrayList<String>()
        fun walk(p: Part, depth: Int) {
            if (depth > 8) return
            val ct = p.headers["content-type"] ?: "text/plain"
            val disp = p.headers["content-disposition"] ?: ""
            val fname = param(disp, "filename") ?: param(ct, "name")
            if (ct.lowercase().startsWith("multipart/")) {
                val boundary = param(ct, "boundary") ?: return
                p.body.split("--$boundary").drop(1).filterNot { it.startsWith("--") }.forEach { walk(splitPart(it.trimStart('\r', '\n')), depth + 1) }
                return
            }
            if (fname != null || disp.lowercase().startsWith("attachment")) { attachments.add(decodeHeader(fname ?: "allegato")); return }
            val enc = (p.headers["content-transfer-encoding"] ?: "").lowercase()
            val data: ByteArray = when {
                "base64" in enc -> try { java.util.Base64.getMimeDecoder().decode(p.body.trim()) } catch (_: Exception) { p.body.toByteArray(Charsets.ISO_8859_1) }
                "quoted-printable" in enc -> quotedPrintable(p.body)
                else -> p.body.toByteArray(Charsets.ISO_8859_1)
            }
            val cs = try { Charset.forName(param(ct, "charset") ?: "UTF-8") } catch (_: Exception) { Charsets.UTF_8 }
            val text = String(data, cs)
            when {
                ct.lowercase().startsWith("text/html") -> htmls.add(htmlToText(text))
                ct.lowercase().startsWith("text/") -> texts.add(text.trim())
                ct.lowercase().startsWith("message/rfc822") -> walk(splitPart(text), depth + 1)
            }
        }
        walk(top, 0)
        val sb = StringBuilder()
        for ((k, label) in listOf("from" to "Da", "to" to "A", "cc" to "Cc", "date" to "Data", "subject" to "Oggetto")) {
            top.headers[k]?.let { sb.append(label).append(": ").append(decodeHeader(it)).append('\n') }
        }
        sb.append('\n').append((if (texts.isNotEmpty()) texts else htmls).joinToString("\n\n---\n\n").ifBlank { "(nessun testo)" })
        if (attachments.isNotEmpty()) sb.append("\n\nAllegati dell'email: ").append(attachments.joinToString(", "))
        return sb.toString().trim()
    }
}

/**
 * Lettura di un database SQLite senza driver: legge il formato del file (pagine B-tree) e restituisce per ogni
 * tabella lo schema, il numero di righe e le prime righe in CSV. Sola lettura: il file non viene mai modificato.
 */
class SqliteReader(private val file: File) : AutoCloseable {
    private val raf = RandomAccessFile(file, "r")
    private val pageSize: Int
    private val usable: Int
    private val charset: Charset

    init {
        val head = ByteArray(100)
        raf.readFully(head)
        if (String(head, 0, 15, Charsets.ISO_8859_1) != "SQLite format 3") throw IllegalStateException("non è un database SQLite (o è cifrato)")
        val ps = ((head[16].toInt() and 0xFF) shl 8) or (head[17].toInt() and 0xFF)
        pageSize = if (ps == 1) 65536 else ps
        usable = pageSize - (head[20].toInt() and 0xFF)
        charset = when (u32(head, 56).toInt()) { 2 -> Charsets.UTF_16LE; 3 -> Charsets.UTF_16BE; else -> Charsets.UTF_8 }
    }

    override fun close() = raf.close()

    private fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun u32(b: ByteArray, o: Int) = ((b[o].toLong() and 0xFF) shl 24) or ((b[o + 1].toLong() and 0xFF) shl 16) or ((b[o + 2].toLong() and 0xFF) shl 8) or (b[o + 3].toLong() and 0xFF)

    private fun page(n: Long): ByteArray {
        val b = ByteArray(pageSize)
        raf.seek((n - 1) * pageSize); raf.readFully(b)
        return b
    }

    /** varint SQLite: (valore, byte usati) */
    private fun varint(b: ByteArray, o: Int): Pair<Long, Int> {
        var v = 0L
        for (i in 0 until 8) {
            val x = b[o + i].toInt() and 0xFF
            v = (v shl 7) or (x and 0x7F).toLong()
            if (x and 0x80 == 0) return Pair(v, i + 1)
        }
        return Pair((v shl 8) or (b[o + 8].toLong() and 0xFF), 9)
    }

    data class Row(val rowid: Long, val values: List<Any?>)

    /** Visita una tabella (B-tree con rowid) in ordine; [visit] restituisce false per fermarsi. */
    fun scan(root: Long, visit: (Row) -> Boolean) { walk(root, visit, 0) }

    private fun walk(pageNo: Long, visit: (Row) -> Boolean, depth: Int): Boolean {
        if (depth > 40 || pageNo < 1) return true
        val p = page(pageNo)
        val base = if (pageNo == 1L) 100 else 0
        val type = p[base].toInt() and 0xFF
        val cells = u16(p, base + 3)
        val headerLen = if (type == 0x05 || type == 0x02) 12 else 8
        for (i in 0 until cells) {
            val ptr = u16(p, base + headerLen + 2 * i)
            when (type) {
                0x05 -> if (!walk(u32(p, ptr), visit, depth + 1)) return false
                0x0D -> {
                    val (payload, n1) = varint(p, ptr)
                    val (rowid, n2) = varint(p, ptr + n1)
                    val data = payloadBytes(p, ptr + n1 + n2, payload)
                    if (!visit(Row(rowid, record(data)))) return false
                }
                else -> return true // indice o pagina non di tabella
            }
        }
        if (type == 0x05) return walk(u32(p, base + 8), visit, depth + 1)
        return true
    }

    /** Conta le righe senza leggere i dati (solo le pagine foglia). */
    fun count(root: Long, cap: Long = 5_000_000): Long {
        var total = 0L
        fun rec(pn: Long, depth: Int) {
            if (depth > 40 || total >= cap) return
            val p = page(pn); val base = if (pn == 1L) 100 else 0
            val type = p[base].toInt() and 0xFF; val cells = u16(p, base + 3)
            when (type) {
                0x0D -> total += cells
                0x05 -> { for (i in 0 until cells) rec(u32(p, u16(p, base + 12 + 2 * i)), depth + 1); rec(u32(p, base + 8), depth + 1) }
            }
        }
        rec(root, 0)
        return total
    }

    private fun payloadBytes(p: ByteArray, off: Int, size: Long): ByteArray {
        val x = usable - 35
        val local: Int = if (size <= x) size.toInt() else {
            val m = ((usable - 12) * 32 / 255) - 23
            val k = m + ((size - m) % (usable - 4)).toInt()
            if (k <= x) k else m
        }
        val out = java.io.ByteArrayOutputStream(size.coerceAtMost(1_000_000).toInt())
        out.write(p, off, minOf(local, p.size - off))
        var next = if (size > local) u32(p, off + local) else 0L
        var remaining = size - local
        var guard = 0
        while (next != 0L && remaining > 0 && guard++ < 10000 && out.size() < 4_000_000) {
            val op = page(next)
            val n = minOf(remaining, (usable - 4).toLong()).toInt()
            out.write(op, 4, n); remaining -= n
            next = u32(op, 0)
        }
        return out.toByteArray()
    }

    private fun record(b: ByteArray): List<Any?> {
        if (b.isEmpty()) return emptyList()
        val (hlen, n) = varint(b, 0)
        val types = ArrayList<Long>()
        var o = n
        while (o < hlen && o < b.size) { val (t, k) = varint(b, o); types.add(t); o += k }
        var d = hlen.toInt()
        val out = ArrayList<Any?>()
        for (t in types) {
            fun int(len: Int): Long { var v = if (d < b.size && b[d] < 0) -1L else 0L; for (i in 0 until len) v = (v shl 8) or (b[d + i].toLong() and 0xFF); d += len; return v }
            out.add(when {
                t == 0L -> null
                t in 1L..6L -> int(intArrayOf(0, 1, 2, 3, 4, 6, 8)[t.toInt()])
                t == 7L -> { val v = java.lang.Double.longBitsToDouble(int(8)); v }
                t == 8L -> 0L
                t == 9L -> 1L
                t >= 12 && t % 2 == 0L -> { val len = ((t - 12) / 2).toInt(); d += len; "[blob $len byte]" }
                t >= 13 -> { val len = ((t - 13) / 2).toInt(); val s = String(b, d, minOf(len, b.size - d), charset); d += len; s }
                else -> null
            })
        }
        return out
    }

    data class SchemaItem(val type: String, val name: String, val table: String, val root: Long, val sql: String)

    fun schema(): List<SchemaItem> {
        val out = ArrayList<SchemaItem>()
        scan(1) { r ->
            val v = r.values
            out.add(SchemaItem(v.getOrNull(0)?.toString() ?: "", v.getOrNull(1)?.toString() ?: "", v.getOrNull(2)?.toString() ?: "",
                (v.getOrNull(3) as? Long) ?: 0L, v.getOrNull(4)?.toString() ?: ""))
            true
        }
        return out
    }

    companion object {
        /** Tipi dichiarati dell'ultima chiamata a [columns] (stesso ordine dei nomi). */
        private var lastTypes: MutableList<String> = ArrayList()

        /** Nomi delle colonne dal CREATE TABLE (e quale fa da alias del rowid: INTEGER PRIMARY KEY). */
        fun columns(sql: String): Pair<List<String>, Int> {
            val open = sql.indexOf('('); val close = sql.lastIndexOf(')')
            if (open < 0 || close <= open) return Pair(emptyList(), -1)
            val body = sql.substring(open + 1, close)
            val parts = ArrayList<String>(); var depth = 0; val cur = StringBuilder()
            for (c in body) {
                when (c) { '(' -> depth++; ')' -> depth-- }
                if (c == ',' && depth == 0) { parts.add(cur.toString()); cur.setLength(0) } else cur.append(c)
            }
            parts.add(cur.toString())
            val names = ArrayList<String>(); var alias = -1
            lastTypes = ArrayList()
            for (p in parts) {
                val t = p.trim()
                if (Regex("(?i)^(constraint|primary|unique|check|foreign)\\b").containsMatchIn(t)) continue
                val name = Regex("^(\"[^\"]+\"|`[^`]+`|\\[[^]]+]|\\S+)").find(t)?.value?.trim('"', '`', '[', ']') ?: continue
                if (Regex("(?i)\\binteger\\s+primary\\s+key\\b").containsMatchIn(t)) alias = names.size
                names.add(name)
                lastTypes.add(t.removePrefix(Regex("^(\"[^\"]+\"|`[^`]+`|\\[[^]]+]|\\S+)").find(t)?.value ?: "").trim().uppercase())
            }
            return Pair(names, alias)
        }

        /** Descrizione per il modello: schema, righe e prime righe di ogni tabella. */
        fun describe(file: File, maxRows: Int, maxChars: Int): String = SqliteReader(file).use { db ->
            val items = db.schema()
            val tables = items.filter { it.type == "table" && !it.name.startsWith("sqlite_") }
            val sb = StringBuilder("Database SQLite: ${tables.size} tabelle")
            val others = items.filter { it.type == "view" || it.type == "index" && it.sql.isNotBlank() || it.type == "trigger" }
            if (others.isNotEmpty()) sb.append(", ${others.count { it.type == "view" }} viste, ${others.count { it.type == "index" }} indici, ${others.count { it.type == "trigger" }} trigger")
            sb.append("\n")
            if (File(file.path + "-wal").exists()) sb.append("Attenzione: c'è un file -wal accanto al database: le modifiche più recenti potrebbero non comparire.\n")
            sb.append('\n')
            for (t in tables) {
                if (sb.length > maxChars) { sb.append("[spazio finito: altre tabelle non mostrate]\n"); break }
                sb.append("## Tabella ").append(t.name)
                if (Regex("(?i)without\\s+rowid").containsMatchIn(t.sql)) { sb.append(" (WITHOUT ROWID: righe non lette)\n").append(t.sql).append("\n\n"); continue }
                val total = try { db.count(t.root) } catch (_: Exception) { -1 }
                sb.append(" — ").append(if (total >= 0) "$total righe" else "righe non contate").append('\n').append(t.sql.trim()).append('\n')
                val (cols, alias) = columns(t.sql)
                val real = lastTypes.map { ty -> Regex("REAL|FLOA|DOUB").containsMatchIn(ty) }
                if (cols.isNotEmpty()) sb.append(cols.joinToString(",") { DocReaders.csvCell(it) }).append('\n')
                var shown = 0
                try {
                    db.scan(t.root) { r ->
                        val vals = r.values.toMutableList()
                        if (alias in vals.indices && vals[alias] == null) vals[alias] = r.rowid
                        // SQLite salva i REAL con valore intero come interi: si rimostrano come numeri decimali
                        for (k in vals.indices) if (real.getOrNull(k) == true && vals[k] is Long) vals[k] = (vals[k] as Long).toDouble()
                        sb.append(vals.joinToString(",") { v -> DocReaders.csvCell(Text.truncate(fmt(v), 200)) }).append('\n')
                        ++shown < maxRows
                    }
                } catch (e: Exception) { sb.append("[lettura delle righe interrotta: ${e.message}]\n") }
                if (total > shown) sb.append("… (mostrate $shown righe su $total)\n")
                sb.append('\n')
            }
            if (others.isNotEmpty()) { sb.append("## Viste, indici e trigger\n"); others.forEach { sb.append(it.sql.trim()).append(";\n") } }
            sb.toString().trim()
        }

        private fun fmt(v: Any?): String = when (v) {
            null -> ""
            is Double -> if (v == Math.floor(v) && !v.isInfinite() && Math.abs(v) < 1e15) v.toLong().toString() + ".0" else v.toString()
            else -> v.toString()
        }
    }
}

/** Fotogrammi da un video con ffmpeg (se installato): Qwen4 non vede i video, ma vede immagini prese a intervalli regolari. */
object VideoFrames {
    val EXT = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "wmv", "flv", "mpg", "mpeg", "3gp")

    @Volatile private var hasFfmpeg: Boolean? = null

    fun available(): Boolean = hasFfmpeg ?: run {
        val ok = try { val p = ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true).start(); p.inputStream.readBytes(); p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0 } catch (_: Exception) { false }
        hasFfmpeg = ok; ok
    }

    private fun run(cmd: List<String>, timeoutS: Long = 60): ByteArray? = try {
        val p = ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        val out = p.inputStream.readBytes()
        if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) { p.destroyForcibly(); null } else if (p.exitValue() == 0) out else null
    } catch (_: Exception) { null }

    /** Durata in secondi e dimensioni, con ffprobe (o con ffmpeg -i se ffprobe manca). */
    fun probe(file: File): Triple<Double, Int, Int>? {
        run(listOf("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=width,height:format=duration", "-of", "default=nw=1", file.absolutePath))?.let { out ->
            val s = String(out)
            val d = Regex("duration=([0-9.]+)").find(s)?.groupValues?.get(1)?.toDoubleOrNull()
            val w = Regex("width=(\\d+)").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val h = Regex("height=(\\d+)").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            if (d != null) return Triple(d, w, h)
        }
        val err = try {
            val p = ProcessBuilder("ffmpeg", "-hide_banner", "-i", file.absolutePath).redirectErrorStream(true).start()
            val o = String(p.inputStream.readBytes()); p.waitFor(30, TimeUnit.SECONDS); o
        } catch (_: Exception) { return null }
        val m = Regex("Duration: (\\d+):(\\d+):(\\d+(?:\\.\\d+)?)").find(err) ?: return null
        val dur = m.groupValues[1].toInt() * 3600 + m.groupValues[2].toInt() * 60 + m.groupValues[3].toDouble()
        val wh = Regex(", (\\d{2,5})x(\\d{2,5})").find(err)
        return Triple(dur, wh?.groupValues?.get(1)?.toInt() ?: 0, wh?.groupValues?.get(2)?.toInt() ?: 0)
    }

    fun clock(s: Double): String { val t = s.toInt(); return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60) }

    /** Testo descrittivo e [n] fotogrammi JPEG distribuiti lungo il video, ridotti a [maxSide]. */
    fun extract(file: File, n: Int, maxSide: Int): Pair<String, List<ImageData>>? {
        if (!available()) return null
        val (dur, w, h) = probe(file) ?: return null
        val count = n.coerceIn(1, 12)
        val frames = ArrayList<ImageData>(); val times = ArrayList<String>()
        for (i in 0 until count) {
            val t = if (dur > 0) dur * (i + 0.5) / count else 0.0
            val bytes = run(listOf("ffmpeg", "-v", "error", "-ss", "%.2f".format(java.util.Locale.ROOT, t), "-i", file.absolutePath, "-frames:v", "1",
                "-vf", "scale=w=$maxSide:h=$maxSide:force_original_aspect_ratio=decrease", "-f", "image2", "-c:v", "mjpeg", "-q:v", "4", "pipe:1")) ?: continue
            if (bytes.isEmpty()) continue
            frames.add(ImageData("${file.nameWithoutExtension}_${clock(t).replace(':', '-')}.jpg", "image/jpeg", java.util.Base64.getEncoder().encodeToString(bytes)))
            times.add(clock(t))
        }
        if (frames.isEmpty()) return null
        val text = "Video «${file.name}»: durata ${clock(dur)}" + (if (w > 0) ", ${w}×$h" else "") +
            ". Allegati ${frames.size} fotogrammi presi a ${times.joinToString(", ")} (il modello non vede il video intero né sente l'audio)."
        return Pair(text, frames)
    }
}
