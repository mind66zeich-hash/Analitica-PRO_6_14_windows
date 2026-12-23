package it.coscienza.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

// ════════════════════════════════════════════════════════════════════════════
//  Gestione dei file: allegati in chat, cartella di progetto, modifiche proposte
//  dal modello (anteprima → «applica» → copia di sicurezza → «annulla»).
// ════════════════════════════════════════════════════════════════════════════

/** Immagine pronta per il modello: byte codificati in base64 (già ridotta, se la piattaforma sa ridimensionare). */
data class ImageData(val name: String, val mime: String, val base64: String, val width: Int = 0, val height: Int = 0) {
    fun dataUri(): String = "data:$mime;base64,$base64"
    val sizeLabel: String get() = if (width > 0) "${width}×$height" else "${base64.length * 3 / 4 / 1024} KB"
    override fun toString(): String = "ImageData($name, $mime, $sizeLabel)"
}

/**
 * Lettura e riduzione delle immagini, fornita dalla piattaforma (desktop: AWT/ImageIO). Restituisce null se il file
 * non è un'immagine leggibile. Senza lettore il nucleo invia i byte originali (fino a [FileReading.MAX_IMAGE_BYTES]).
 */
fun interface ImageLoader {
    fun load(file: File, maxSide: Int): ImageData?
}

/**
 * File allegato a un messaggio: testo già estratto (eventualmente accorciato) e/o immagini
 * (un'immagine, le pagine di un PDF scansionato, i fotogrammi di un video).
 * [converted]: il testo viene da una conversione (documento, foglio, archivio…), quindi il file non è modificabile.
 */
data class Attachment(
    val name: String, val path: String?, val text: String, val truncated: Boolean, val note: String = "",
    val images: List<ImageData> = emptyList(), val converted: Boolean = false, val kind: String = ""
) {
    val ok: Boolean get() = note.isEmpty() || text.isNotEmpty() || images.isNotEmpty()
    val isImage: Boolean get() = images.isNotEmpty() && text.isEmpty()
    val image: ImageData? get() = images.firstOrNull()
}

/** Opzioni di lettura: righe dei fogli, immagini disponibili, motore PDF, lettore d'immagini. */
data class ReadOptions(
    val maxRows: Int = 200,
    val maxImages: Int = 4,
    val maxSide: Int = 1280,
    val videoFrames: Int = 4,
    val pdf: PdfEngine? = null,
    val imageLoader: ImageLoader? = null,
    val decompiler: DecompilerEngine? = null
)

/** Lettura di file di testo, DOCX/ODT (senza librerie) e PDF (con pdftotext, se installato). */
object FileReading {
    const val MAX_BYTES: Long = 8L * 1024 * 1024
    const val MAX_IMAGE_BYTES: Long = 6L * 1024 * 1024

    val IMAGE_MIME = mapOf("png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "webp" to "image/webp",
        "gif" to "image/gif", "bmp" to "image/bmp", "tif" to "image/tiff", "tiff" to "image/tiff")

    /** Formati letti convertendoli in testo (non modificabili). */
    val DOC_EXT = setOf("docx", "odt", "pdf", "xlsx", "xlsm", "ods", "pptx", "odp", "rtf", "epub", "zip", "eml", "db", "sqlite", "sqlite3", "db3")

    /** Formati che il programma non sa leggere, con il consiglio da dare. */
    val UNSUPPORTED = mapOf(
        "doc" to "vecchio formato Word: salvalo come .docx", "xls" to "vecchio formato Excel: salvalo come .xlsx o .csv",
        "ppt" to "vecchio formato PowerPoint: salvalo come .pptx", "msg" to "email di Outlook: salvala come .eml",
        "heic" to "foto HEIC: convertila in JPG", "heif" to "foto HEIF: convertila in JPG",
        "rar" to "archivio RAR: estrailo e allega i file", "7z" to "archivio 7z: estrailo e allega i file",
        "mp3" to "audio: il modello non sente l'audio", "wav" to "audio: il modello non sente l'audio", "flac" to "audio: il modello non sente l'audio",
        "ogg" to "audio: il modello non sente l'audio", "m4a" to "audio: il modello non sente l'audio"
    )

    fun isImage(f: File): Boolean = f.extension.lowercase() in IMAGE_MIME

    /** Immagine allegata: con il lettore della piattaforma (riduzione al lato massimo) oppure i byte così come sono. */
    fun readImage(file: File, maxSide: Int, loader: ImageLoader?): Attachment {
        if (!file.isFile) return Attachment(file.name, file.path, "", false, "file non trovato")
        val viaLoader = try { loader?.load(file, maxSide) } catch (e: Exception) { null }
        if (viaLoader != null) return Attachment(file.name, file.path, "", false, images = listOf(viaLoader), kind = "immagine")
        val mime = IMAGE_MIME[file.extension.lowercase()] ?: return Attachment(file.name, file.path, "", false, "formato d'immagine non riconosciuto")
        if (mime == "image/tiff") return Attachment(file.name, file.path, "", false, "TIFF non convertibile su questo dispositivo: salvalo in PNG o JPG")
        if (file.length() > MAX_IMAGE_BYTES) return Attachment(file.name, file.path, "", false, "immagine troppo grande (${file.length() / 1024 / 1024} MB): riducila prima di allegarla")
        val b64 = java.util.Base64.getEncoder().encodeToString(file.readBytes())
        return Attachment(file.name, file.path, "", false, images = listOf(ImageData(file.name, mime, b64)), kind = "immagine")
    }

