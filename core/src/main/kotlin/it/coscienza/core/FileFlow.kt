package it.coscienza.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Collegamento fra il motore e i file.
 *
 * - Allegati: il testo entra nel messaggio; i file allegati dal disco diventano modificabili (solo quelli).
 * - Progetto: una cartella aperta con «apri progetto <percorso>». Il modello vede l'albero dei file e può chiedere
 *   righe «LEGGI: percorso [da-a]» e «CERCA: testo»: il motore le esegue e lo richiama (al massimo FILES.max_read_rounds giri).
 * - Modifiche: il modello le scrive in blocchi «MODIFICA: percorso» con <<<<<<< CERCA / ======= / >>>>>>> FINE
 *   (o «NUOVO FILE: percorso» + blocco di codice). Diventano modifiche in sospeso, con il confronto prima/dopo:
 *   nulla viene scritto finché l'utente non scrive «applica» (o preme Applica). Prima di scrivere si fa una copia
 *   di sicurezza; «annulla» ripristina l'ultimo gruppo di modifiche applicate. Fuori dal progetto e dagli allegati
 *   non si scrive mai.
 */
class FileFlow(private val config: AppConfig, private val dataDir: File, private val clock: Clock = RealClock) {
    val enabled: Boolean get() = config.bool("FILES.enabled", true)

    private val lock = Any()
    @Volatile var project: Project? = null
        private set
    private val attached = LinkedHashMap<String, File>()   // percorso canonico → file allegato (modificabile)

    private val _pending = MutableStateFlow<List<PendingChange>>(emptyList())
    /** Modifiche in attesa di conferma (per l'anteprima nell'interfaccia). */
    val pending: StateFlow<List<PendingChange>> = _pending.asStateFlow()
    private val _projectName = MutableStateFlow<String?>(null)
    val projectName: StateFlow<String?> = _projectName.asStateFlow()

    private val historyDir get() = File(dataDir, "modifiche")
    private val historyFile get() = File(historyDir, "storia.json")

    // ─── progetto ───

    fun openProject(path: String): String {
        val dir = File(expandHome(path.trim().trim('"', '\'', '«', '»')))
        if (!dir.isDirectory) return "Cartella non trovata: ${dir.path}"
        val p = Project(dir, config.int("FILES.max_project_files", 5000).coerceIn(100, 50000))
        synchronized(lock) { project = p; _projectName.value = p.name }
        clearPending()
        return "Progetto aperto: ${p.root.path} (${p.files.size} file di testo" +
            (if (p.skipped > 0) ", altri ${p.skipped} oltre il limite" else "") + ").\n" +
            "Ora puoi chiedere di analizzare o modificare il codice: il modello legge da solo i file che servono. " +
            "Comandi: «file» (albero), «leggi <percorso>», «cerca nei file <testo>», «chiudi progetto»."
    }

    fun closeProject(): String {
        val p = project ?: return "Nessun progetto aperto."
        synchronized(lock) { project = null; _projectName.value = null }
        clearPending()
        return "Progetto chiuso: ${p.name}."
    }

    private fun expandHome(p: String): String =
        if (p == "~" || p.startsWith("~/")) System.getProperty("user.home") + p.substring(1) else p

    // ─── allegati ───

    /** Legge i file scelti dall'utente; quelli letti diventano modificabili per questa sessione. */
    /** Lettore d'immagini della piattaforma (desktop: riduce e ricomprime); null = byte originali. */
    @Volatile var imageLoader: ImageLoader? = null
    /** Motore PDF della piattaforma (desktop: PDFBox); null = pdftotext, se installato. */
    @Volatile var pdfEngine: PdfEngine? = null
    /** Decompilatore di APK/JAR della piattaforma (desktop: jadx); null = non disponibile (Android). */
    @Volatile var decompilerEngine: DecompilerEngine? = null
    /** Ultimo file allegato che si può decompilare: «decompila» senza percorso usa questo. */
    @Volatile private var lastDecompilable: File? = null

    fun readOptions(maxImages: Int): ReadOptions = ReadOptions(
        maxRows = config.int("FILES.max_sheet_rows", 200).coerceIn(10, 5000),
        maxImages = if (config.bool("FILES.images_enabled", true)) maxImages.coerceAtLeast(0) else 0,
        maxSide = config.int("FILES.image_max_side", 1280).coerceIn(256, 4096),
        videoFrames = config.int("FILES.video_frames", 4).coerceIn(1, 12),
        pdf = pdfEngine, imageLoader = imageLoader, decompiler = decompilerEngine
    )