    private val LANG = mapOf(
        "kt" to "kotlin", "kts" to "kotlin", "java" to "java", "py" to "python", "js" to "javascript", "mjs" to "javascript",
        "ts" to "typescript", "tsx" to "tsx", "jsx" to "jsx", "html" to "html", "htm" to "html", "css" to "css", "scss" to "scss",
        "json" to "json", "xml" to "xml", "yml" to "yaml", "yaml" to "yaml", "toml" to "toml", "md" to "markdown", "sh" to "bash",
        "bat" to "bat", "ps1" to "powershell", "c" to "c", "h" to "c", "cpp" to "cpp", "hpp" to "cpp", "cs" to "csharp",
        "go" to "go", "rs" to "rust", "php" to "php", "rb" to "ruby", "sql" to "sql", "gradle" to "groovy", "csv" to "csv",
        "ini" to "ini", "cfg" to "ini", "properties" to "properties", "swift" to "swift", "dart" to "dart", "lua" to "lua", "gd" to "gdscript"
    )

    fun language(name: String): String = LANG[name.substringAfterLast('.', "").lowercase()] ?: ""

    /** true se i primi byte contengono uno zero o troppi caratteri di controllo (file binario). */
    fun looksBinary(bytes: ByteArray, n: Int = minOf(bytes.size, 8192)): Boolean {
        if (n == 0) return false
        var ctrl = 0
        for (i in 0 until n) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) return true
            if (b < 0x09 || (b in 0x0E..0x1F)) ctrl++
        }
        return ctrl > n / 10
    }

    /** UTF-8 se valido, altrimenti Windows-1252 (file vecchi di Windows). Toglie il BOM. */
    fun decode(bytes: ByteArray): String {
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            String(bytes, charset("windows-1252"))
        }
        return text.removePrefix("\uFEFF")
    }

    /** Legge un file e ne estrae il testo (e, per PDF scansionati e video, immagini); [maxChars] limita la lunghezza. */
    fun read(file: File, maxChars: Int, displayName: String = file.name, opts: ReadOptions = ReadOptions()): Attachment {
        if (!file.isFile) return Attachment(displayName, file.path, "", false, "file non trovato")
        val ext = file.name.substringAfterLast('.', "").lowercase()
        UNSUPPORTED[ext]?.let { return Attachment(displayName, file.path, "", false, it) }
        if (ext in VideoFrames.EXT) return readVideo(file, displayName, opts)
        if (ext in Decompile.JVM_EXT) return readJvm(file, maxChars, displayName, opts)
        if (ext in BinaryInfo.EXT || ext.isEmpty() || ext == "map" || ext in Decompile.JS_EXT) readCode(file, ext, maxChars, displayName)?.let { return it }
        val limit = when (ext) { "pdf", "zip", "epub" -> 200L * 1024 * 1024; in DOC_EXT -> 100L * 1024 * 1024; else -> MAX_BYTES }
        if (ext !in setOf("db", "sqlite", "sqlite3", "db3") && file.length() > limit)
            return Attachment(displayName, file.path, "", false, "file troppo grande (${file.length() / 1024 / 1024} MB, massimo ${limit / 1024 / 1024} MB)")
        var images: List<ImageData> = emptyList()
        var kind = ""
        val raw: String = try {
            when (ext) {
                "docx" -> { kind = "documento Word"; zipXmlText(file, "word/document.xml", "w:p") }
                "odt" -> { kind = "documento Writer"; zipXmlText(file, "content.xml", "text:p") }
                "xlsx", "xlsm" -> { kind = "foglio Excel"; DocReaders.xlsx(file, opts.maxRows) }
                "ods" -> { kind = "foglio Calc"; DocReaders.ods(file, opts.maxRows) }
                "pptx" -> { kind = "presentazione PowerPoint"; DocReaders.pptx(file) }
                "odp" -> { kind = "presentazione Impress"; DocReaders.odp(file) }
                "rtf" -> { kind = "documento RTF"; DocReaders.rtf(String(file.readBytes(), Charsets.ISO_8859_1)) }
                "epub" -> { kind = "libro EPUB"; DocReaders.epub(file, maxChars) }
                "eml" -> { kind = "email"; DocReaders.eml(file.readBytes()) }
                "zip" -> { kind = "archivio ZIP"; DocReaders.zip(file, maxChars) { name, bytes -> innerDoc(name, bytes, maxChars, opts) } }
                "db", "sqlite", "sqlite3", "db3" -> {
                    if (!isSqlite(file)) { kind = ""; plainOrNull(file) ?: return Attachment(displayName, file.path, "", false, "file binario: non è testo né un database SQLite") }
                    else { kind = "database SQLite"; SqliteReader.describe(file, minOf(opts.maxRows, 50), maxChars) }
                }
                "pdf" -> {
                    kind = "PDF"
                    val r = readPdf(file, opts) ?: return Attachment(displayName, file.path, "", false,
                        "PDF non leggibile: manca un lettore PDF (nella versione desktop è incluso; altrove serve pdftotext, su Ubuntu: sudo apt install poppler-utils)")
                    images = r.second
                    r.first
                }
                else -> plainOrNull(file) ?: return readCode(file, "bin", maxChars, displayName)
                    ?: Attachment(displayName, file.path, "", false, "file binario: non è testo")
            }
        } catch (e: Exception) {
            return Attachment(displayName, file.path, "", false, "lettura non riuscita: ${e.message ?: e.javaClass.simpleName}")
        }
        val text = raw.replace("\r\n", "\n")
        val converted = ext in DOC_EXT
        return if (text.length > maxChars) Attachment(displayName, file.path, text.take(maxChars), true, images = images, converted = converted, kind = kind)
        else Attachment(displayName, file.path, text, false, images = images, converted = converted, kind = kind)
    }

    /** APK, DEX, JAR, AAR, .class: decompilati con il motore della piattaforma (desktop: jadx). */
    private fun readJvm(file: File, maxChars: Int, displayName: String, opts: ReadOptions): Attachment {
        val engine = opts.decompiler ?: return Attachment(displayName, file.path, "", false,
            "la decompilazione di APK e JAR è disponibile solo nella versione desktop (Linux e Windows)")
        if (file.length() > Decompile.MAX_JVM_BYTES) return Attachment(displayName, file.path, "", false,
            "file troppo grande (${file.length() / 1024 / 1024} MB, massimo ${Decompile.MAX_JVM_BYTES / 1024 / 1024} MB)")
        val text = try { engine.summary(file, maxChars) } catch (e: OutOfMemoryError) {
            return Attachment(displayName, file.path, "", false, "memoria insufficiente per decompilarlo: prova «decompila» con il percorso del file")
        } catch (e: Exception) {
            return Attachment(displayName, file.path, "", false, "decompilazione non riuscita: ${e.message ?: e.javaClass.simpleName}")
        }
        val kind = when (Decompile.ext(file)) { "apk" -> "app Android decompilata"; "aar" -> "libreria Android decompilata"; "dex" -> "bytecode Android decompilato"
            "class" -> "classe Java decompilata"; else -> "archivio Java decompilato" }
        return if (text.length > maxChars) Attachment(displayName, file.path, text.take(maxChars), true, converted = true, kind = kind)
        else Attachment(displayName, file.path, text, false, converted = true, kind = kind)
    }

    /**
     * Programmi compilati ed eseguibili (ELF, PE, Mach-O, WebAssembly, .pyc), JavaScript minificato o con source map,
     * file .map. Null = non è uno di questi casi (si prosegue con la lettura normale).
     */
    private fun readCode(file: File, ext: String, maxChars: Int, displayName: String): Attachment? {
        fun done(text: String, kind: String): Attachment =
            if (text.length > maxChars) Attachment(displayName, file.path, text.take(maxChars), true, converted = true, kind = kind)
            else Attachment(displayName, file.path, text, false, converted = true, kind = kind)
        if (ext == "map") {
            if (file.length() > 64L * 1024 * 1024) return null
            val sm = try { JsTools.parseSourceMap(file.readText()) } catch (_: Exception) { null } ?: return null
            return done(JsTools.describeSourceMap(sm, "file ${file.name}", maxChars), "source map")
        }
        if (ext in Decompile.JS_EXT) {
            if (file.length() > MAX_BYTES) return null
            val bytes = file.readBytes()
            if (looksBinary(bytes)) return null
            val text = decode(bytes)
            JsTools.findSourceMap(file, text)?.let { (sm, origin) ->
                if (sm.hasContents) return done(JsTools.describeSourceMap(sm, origin, maxChars), "JavaScript con source map: codice originale")
            }
            if (JsTools.isMinified(text)) return done(JsTools.beautify(text), "JavaScript minificato, riformattato per leggerlo")
            return null
        }
        val kind = BinaryInfo.kind(file) ?: return null
        val text = try { BinaryInfo.describe(file, maxChars) } catch (e: Exception) { null } ?: return null
        val label = when (kind) {
            BinaryInfo.Kind.ELF -> "programma compilato ELF"; BinaryInfo.Kind.PE -> "programma Windows"; BinaryInfo.Kind.MACHO, BinaryInfo.Kind.FAT -> "programma macOS"
            BinaryInfo.Kind.WASM -> "modulo WebAssembly"; BinaryInfo.Kind.PYC -> "Python compilato"
        }
        return done(text, "$label, analisi della struttura")
    }

    private fun plainOrNull(file: File): String? {
        if (file.length() > MAX_BYTES) return null
        val bytes = file.readBytes()
        return if (looksBinary(bytes)) null else decode(bytes)
    }

    private fun isSqlite(file: File): Boolean = try {
        file.inputStream().use { val h = ByteArray(16); it.read(h) == 16 && String(h, 0, 15, Charsets.ISO_8859_1) == "SQLite format 3" }
    } catch (_: Exception) { false }

    /** Documenti dentro un archivio ZIP: si scrivono in un file temporaneo e si leggono come gli altri. */
    private fun innerDoc(name: String, bytes: ByteArray, maxChars: Int, opts: ReadOptions): String? {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in DOC_EXT || ext == "zip") return null
        val tmp = File.createTempFile("coscienza-zip-", ".$ext")
        return try {
            tmp.writeBytes(bytes)
            val a = read(tmp, maxChars / 2, name, opts.copy(maxImages = 0))
            if (a.text.isNotBlank()) a.text else null
        } catch (_: Exception) { null } finally { tmp.delete() }
    }

    /** PDF: testo pagina per pagina; le pagine senza testo (scansionate) diventano immagini, se si può. */
    private fun readPdf(file: File, opts: ReadOptions): Pair<String, List<ImageData>>? {
        val engine = opts.pdf
        val pages: List<String> = engine?.let { try { it.pages(file) } catch (_: Exception) { null } }
            ?: pdfText(file)?.split('\u000C')?.let { if (it.lastOrNull()?.isBlank() == true) it.dropLast(1) else it }
            ?: return null
        val sb = StringBuilder()
        val empty = ArrayList<Int>()
        for ((i, p) in pages.withIndex()) {
            val t = p.trim()
            if (t.length < 25) empty.add(i)
            if (t.isNotEmpty()) sb.append("[pagina ${i + 1}]\n").append(t).append("\n\n")
        }
        var images: List<ImageData> = emptyList()
        if (empty.isNotEmpty()) {
            val chosen = empty.take(opts.maxImages)
            if (engine != null && chosen.isNotEmpty()) images = try { engine.render(file, chosen, opts.maxSide) } catch (_: Exception) { emptyList() }
            val list = empty.take(12).joinToString(", ") { (it + 1).toString() } + if (empty.size > 12) "…" else ""
            sb.append(when {
                images.isNotEmpty() -> "[Pagine senza testo (scansionate): $list. Allegate come immagini: ${chosen.take(images.size).joinToString(", ") { (it + 1).toString() }}" +
                    (if (empty.size > images.size) ". Le altre non sono state inviate (limite di immagini per messaggio)." else ".") + "]"
                engine == null -> "[Pagine senza testo (forse scansionate): $list. Qui non si possono trasformare in immagini: usa la versione desktop o allega una foto delle pagine.]"
                else -> "[Pagine senza testo (forse scansionate): $list. Limite di immagini raggiunto: non sono state inviate.]"
            })
        }
        return Pair("${pages.size} pagine\n\n" + sb.toString().trim(), images)
    }

    private fun readVideo(file: File, displayName: String, opts: ReadOptions): Attachment {
        if (opts.maxImages <= 0) return Attachment(displayName, file.path, "", false, "video: limite di immagini per messaggio già raggiunto")
        if (!VideoFrames.available()) return Attachment(displayName, file.path, "", false,
            "video: serve ffmpeg per estrarre i fotogrammi (su Ubuntu: sudo apt install ffmpeg; su Windows va installato e messo nel PATH)")
        val r = try { VideoFrames.extract(file, minOf(opts.videoFrames, opts.maxImages), opts.maxSide) } catch (_: Exception) { null }
            ?: return Attachment(displayName, file.path, "", false, "video non leggibile da ffmpeg")
        return Attachment(displayName, file.path, r.first, false, images = r.second, converted = true, kind = "video")
    }

    private fun zipXmlText(file: File, entry: String, paragraphTag: String): String {
        ZipFile(file).use { z ->
            val e = z.getEntry(entry) ?: throw IllegalStateException("documento senza $entry")
            val xml = z.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) }
            return xml
                .replace(Regex("</$paragraphTag>"), "\n")
                .replace(Regex("<(w:tab|text:tab)\\s*/>"), "\t")
                .replace(Regex("<(w:br|text:line-break)\\s*/>"), "\n")
                .replace(Regex("<[^>]+>"), "")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
                .replace(Regex("\n{3,}"), "\n\n").trim()
        }
    }

    private fun pdfText(file: File): String? = try {
        val p = ProcessBuilder("pdftotext", "-layout", "-enc", "UTF-8", file.absolutePath, "-").redirectErrorStream(false).start()
        val out = p.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
        if (!p.waitFor(60, TimeUnit.SECONDS)) { p.destroyForcibly(); null }
        else if (p.exitValue() == 0) out.trim() else null
    } catch (e: Exception) {
        null
    }

    /** Blocco da aggiungere al messaggio dell'utente con il contenuto degli allegati. */
    fun block(atts: List<Attachment>): String {
        if (atts.isEmpty()) return ""
        val sb = StringBuilder("\n\n<dati_esterni tipo=\"file_allegati\">\n")
        for (a in atts) {
            if (!a.ok) { sb.append("### ${a.name}: non letto (${a.note})\n\n"); continue }
            if (a.isImage) { sb.append("### Immagine: ${a.name} (${a.image!!.sizeLabel}) — la vedi allegata a questo messaggio\n\n"); continue }
            if (a.images.isNotEmpty()) sb.append("[${a.name}: ${a.images.size} immagini allegate a questo messaggio (${a.images.joinToString(", ") { it.name }})]\n")
            val lines = a.text.count { it == '\n' } + 1
            val what = if (a.kind.isNotEmpty()) "${a.kind}, convertito in testo" else "$lines righe"
            sb.append("### File: ${a.name} ($what${if (a.truncated) ", ACCORCIATO: manca la parte finale" else ""})\n")
            if (a.converted) sb.append(a.text.trimEnd()).append("\n\n")
            else sb.append("```").append(language(a.name)).append('\n').append(a.text.trimEnd()).append("\n```\n\n")
        }
        sb.append("</dati_esterni>")
        return sb.toString()
    }
}

/** Cartella di progetto: indice dei file di testo, albero, lettura per righe e ricerca. */
class Project(dir: File, private val maxFiles: Int = 5000) {
    val root: File = dir.canonicalFile
    val name: String get() = root.name.ifEmpty { root.path }

    data class Entry(val rel: String, val size: Long)

    @Volatile var files: List<Entry> = emptyList()
        private set
    @Volatile var skipped: Int = 0
        private set

    init {
        require(root.isDirectory) { "la cartella non esiste: ${root.path}" }
        refresh()
    }

    fun refresh() {
        val out = ArrayList<Entry>()
        var skip = 0
        fun walk(d: File, prefix: String) {
            val children = d.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) ?: return
            for (f in children) {
                if (f.name.startsWith(".") && f.name !in KEEP_DOTFILES) continue
                if (f.isDirectory) {
                    if (f.name.lowercase() in IGNORED_DIRS) continue
                    if (java.nio.file.Files.isSymbolicLink(f.toPath())) continue
                    walk(f, "$prefix${f.name}/")
                } else if (f.isFile) {
                    if (out.size >= maxFiles) { skip++; continue }
                    val ext = f.name.substringAfterLast('.', "").lowercase()
                    if (ext in BINARY_EXT) continue
                    out.add(Entry("$prefix${f.name}", f.length()))
                }
            }
        }
        walk(root, "")
        files = out
        skipped = skip
    }

    /** Percorso relativo → file, solo se resta dentro la cartella del progetto (niente «..», link o percorsi assoluti esterni). */
    fun resolve(rel: String): File? {
        val clean = rel.trim().trim('`', '"', '\'').replace('\\', '/').removePrefix("./")
        if (clean.isEmpty()) return null
        val f = (if (File(clean).isAbsolute) File(clean) else File(root, clean)).canonicalFile
        return if (inside(f)) f else null
    }

    fun inside(f: File): Boolean {
        val p = f.canonicalFile.path
        return p == root.path || p.startsWith(root.path + File.separator)
    }

    fun relative(f: File): String = f.canonicalFile.path.removePrefix(root.path).trimStart(File.separatorChar).replace(File.separatorChar, '/')

    /** Albero compatto: tutti i percorsi se sono pochi, altrimenti le cartelle con il numero di file. */
    fun tree(maxLines: Int = 200): String {
        val sb = StringBuilder()
        val total = files.size
        sb.append("Progetto ${name} (${root.path}): $total file di testo")
        if (skipped > 0) sb.append(" (indice limitato: altri $skipped non elencati)")
        sb.append('\n')
        if (total <= maxLines) {
            files.forEach { sb.append("  ").append(it.rel).append(sizeLabel(it.size)).append('\n') }
        } else {
            val byDir = files.groupBy { it.rel.substringBeforeLast('/', "") }.toSortedMap()
            var lines = 0
            for ((dir, list) in byDir) {
                if (lines >= maxLines) { sb.append("  … altre ${byDir.size - lines} cartelle\n"); break }
                val names = list.joinToString(", ") { it.rel.substringAfterLast('/') }
                sb.append("  ").append(dir.ifEmpty { "." }).append("/  (${list.size}): ").append(Text.truncate(names, 300)).append('\n')
                lines++
            }
        }
        return sb.toString().trimEnd()
    }

    private fun sizeLabel(n: Long): String = if (n >= 100_000) "  [${n / 1024} KB]" else ""

    /** Righe [from]..[to] (da 1, incluse) con il numero di riga davanti. */
    fun read(rel: String, from: Int = 1, to: Int = Int.MAX_VALUE, maxChars: Int = 12000): String {
        val f = resolve(rel) ?: return "«$rel»: percorso fuori dal progetto o non valido."
        if (!f.isFile) return "«$rel»: file non trovato nel progetto.${suggest(rel)}"
        val a = FileReading.read(f, Int.MAX_VALUE, relative(f))
        if (!a.ok) return "«$rel»: ${a.note}."
        val lines = a.text.split('\n')
        val start = from.coerceIn(1, maxOf(1, lines.size))
        val end = to.coerceIn(start, lines.size)
        val width = end.toString().length
        val sb = StringBuilder("### ${relative(f)} (righe $start-$end di ${lines.size})\n")
        for (i in start..end) {
            val line = "${i.toString().padStart(width)}| ${lines[i - 1]}\n"
            if (sb.length + line.length > maxChars) {
                sb.append("… [accorciato alla riga ${i - 1}: chiedi le righe successive con LEGGI: ${relative(f)} ${i}-${minOf(lines.size, i + 300)}]\n")
                break
            }
            sb.append(line)
        }
        return sb.toString().trimEnd()
    }

    private fun suggest(rel: String): String {
        val base = rel.substringAfterLast('/').lowercase()
        val hits = files.filter { it.rel.substringAfterLast('/').lowercase() == base }.take(5)
        return if (hits.isEmpty()) "" else " Forse intendevi: " + hits.joinToString(", ") { it.rel }
    }

    /** Ricerca testuale (senza distinguere maiuscole) o con espressione regolare se il testo è fra barre: /regex/. */
    fun search(query: String, maxHits: Int = 40): String {
        val q = query.trim().trim('"', '«', '»', '`')
        if (q.isEmpty()) return "Ricerca vuota."
        val regex: Regex = if (q.length > 2 && q.startsWith("/") && q.endsWith("/")) {
            try { Regex(q.substring(1, q.length - 1)) } catch (e: Exception) { return "Espressione regolare non valida: ${e.message}" }
        } else Regex(Regex.escape(q), RegexOption.IGNORE_CASE)
        val out = ArrayList<String>()
        var filesHit = 0
        for (e in files) {
            if (e.size > 2_000_000) continue
            val f = File(root, e.rel)
            val bytes = try { f.readBytes() } catch (_: Exception) { continue }
            if (FileReading.looksBinary(bytes)) continue
            val lines = FileReading.decode(bytes).split('\n')
            var hit = false
            for ((i, line) in lines.withIndex()) {
                if (regex.containsMatchIn(line)) {
                    hit = true
                    if (out.size < maxHits) out.add("${e.rel}:${i + 1}: ${Text.truncate(line.trim(), 200)}")
                }
            }
            if (hit) filesHit++
        }
        if (out.isEmpty()) return "Nessun risultato per «$q» in ${files.size} file."
        val more = if (out.size >= maxHits) " (mostrati i primi $maxHits)" else ""
        return "Risultati per «$q» in $filesHit file$more:\n" + out.joinToString("\n")
    }

    companion object {
        val IGNORED_DIRS = setOf(
            "build", "node_modules", "target", "dist", "out", "__pycache__", "venv", ".venv", "env", "bin", "obj",
            ".git", ".gradle", ".idea", ".vscode", ".svn", ".hg", ".mypy_cache", ".pytest_cache", ".next", ".cache"
        )
        val KEEP_DOTFILES = setOf(".gitignore", ".gitattributes", ".env.example", ".editorconfig")
        val BINARY_EXT = setOf(
            "png", "jpg", "jpeg", "gif", "bmp", "ico", "webp", "mp3", "mp4", "wav", "flac", "ogg", "avi", "mkv", "zip", "gz",
            "tar", "7z", "rar", "jar", "class", "dex", "apk", "so", "dll", "exe", "o", "a", "bin", "pyc", "ttf", "otf", "woff",
            "woff2", "gguf", "safetensors", "pt", "onnx", "db", "sqlite", "keystore", "jks"
        )
    }
}