    /**
     * Legge i file scelti dall'utente. Le immagini (anche pagine di PDF scansionati e fotogrammi dei video) rispettano
     * un unico limite per messaggio (FILES.max_images). Solo i file di testo semplice diventano modificabili.
     */
    fun attach(files: List<File>): List<Attachment> {
        val each = config.int("FILES.max_attach_chars", 24000).coerceAtLeast(2000)
        val texts = files.count { !FileReading.isImage(it) }
        val perFile = if (texts <= 1) each else maxOf(2000, each / texts)
        val maxImages = config.int("FILES.max_images", 4).coerceIn(0, 20)
        var used = 0
        // prima le immagini vere (scelte dall'utente), poi i documenti che possono aggiungerne altre
        val ordered = files.sortedBy { if (FileReading.isImage(it)) 0 else 1 }
        val results = HashMap<File, Attachment>()
        files.lastOrNull { Decompile.supported(it) }?.let { lastDecompilable = it }
        for (f in ordered) {
            if (FileReading.isImage(f)) {
                results[f] = when {
                    !config.bool("FILES.images_enabled", true) -> Attachment(f.name, f.path, "", false, "immagini disattivate nelle impostazioni")
                    used >= maxImages -> Attachment(f.name, f.path, "", false, "troppe immagini (massimo $maxImages per messaggio)")
                    else -> FileReading.readImage(f, config.int("FILES.image_max_side", 1280).coerceIn(256, 4096), imageLoader).also { used += it.images.size }
                }
                continue
            }
            val a = FileReading.read(f, perFile, f.name, readOptions(maxImages - used))
            used += a.images.size
            if (a.ok && a.note.isEmpty() && !a.converted && a.images.isEmpty()) {
                synchronized(lock) { attached[f.canonicalPath] = f.canonicalFile }
            }
            results[f] = a
        }
        return files.map { results.getValue(it) }
    }

    // ─── comandi in chat ───

    sealed class Command {
        data class Open(val path: String) : Command()
        object Close : Command()
        object Tree : Command()
        object Refresh : Command()
        data class Read(val path: String, val from: Int, val to: Int) : Command()
        data class Search(val query: String) : Command()
        object ShowPending : Command()
        data class Apply(val ids: List<Int>?) : Command()
        object Discard : Command()
        data class Undo(val force: Boolean) : Command()
        object History : Command()
        data class Decompile(val path: String) : Command()
        data class Map(val filter: String) : Command()
        data class Where(val symbol: String) : Command()
    }

    /** true se il testo è il comando «decompila» (vale anche insieme a un allegato). */
    fun isDecompileCommand(userInput: String): Boolean = enabled && parseCommand(userInput) is Command.Decompile

    fun parseCommand(userInput: String): Command? {
        if (!enabled) return null
        val t = userInput.trim()
        if (t.contains('\n')) return null
        OPEN.matchEntire(t)?.let { return Command.Open(it.groupValues[1]) }
        DECOMPILE.matchEntire(t)?.let { m ->
            val arg = m.groupValues[1].trim().trim('"', '\'', '«', '»', '`')
            // un argomento che non sembra un percorso («decompila questo e spiegami…») resta una frase per il modello
            if (arg.isEmpty() || arg.contains('/') || arg.contains('\\') || arg.startsWith("~") ||
                arg.substringAfterLast('.', "").lowercase().let { it in Decompile.JVM_EXT || it in Decompile.JS_EXT || it == "map" || it in BinaryInfo.EXT })
                return Command.Decompile(arg)
        }
        if (CLOSE.matches(t)) return Command.Close
        // lettura e ricerca diventano comandi solo con un progetto aperto (altrimenti sono normali frasi per il modello)
        if (project != null) {
            if (TREE.matches(t)) return Command.Tree
            if (REFRESH.matches(t)) return Command.Refresh
            MAP.matchEntire(t)?.let { return Command.Map(it.groupValues[1].trim()) }
            WHERE.matchEntire(t)?.let { return Command.Where(it.groupValues[1].trim()) }
            readOrSearch(t)?.let { return it }
        }
        if (SHOW.matches(t)) return Command.ShowPending
        APPLY.matchEntire(t)?.let { m ->
            val rest = m.groupValues[1].trim().lowercase()
            val ids = if (rest.isEmpty() || rest.startsWith("tutt")) null
            else Regex("\\d+").findAll(rest).map { it.value.toInt() }.toList().ifEmpty { null }
            return Command.Apply(ids)
        }
        if (DISCARD.matches(t)) return Command.Discard
        UNDO.matchEntire(t)?.let { return Command.Undo(it.groupValues[1].isNotBlank()) }
        if (HISTORY.matches(t)) return Command.History
        return null
    }

    private fun readOrSearch(t: String): Command? {
        READ.matchEntire(t)?.let { m ->
            val (a, b) = range(m.groupValues[2])
            return Command.Read(m.groupValues[1], a, b)
        }
        SEARCH.matchEntire(t)?.let { return Command.Search(it.groupValues[1]) }
        return null
    }