// ─── modifiche proposte dal modello ───

/** Una modifica letta dalla risposta del modello: sostituzione (search → replace) o file intero (search = null). */
data class FileEdit(val path: String, val search: String?, val replace: String)

object EditParser {
    private val MODIFY = Regex("^\\s*[*#>\\s]*(?:MODIFICA|MODIFY|EDIT)\\s*:\\s*(.+?)\\s*\\**\\s*$", RegexOption.IGNORE_CASE)
    private val NEW_FILE = Regex("^\\s*[*#>\\s]*(?:NUOVO\\s+FILE|NEW\\s+FILE|FILE\\s+NUOVO)\\s*:\\s*(.+?)\\s*\\**\\s*$", RegexOption.IGNORE_CASE)
    private val START = Regex("^\\s*<{5,9}\\s*(?:CERCA|SEARCH|ORIGINALE)?\\s*$", RegexOption.IGNORE_CASE)
    private val MID = Regex("^\\s*={5,9}\\s*$")
    private val END = Regex("^\\s*>{5,9}\\s*(?:FINE|SOSTITUISCI|REPLACE|END)?\\s*$", RegexOption.IGNORE_CASE)
    private val FENCE = Regex("^\\s*(```+|~~~+)\\s*[\\w.+-]*\\s*$")

    fun cleanPath(p: String): String = p.trim().trim('`', '"', '\'', '*', '«', '»').trim().replace('\\', '/').removePrefix("./")

    fun parse(text: String): List<FileEdit> {
        val lines = text.replace("\r\n", "\n").split('\n')
        val out = ArrayList<FileEdit>()
        var path: String? = null
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val nf = NEW_FILE.matchEntire(line)
            if (nf != null) {
                path = null
                val p = cleanPath(nf.groupValues[1])
                // contenuto: il primo blocco di codice recintato che segue
                var j = i + 1
                while (j < lines.size && lines[j].isBlank()) j++
                val open = if (j < lines.size) FENCE.matchEntire(lines[j]) else null
                if (open == null) { i = j; continue }
                val fence = open.groupValues[1]
                val body = ArrayList<String>()
                var k = j + 1
                while (k < lines.size && lines[k].trim() != fence) { body.add(lines[k]); k++ }
                if (p.isNotEmpty()) out.add(FileEdit(p, null, body.joinToString("\n") + "\n"))
                i = k + 1
                continue
            }
            val mod = MODIFY.matchEntire(line)
            if (mod != null) { path = cleanPath(mod.groupValues[1]); i++; continue }
            val current = path
            if (current != null && START.matches(line)) {
                val search = ArrayList<String>()
                val replace = ArrayList<String>()
                var k = i + 1
                while (k < lines.size && !MID.matches(lines[k])) { search.add(lines[k]); k++ }
                k++
                while (k < lines.size && !END.matches(lines[k])) { replace.add(lines[k]); k++ }
                if (k < lines.size) out.add(FileEdit(current, search.joinToString("\n"), replace.joinToString("\n")))
                i = k + 1
                continue
            }
            i++
        }
        return out
    }
}