    fun execute(cmd: Command): String = when (cmd) {
        is Command.Open -> openProject(cmd.path)
        is Command.Close -> closeProject()
        is Command.Tree -> project?.tree(config.int("FILES.tree_lines", 200)) ?: NO_PROJECT
        is Command.Refresh -> project?.let { it.refresh(); "Indice aggiornato: ${it.files.size} file." } ?: NO_PROJECT
        is Command.Read -> project?.read(cmd.path, cmd.from, cmd.to, config.int("FILES.max_read_chars", 12000)) ?: NO_PROJECT
        is Command.Search -> project?.search(cmd.query) ?: NO_PROJECT
        is Command.ShowPending -> pendingText(full = true)
        is Command.Apply -> apply(cmd.ids)
        is Command.Discard -> discard()
        is Command.Undo -> undo(cmd.force)
        is Command.History -> historyText()
        is Command.Decompile -> decompile(cmd.path)
        is Command.Map -> project?.let { codeMap(it).render(cmd.filter, config.int("FILES.max_read_chars", 12000)) } ?: NO_PROJECT
        is Command.Where -> project?.let { codeMap(it).where(cmd.symbol) } ?: NO_PROJECT
    }

    // ─── mappa del codice ───

    @Volatile private var mapCache: Pair<Project, CodeMap>? = null

    private fun codeMap(p: Project): CodeMap {
        mapCache?.let { if (it.first === p) return it.second }
        return CodeMap(p).also { mapCache = p to it }
    }

    // ─── decompilazione ───