/** Differenze riga per riga in formato unificato (LCS), con 3 righe di contesto. */
object LineDiff {
    fun unified(before: String?, after: String, name: String, context: Int = 3, maxLines: Int = 4000): String {
        val a = if (before == null) emptyList() else before.replace("\r\n", "\n").removeSuffix("\n").split('\n')
        val b = after.replace("\r\n", "\n").removeSuffix("\n").split('\n')
        val header = if (before == null) "--- (nuovo file)\n+++ $name\n" else "--- $name\n+++ $name\n"
        if (a.size > maxLines || b.size > maxLines) return header + "(file troppo lungo per il confronto riga per riga: ${a.size} → ${b.size} righe)\n"
        // prefisso e suffisso comuni, poi LCS sulla parte centrale
        var pre = 0
        while (pre < a.size && pre < b.size && a[pre] == b[pre]) pre++
        var suf = 0
        while (suf < a.size - pre && suf < b.size - pre && a[a.size - 1 - suf] == b[b.size - 1 - suf]) suf++
        val am = a.subList(pre, a.size - suf)
        val bm = b.subList(pre, b.size - suf)
        val n = am.size; val m = bm.size
        val ops = ArrayList<Pair<Char, String>>()
        for (k in 0 until pre) ops.add(' ' to a[k])
        if (n.toLong() * m <= 4_000_000L) {
            val dp = Array(n + 1) { IntArray(m + 1) }
            for (x in n - 1 downTo 0) for (y in m - 1 downTo 0)
                dp[x][y] = if (am[x] == bm[y]) dp[x + 1][y + 1] + 1 else maxOf(dp[x + 1][y], dp[x][y + 1])
            var x = 0; var y = 0
            while (x < n && y < m) {
                when {
                    am[x] == bm[y] -> { ops.add(' ' to am[x]); x++; y++ }
                    dp[x + 1][y] >= dp[x][y + 1] -> { ops.add('-' to am[x]); x++ }
                    else -> { ops.add('+' to bm[y]); y++ }
                }
            }
            while (x < n) ops.add('-' to am[x++])
            while (y < m) ops.add('+' to bm[y++])
        } else {
            am.forEach { ops.add('-' to it) }; bm.forEach { ops.add('+' to it) }
        }
        for (k in a.size - suf until a.size) ops.add(' ' to a[k])
        // raggruppa in blocchi con contesto
        val sb = StringBuilder(header)
        val changed = ops.indices.filter { ops[it].first != ' ' }
        if (changed.isEmpty()) return sb.append("(nessuna differenza)\n").toString()
        var idx = 0
        while (idx < changed.size) {
            var start = maxOf(0, changed[idx] - context)
            var end = minOf(ops.size - 1, changed[idx] + context)
            var j = idx + 1
            while (j < changed.size && changed[j] - context <= end + 1) { end = minOf(ops.size - 1, changed[j] + context); j++ }
            // numeri di riga del blocco
            var la = 1; var lb = 1
            for (k in 0 until start) { if (ops[k].first != '+') la++; if (ops[k].first != '-') lb++ }
            val ca = (start..end).count { ops[it].first != '+' }
            val cb = (start..end).count { ops[it].first != '-' }
            sb.append("@@ -$la,$ca +$lb,$cb @@\n")
            for (k in start..end) sb.append(ops[k].first).append(ops[k].second).append('\n')
            idx = j
        }
        return sb.toString()
    }

    /** Riga di confronto per l'interfaccia. kind: ' ' uguale, '-' tolta, '+' aggiunta, '~' cambiata (affiancata), '…' righe uguali nascoste. */
    data class Row(val kind: Char, val leftNo: Int?, val left: String?, val rightNo: Int?, val right: String?)

    /** Operazioni riga per riga (LCS), con i numeri di riga prima/dopo; null se il file è troppo lungo per il confronto. */
    private fun ops(before: String?, after: String, maxLines: Int = 4000): List<Row>? {
        val a = if (before == null) emptyList() else before.replace("\r\n", "\n").removeSuffix("\n").split('\n')
        val b = after.replace("\r\n", "\n").removeSuffix("\n").split('\n')
        if (a.size > maxLines || b.size > maxLines) return null
        var pre = 0
        while (pre < a.size && pre < b.size && a[pre] == b[pre]) pre++
        var suf = 0
        while (suf < a.size - pre && suf < b.size - pre && a[a.size - 1 - suf] == b[b.size - 1 - suf]) suf++
        val am = a.subList(pre, a.size - suf); val bm = b.subList(pre, b.size - suf)
        val out = ArrayList<Row>()
        var la = 1; var lb = 1
        fun eq(t: String) { out.add(Row(' ', la++, t, lb++, t)) }
        fun del(t: String) { out.add(Row('-', la++, t, null, null)) }
        fun ins(t: String) { out.add(Row('+', null, null, lb++, t)) }
        for (k in 0 until pre) eq(a[k])
        val n = am.size; val m = bm.size
        if (n.toLong() * m <= 4_000_000L) {
            val dp = Array(n + 1) { IntArray(m + 1) }
            for (x in n - 1 downTo 0) for (y in m - 1 downTo 0)
                dp[x][y] = if (am[x] == bm[y]) dp[x + 1][y + 1] + 1 else maxOf(dp[x + 1][y], dp[x][y + 1])
            var x = 0; var y = 0
            while (x < n && y < m) {
                when {
                    am[x] == bm[y] -> { eq(am[x]); x++; y++ }
                    dp[x + 1][y] >= dp[x][y + 1] -> del(am[x++])
                    else -> ins(bm[y++])
                }
            }
            while (x < n) del(am[x++]); while (y < m) ins(bm[y++])
        } else { am.forEach { del(it) }; bm.forEach { ins(it) } }
        for (k in a.size - suf until a.size) eq(a[k])
        return out
    }