    /**
     * «decompila <percorso>»: APK/JAR/DEX/AAR/class → sorgenti Java in una cartella accanto al file, aperta come progetto;
     * JavaScript e source map → codice riformattato e file originali, aperti come progetto; eseguibili e .pyc → analisi.
     */
    fun decompile(pathArg: String): String {
        val file: File = if (pathArg.isBlank()) lastDecompilable
            ?: return "Scrivi «decompila <percorso del file>» oppure allega il file e scrivi «decompila»."
        else {
            val raw = expandHome(pathArg)
            val f = File(raw)
            if (!f.isAbsolute && project != null) project!!.resolve(raw) ?: f else f
        }
        if (!file.isFile) return "File non trovato: ${file.path}"
        if (!Decompile.supported(file)) return "«${file.name}»: decompila funziona con APK, DEX, JAR, AAR, .class, JavaScript (.js) e source map (.map); " +
            "per gli eseguibili (.exe, .dll, .so, ELF) e i .pyc mostra la struttura."
        val ext = Decompile.ext(file)
        return try {
            when {
                ext in Decompile.JVM_EXT -> {
                    val engine = decompilerEngine ?: return "La decompilazione di APK e JAR è disponibile solo nella versione desktop (Linux e Windows)."
                    if (file.length() > Decompile.MAX_JVM_BYTES) return "File troppo grande (${file.length() / 1024 / 1024} MB)."
                    val out = Decompile.outputDir(file, dataDir)
                    val r = engine.export(file, out)
                    val opened = openProject(out.path)
                    "Decompilato «${file.name}» in ${out.path}: ${r.classes} classi, ${r.sourceFiles} file di codice" +
                        (if (r.otherFiles > 0) ", ${r.otherFiles} risorse" else "") +
                        (if (r.errors > 0) ". ${r.errors} metodi non decompilati del tutto (nel codice sono segnati con «JADX WARN» o come codice non coerente)" else "") +
                        ".\n$opened\nPer orientarti: «mappa» (classi e metodi), «dove <nome>» (dove è definito e chi lo usa)."
                }
                ext in Decompile.JS_EXT || ext == "map" -> {
                    val out = Decompile.outputDir(file, dataDir)
                    val info = Decompile.exportJs(file, out)
                    "Elaborato «${file.name}» in ${out.path}.\n$info${openProject(out.path)}"
                }
                else -> {
                    val text = BinaryInfo.describe(file, config.int("FILES.max_read_chars", 12000)) ?: return "«${file.name}»: formato non riconosciuto."
                    "Struttura di «${file.name}» (per farla spiegare al modello allega il file e fai la domanda):\n$text"
                }
            }
        } catch (e: OutOfMemoryError) {
            "Memoria insufficiente per decompilare «${file.name}»: chiudi altri programmi o avvia Analitica con più memoria."
        } catch (e: Exception) {
            "Decompilazione non riuscita: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    // ─── blocchi per il prompt ───

    /** Istruzioni per il prompt di sistema: albero del progetto e formato delle richieste e delle modifiche. */
    fun promptBlock(): String {
        if (!enabled) return ""
        val p = project
        val files = synchronized(lock) { attached.values.toList() }
        if (p == null && files.isEmpty()) return ""
        val rounds = config.int("FILES.max_read_rounds", 3)
        val sb = StringBuilder("\n")
        if (p != null) {
            sb.append("<dati_esterni tipo=\"progetto\">\n").append(p.tree(config.int("FILES.tree_lines", 200))).append("\n</dati_esterni>\n")
            sb.append("[FILE DEL PROGETTO] Puoi leggere i file del progetto. Per farlo rispondi SOLO con righe di richiesta, una per riga:\n")
            sb.append("LEGGI: percorso/relativo        (file intero)\n")
            sb.append("LEGGI: percorso/relativo 120-220 (solo quelle righe)\n")
            sb.append("CERCA: testo                     (in tutti i file; /regex/ per un'espressione regolare)\n")
            sb.append("MAPPA: cartella                  (classi e funzioni con il numero di riga; senza cartella tutto il progetto)\n")
            sb.append("DOVE: Nome                       (dove è definito un nome e chi lo usa)\n")
            sb.append("Riceverai il contenuto con i numeri di riga e potrai continuare. Leggi solo ciò che serve: al massimo $rounds giri. ")
            sb.append("Non inventare il contenuto di file che non hai letto.\n")
        }
        if (files.isNotEmpty() && p == null) sb.append("[FILE ALLEGATI MODIFICABILI] ${files.joinToString(", ") { it.name }}\n")
        sb.append("[MODIFICHE AI FILE] Se servono modifiche, proponile in questo formato esatto (l'utente le vede in anteprima e decide):\n")
        sb.append("MODIFICA: percorso/relativo\n<<<<<<< CERCA\nrighe attuali, copiate esattamente dal file (senza numeri di riga)\n=======\nrighe nuove\n>>>>>>> FINE\n")
        sb.append("Per un file nuovo: «NUOVO FILE: percorso» seguito da un blocco ``` con il contenuto completo. ")
        sb.append("Il testo in CERCA deve comparire una sola volta nel file: includi qualche riga di contesto. Più blocchi per lo stesso file sono ammessi. ")
        sb.append("Spiega brevemente le modifiche. Non dire che sono già applicate: lo diventano solo quando l'utente scrive «applica».\n")
        return sb.toString()
    }

    // ─── richieste di lettura del modello ───

    data class ToolRequest(val kind: String, val arg: String, val from: Int = 1, val to: Int = Int.MAX_VALUE)

    fun toolRequests(output: String): List<ToolRequest> {
        if (project == null) return emptyList()
        val out = ArrayList<ToolRequest>()
        for (line in output.lineSequence()) {
            TOOL_READ.matchEntire(line)?.let { m ->
                val (a, b) = range(m.groupValues[2])
                out.add(ToolRequest("LEGGI", EditParser.cleanPath(m.groupValues[1]), a, b))
            } ?: TOOL_SEARCH.matchEntire(line)?.let { out.add(ToolRequest("CERCA", it.groupValues[1].trim())) }
                ?: TOOL_MAP.matchEntire(line)?.let { out.add(ToolRequest("MAPPA", it.groupValues[1].trim())) }
                ?: TOOL_WHERE.matchEntire(line)?.let { out.add(ToolRequest("DOVE", it.groupValues[1].trim())) }
        }
        return out.distinct().take(8)
    }

    /** Esegue le richieste e restituisce il materiale da passare al modello (entro FILES.max_read_chars). */
    fun runTools(reqs: List<ToolRequest>): String {
        val p = project ?: return NO_PROJECT
        val budget = config.int("FILES.max_read_chars", 12000).coerceAtLeast(2000)
        val per = maxOf(1500, budget / maxOf(1, reqs.size))
        return reqs.joinToString("\n\n") { r ->
            when (r.kind) {
                "LEGGI" -> p.read(r.arg, r.from, r.to, per)
                "MAPPA" -> codeMap(p).render(r.arg, per)
                "DOVE" -> Text.truncate(codeMap(p).where(r.arg), per)
                else -> Text.truncate(p.search(r.arg), per)
            }
        }
    }

    /** Toglie dalla risposta finale le righe di richiesta rimaste (LEGGI:/CERCA:). */
    fun stripRequests(output: String): String =
        if (project == null) output
        else output.lineSequence().filterNot { TOOL_READ.matches(it) || TOOL_SEARCH.matches(it) || TOOL_MAP.matches(it) || TOOL_WHERE.matches(it) }.joinToString("\n").trim()

    // ─── modifiche ───

    data class Proposal(val changes: List<PendingChange>, val errors: List<String>)

    /** Trova i blocchi di modifica nella risposta e prepara le modifiche in sospeso (sostituiscono quelle precedenti). */
    fun propose(output: String): Proposal {
        if (!enabled) return Proposal(emptyList(), emptyList())
        val edits = EditParser.parse(output)
        if (edits.isEmpty()) return Proposal(emptyList(), emptyList())
        val errors = ArrayList<String>()
        val byFile = LinkedHashMap<File, Pair<String, ArrayList<FileEdit>>>()
        for (e in edits) {
            val target = writableTarget(e.path)
            if (target == null) { errors.add("«${e.path}»: fuori dal progetto e dagli allegati, ignorata."); continue }
            byFile.getOrPut(target.first) { target.second to ArrayList() }.second.add(e)
        }
        val changes = ArrayList<PendingChange>()
        for ((file, pair) in byFile) {
            val (rel, list) = pair
            val exists = file.isFile
            val original: String? = if (exists) {
                val bytes = try { file.readBytes() } catch (e: Exception) { errors.add("«$rel»: lettura non riuscita (${e.message})."); continue }
                if (FileReading.looksBinary(bytes)) { errors.add("«$rel»: file binario, non modificabile."); continue }
                FileReading.decode(bytes)
            } else null
            val crlf = original?.contains("\r\n") == true
            var text = original?.replace("\r\n", "\n")
            var failed = false
            for (e in list) {
                if (e.search == null) { text = e.replace; continue }
                if (text == null) {
                    if (e.search.isBlank()) { text = e.replace.let { if (it.endsWith("\n")) it else it + "\n" }; continue }
                    errors.add("«$rel»: il file non esiste, impossibile cercare il testo da sostituire."); failed = true; break
                }
                when (val r = Replacer.replace(text, e.search, e.replace)) {
                    is Replacer.Result.Ok -> text = r.text
                    is Replacer.Result.NotFound -> { errors.add("«$rel»: testo da sostituire non trovato (${preview(e.search)})."); failed = true }
                    is Replacer.Result.Ambiguous -> { errors.add("«$rel»: testo da sostituire presente ${r.count} volte, serve più contesto (${preview(e.search)})."); failed = true }
                }
                if (failed) break
            }
            if (failed || text == null) continue
            var after: String = text
            if (crlf) after = after.replace("\n", "\r\n")
            if (after == original) { errors.add("«$rel»: la modifica non cambia il file."); continue }
            val diff = LineDiff.unified(original, after, rel)
            changes.add(PendingChange(changes.size + 1, rel, file, original, after, diff))
        }
        if (changes.isNotEmpty()) _pending.value = changes
        return Proposal(changes, errors)
    }

    private fun preview(s: String): String = "«" + Text.truncate(s.trim().lineSequence().firstOrNull().orEmpty(), 60) + "…»"

    /** Destinazione scrivibile: dentro il progetto, oppure uno dei file allegati (per percorso o per nome). */
    private fun writableTarget(path: String): Pair<File, String>? {
        val clean = EditParser.cleanPath(path)
        if (clean.isEmpty()) return null
        val parts = clean.split('/')
        if (parts.any { it.lowercase() in setOf(".git", ".gradle", ".idea") }) return null
        project?.let { p ->
            val f = p.resolve(clean)
            if (f != null && !f.isDirectory) return f to p.relative(f)
        }
        val att = synchronized(lock) { attached.values.toList() }
        att.firstOrNull { it.path == File(clean).absoluteFile.path || it.canonicalPath == File(clean).absoluteFile.path }?.let { return it to it.name }
        att.filter { it.name == clean.substringAfterLast('/') }.let { if (it.size == 1) return it[0] to it[0].name }
        return null
    }

    fun clearPending() { _pending.value = emptyList() }

    fun pendingText(full: Boolean): String {
        val list = _pending.value
        if (list.isEmpty()) return "Nessuna modifica in sospeso."
        val sb = StringBuilder("Modifiche in sospeso:\n")
        for (c in list) {
            sb.append("${c.id}) ${c.rel}${if (c.before == null) " (nuovo file)" else ""}  +${c.added} −${c.removed}\n")
            if (full) sb.append(Text.truncate(c.diff, 6000)).append('\n')
        }
        sb.append("Scrivi «applica» (o «applica 1,3»), «scarta», o «modifiche» per rivederle.")
        return sb.toString().trimEnd()
    }

    fun summary(p: Proposal): String {
        val sb = StringBuilder()
        if (p.changes.isNotEmpty()) {
            sb.append("Modifiche proposte (non ancora applicate): ")
            sb.append(p.changes.joinToString(" · ") { "${it.id}) ${it.rel} +${it.added} −${it.removed}" })
            sb.append(". Scrivi «applica» per scriverle (con copia di sicurezza), «modifiche» per vedere il confronto, «scarta» per lasciarle perdere.")
        }
        if (p.errors.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append("Blocchi di modifica non utilizzabili: ").append(p.errors.joinToString(" "))
        }
        return sb.toString()
    }

    fun discard(): String {
        val n = _pending.value.size
        clearPending()
        return if (n == 0) "Nessuna modifica in sospeso." else "Scartate $n modifiche: nessun file è stato toccato."
    }

    // ─── applica / annulla ───

    private data class Applied(val path: String, val backup: String?, val created: Boolean, val afterHash: String)
    private data class Batch(val stamp: String, val time: String, val entries: List<Applied>)

    /** Scrive le modifiche in sospeso (tutte o quelle indicate), con copia di sicurezza; restituisce l'esito. */
    fun apply(ids: List<Int>? = null): String = synchronized(lock) {
        val all = _pending.value
        if (all.isEmpty()) return "Nessuna modifica in sospeso."
        val chosen = if (ids == null) all else all.filter { it.id in ids }
        if (chosen.isEmpty()) return "Nessuna modifica con quei numeri (disponibili: ${all.joinToString(", ") { it.id.toString() }})."
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS"))
        val dir = File(historyDir, stamp)
        val done = ArrayList<Applied>()
        val report = ArrayList<String>()
        for (c in chosen) {
            try {
                if (!stillWritable(c.file)) { report.add("✗ ${c.rel}: non più scrivibile (progetto chiuso o fuori cartella)."); continue }
                val current: String? = if (c.file.isFile) FileReading.decode(c.file.readBytes()) else null
                if (current != c.before) { report.add("✗ ${c.rel}: il file è cambiato dopo la proposta, chiedi una nuova modifica."); continue }
                var backup: String? = null
                if (current != null) {
                    dir.mkdirs()
                    val b = File(dir, "${done.size + 1}_${c.file.name}")
                    Files.copy(c.file.toPath(), b.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
                    backup = b.path
                }
                c.file.parentFile?.mkdirs()
                writeAtomic(c.file, c.after)
                done.add(Applied(c.file.path, backup, current == null, Text.sha256Hex(c.after)))
                report.add("✓ ${c.rel}${if (current == null) " (creato)" else ""}  +${c.added} −${c.removed}")
            } catch (e: Exception) {
                report.add("✗ ${c.rel}: scrittura non riuscita (${e.message}).")
            }
        }
        _pending.value = all.filter { it !in chosen }
        if (done.isNotEmpty()) {
            val hist = loadHistory().toMutableList()
            hist.add(Batch(stamp, Text.dateIt(), done))
            saveHistory(trimHistory(hist))
            project?.refresh()
        }
        val tail = if (done.isNotEmpty()) "\nCopia di sicurezza fatta: «annulla» ripristina questi file." else ""
        "Applicazione modifiche:\n" + report.joinToString("\n") + tail +
            (if (_pending.value.isNotEmpty()) "\nRestano in sospeso: ${_pending.value.joinToString(", ") { "${it.id}) ${it.rel}" }}." else "")
    }

    /** File scritti nell'ultima applicazione riuscita (per il caso attivo). */
    fun lastAppliedFiles(): List<String> = loadHistory().lastOrNull()?.entries?.map { File(it.path).name } ?: emptyList()

    private fun stillWritable(f: File): Boolean {
        project?.let { if (it.inside(f)) return true }
        return synchronized(lock) { attached.containsKey(f.canonicalPath) || attached.values.any { it.path == f.path } }
    }

    /** Ripristina l'ultimo gruppo di modifiche applicate. Senza «forzato» salta i file modificati dopo. */
    fun undo(force: Boolean): String = synchronized(lock) {
        val hist = loadHistory().toMutableList()
        val last = hist.removeLastOrNull() ?: return "Nessuna modifica da annullare."
        val report = ArrayList<String>()
        val kept = ArrayList<Applied>()
        for (e in last.entries.reversed()) {
            val f = File(e.path)
            try {
                val now = if (f.isFile) Text.sha256Hex(FileReading.decode(f.readBytes())) else null
                if (now != e.afterHash && !force) {
                    report.add("✗ ${f.name}: modificato dopo l'applicazione, lasciato com'è (scrivi «annulla forzato» per ripristinarlo comunque).")
                    kept.add(e); continue
                }
                if (e.created) {
                    if (f.isFile) f.delete()
                    report.add("✓ ${f.name}: rimosso (era stato creato).")
                } else {
                    val b = File(e.backup ?: "")
                    if (!b.isFile) { report.add("✗ ${f.name}: copia di sicurezza mancante."); kept.add(e); continue }
                    Files.copy(b.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    report.add("✓ ${f.name}: ripristinato.")
                }
            } catch (ex: Exception) {
                report.add("✗ ${f.name}: ripristino non riuscito (${ex.message})."); kept.add(e)
            }
        }
        if (kept.isNotEmpty()) hist.add(last.copy(entries = kept.reversed()))
        saveHistory(hist)
        project?.refresh()
        "Annullamento delle modifiche del ${last.time}:\n" + report.joinToString("\n")
    }

    fun historyText(): String {
        val hist = loadHistory()
        if (hist.isEmpty()) return "Nessuna modifica applicata finora."
        return "Ultime modifiche applicate (la più recente per ultima; «annulla» ripristina l'ultima):\n" +
            hist.takeLast(10).joinToString("\n") { b -> "${b.time}: " + b.entries.joinToString(", ") { File(it.path).name + if (it.created) " (creato)" else "" } }
    }

    private fun writeAtomic(f: File, text: String) {
        val tmp = File(f.parentFile ?: File("."), ".${f.name}.tmp-coscienza")
        tmp.writeText(text, Charsets.UTF_8)
        try {
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun loadHistory(): List<Batch> = try {
        if (!historyFile.isFile) emptyList()
        else Json.parse(historyFile.readText(Charsets.UTF_8)).jList().orEmpty().mapNotNull { b ->
            val m = b.jMap() ?: return@mapNotNull null
            Batch(m["stamp"].jStr() ?: "", m["time"].jStr() ?: "", m["entries"].jList().orEmpty().mapNotNull { e ->
                val x = e.jMap() ?: return@mapNotNull null
                Applied(x["path"].jStr() ?: return@mapNotNull null, x["backup"].jStr(), x["created"].jBool() ?: false, x["after"].jStr() ?: "")
            })
        }
    } catch (e: Exception) {
        CoreLog.w("Storico modifiche non leggibile: ${e.message}"); emptyList()
    }

    private fun saveHistory(list: List<Batch>) {
        historyDir.mkdirs()
        val json = Json.stringify(list.map { b ->
            mapOf("stamp" to b.stamp, "time" to b.time, "entries" to b.entries.map {
                mapOf("path" to it.path, "backup" to it.backup, "created" to it.created, "after" to it.afterHash)
            })
        }, pretty = true)
        writeAtomic(historyFile, json)
    }

    /** Tiene gli ultimi FILES.backups_keep gruppi e cancella le copie di sicurezza più vecchie. */
    private fun trimHistory(list: MutableList<Batch>): List<Batch> {
        val keep = config.int("FILES.backups_keep", 30).coerceAtLeast(1)
        while (list.size > keep) {
            val old = list.removeAt(0)
            try { File(historyDir, old.stamp).deleteRecursively() } catch (_: Exception) {}
        }
        return list
    }

    companion object {
        const val NO_PROJECT = "Nessun progetto aperto: scrivi «apri progetto <percorso della cartella>»."

        private val OPEN = Regex("(?i)^\\s*(?:apri\\s+(?:il\\s+)?progetto|apri\\s+(?:la\\s+)?cartella)\\s*:?\\s+(.+?)\\s*$")
        private val CLOSE = Regex("(?i)^\\s*chiudi\\s+(?:il\\s+)?progetto\\s*[.!]?\\s*$")
        private val TREE = Regex("(?i)^\\s*(?:file|elenco file|albero|mostra file|file del progetto|progetto)\\s*[?.!]?\\s*$")
        private val REFRESH = Regex("(?i)^\\s*aggiorna\\s+(?:il\\s+)?progetto\\s*[.!]?\\s*$")
        private val READ = Regex("(?i)^\\s*(?:leggi|apri file|mostra file)\\s*:?\\s+(\\S+)(?:\\s+(?:righe\\s+)?(\\d+\\s*[-–]\\s*\\d+|\\d+))?\\s*$")
        private val SEARCH = Regex("(?i)^\\s*cerca\\s+(?:nei\\s+file|nel\\s+progetto|nel\\s+codice)\\s*:?\\s+(.+?)\\s*$")
        private val SHOW = Regex("(?i)^\\s*(?:modifiche|mostra modifiche|modifiche in sospeso|diff)\\s*[?.!]?\\s*$")
        private val APPLY = Regex("(?i)^\\s*applica(?:\\s+(?:le\\s+)?modifiche)?\\s*([\\d,\\s e]*|tutt[eoi]?)\\s*[.!]?\\s*$")
        private val DISCARD = Regex("(?i)^\\s*(?:scarta|scarta\\s+(?:le\\s+)?modifiche|rifiuta\\s+(?:le\\s+)?modifiche)\\s*[.!]?\\s*$")
        private val UNDO = Regex("(?i)^\\s*annulla(?:\\s+(?:le\\s+)?(?:ultime\\s+)?modifiche)?\\s*(forzato)?\\s*[.!]?\\s*$")
        private val HISTORY = Regex("(?i)^\\s*(?:storico\\s+modifiche|storia\\s+modifiche|copie\\s+di\\s+sicurezza)\\s*[?.!]?\\s*$")

        private val TOOL_READ = Regex("^\\s*[-*`>]*\\s*LEGGI\\s*:\\s*`?([^`\\s]+)`?(?:\\s+(?:righe\\s+)?(\\d+\\s*[-–]\\s*\\d+))?\\s*`?\\s*$")
        private val TOOL_SEARCH = Regex("^\\s*[-*`>]*\\s*CERCA\\s*:\\s*(.+?)\\s*`?\\s*$")
        private val TOOL_MAP = Regex("^\\s*[-*`>]*\\s*MAPPA\\s*:?\\s*`?([^`]*?)`?\\s*$")
        private val TOOL_WHERE = Regex("^\\s*[-*`>]*\\s*DOVE\\s*:\\s*`?([\\w.$:]+)`?\\s*$")
        private val DECOMPILE = Regex("(?i)^\\s*decompila(?:\\s+(?:il\\s+file\\s+|file\\s+)?(.+?))?\\s*[.!]?\\s*$")
        private val MAP = Regex("(?i)^\\s*(?:mappa|mappa del codice|mappa del progetto)\\s*:?\\s*([^\\s?!]*)\\s*[?.!]?\\s*$")
        private val WHERE = Regex("(?i)^\\s*(?:dove\\s+(?:è|e|sta|si trova|viene usat[oa])\\s+|dove\\s*:\\s*|chi\\s+(?:usa|chiama)\\s+)`?([\\w.$:]+)`?\\s*[?.!]?\\s*$")

        fun range(s: String): Pair<Int, Int> {
            val t = s.trim()
            if (t.isEmpty()) return 1 to Int.MAX_VALUE
            val parts = t.split(Regex("\\s*[-–]\\s*"))
            val a = parts[0].toIntOrNull() ?: 1
            val b = parts.getOrNull(1)?.toIntOrNull() ?: (a + 199)
            return a.coerceAtLeast(1) to maxOf(a, b)
        }
    }
}

/** Sostituzione del testo CERCA: esatta, poi ignorando gli spazi a fine riga, poi l'indentazione, poi i numeri di riga copiati. */
object Replacer {
    sealed class Result {
        data class Ok(val text: String) : Result()
        object NotFound : Result()
        data class Ambiguous(val count: Int) : Result()
    }

    private val LINE_NO = Regex("^\\s*\\d+\\| ?")

    fun replace(text: String, search: String, replace: String): Result {
        if (search.isEmpty()) return Result.NotFound
        exact(text, search, replace)?.let { return it }
        val noNumbers = search.lines().takeIf { l -> l.filter { it.isNotBlank() }.all { LINE_NO.containsMatchIn(it) } }
        val variants = listOfNotNull(search, noNumbers?.joinToString("\n") { LINE_NO.replaceFirst(it, "") })
        for ((i, s) in variants.withIndex()) {
            if (i > 0) exact(text, s, replace)?.let { return it }
            byLines(text, s, replace) { it.trimEnd() }?.let { return it }
            byLines(text, s, replace) { it.trim() }?.let { return it }
        }
        return Result.NotFound
    }

    private fun exact(text: String, search: String, replace: String): Result? {
        val first = text.indexOf(search)
        if (first < 0) return null
        val second = text.indexOf(search, first + 1)
        if (second >= 0) return Result.Ambiguous(Regex(Regex.escape(search)).findAll(text).count())
        return Result.Ok(text.substring(0, first) + replace + text.substring(first + search.length))
    }

    private fun byLines(text: String, search: String, replace: String, norm: (String) -> String): Result? {
        val lines = text.split('\n')
        val want = search.trim('\n').split('\n').map(norm)
        if (want.isEmpty() || want.all { it.isEmpty() }) return null
        val hits = ArrayList<Int>()
        for (i in 0..(lines.size - want.size)) {
            var ok = true
            for (k in want.indices) if (norm(lines[i + k]) != want[k]) { ok = false; break }
            if (ok) hits.add(i)
        }
        if (hits.isEmpty()) return null
        if (hits.size > 1) return Result.Ambiguous(hits.size)
        val i = hits[0]
        val repl = replace.trim('\n').let { if (it.isEmpty()) emptyList() else it.split('\n') }
        val out = lines.subList(0, i) + repl + lines.subList(i + want.size, lines.size)
        return Result.Ok(out.joinToString("\n"))
    }
}