    /**
     * Righe per l'anteprima: [sideBySide] = prima e dopo affiancati (tolte e aggiunte vicine diventano righe «cambiate»),
     * altrimenti una colonna sola. Le righe uguali lontane più di [context] dalle modifiche diventano una riga «…».
     */
    fun rows(before: String?, after: String, sideBySide: Boolean, context: Int = 3): List<Row> {
        val ops = ops(before, after) ?: return listOf(Row('…', null, "file troppo lungo per il confronto riga per riga", null, null))
        val paired = ArrayList<Row>()
        if (sideBySide) {
            var i = 0
            while (i < ops.size) {
                if (ops[i].kind != '-') { paired.add(ops[i]); i++; continue }
                val dels = ArrayList<Row>(); while (i < ops.size && ops[i].kind == '-') dels.add(ops[i++])
                val adds = ArrayList<Row>(); while (i < ops.size && ops[i].kind == '+') adds.add(ops[i++])
                for (k in 0 until maxOf(dels.size, adds.size)) {
                    val d = dels.getOrNull(k); val p = adds.getOrNull(k)
                    paired.add(Row(if (d != null && p != null) '~' else if (d != null) '-' else '+', d?.leftNo, d?.left, p?.rightNo, p?.right))
                }
            }
        } else paired.addAll(ops)
        val keep = BooleanArray(paired.size)
        paired.forEachIndexed { i, r -> if (r.kind != ' ') for (k in maxOf(0, i - context)..minOf(paired.size - 1, i + context)) keep[k] = true }
        val out = ArrayList<Row>()
        var i = 0
        while (i < paired.size) {
            if (keep[i]) { out.add(paired[i]); i++; continue }
            var j = i; while (j < paired.size && !keep[j]) j++
            out.add(Row('…', null, "${j - i} righe uguali", null, null))
            i = j
        }
        return out
    }

    fun stats(diff: String): Pair<Int, Int> {
        var add = 0; var del = 0
        for (l in diff.lineSequence()) {
            if (l.startsWith("+++") || l.startsWith("---")) continue
            if (l.startsWith("+")) add++ else if (l.startsWith("-")) del++
        }
        return add to del
    }
}

/** Modifica pronta da applicare: contenuto prima (null = file nuovo) e dopo, con il confronto. */
data class PendingChange(val id: Int, val rel: String, val file: File, val before: String?, val after: String, val diff: String) {
    val added: Int get() = LineDiff.stats(diff).first
    val removed: Int get() = LineDiff.stats(diff).second
}
