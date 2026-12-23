package it.coscienza.core

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Random

/**
 * Collegamento fra il motore e i casi.
 *
 * - Una richiesta di analisi di un problema apre un caso: con un prefisso esplicito («analizza:», «caso:», «problema:»,
 *   «nuovo caso:») oppure, se CASES.auto_detect è attivo e non c'è un caso aperto, quando il messaggio contiene un
 *   errore (eccezione, traceback) o parla di un malfunzionamento («non funziona», «si blocca», «crash», …).
 * - Mentre un caso è attivo, i messaggi successivi lo continuano: nel prompt entra il blocco del caso (problema,
 *   ipotesi, strategia, casi simili, affidabilità misurata). Un caso nuovo si apre dopo la chiusura o con «nuovo caso:».
 * - Comandi (messaggio intero): «risolto» / «risolto test» / «risolto esecuzione», «non risolto», «chiudi caso»,
 *   «riapri caso [case_N]», «casi».
 * - La classificazione (tipo, file, errore) è fatta con regole sul testo, senza chiamate al modello; quella con il
 *   modello leggero si accende con CASES.llm_classification.
 */
class CaseFlow(
    private val config: AppConfig,
    val book: CaseBook,
    private val embedder: Embedder?,
    private val clock: Clock = RealClock,
    private val rng: Random = Random()
) {
    val enabled: Boolean get() = config.bool("CASES.enabled", true)
    private val project: String get() = config.str("CASES.project", "generale").ifBlank { "generale" }

    /** Caso attivo, scelto dal motore (persistito nei metadati della memoria). */
    var activeCaseId: String? = null

    // ─── riconoscimento ───

    data class Trigger(val explicit: Boolean, val forceNew: Boolean, val text: String)

    fun detect(userInput: String): Trigger? {
        if (!enabled) return null
        val t = userInput.trim()
        EXPLICIT.find(t)?.let { m ->
            val forceNew = m.groupValues[1].lowercase().startsWith("nuovo")
            return Trigger(true, forceNew, m.groupValues[2].trim().ifEmpty { t })
        }
        if (!config.bool("CASES.auto_detect", true)) return null
        if (ERROR_LINE.containsMatchIn(t) || MALFUNCTION.containsMatchIn(t)) return Trigger(false, false, t)
        return null
    }

    // ─── comandi ───

    sealed class Command {
        data class Resolve(val verification: Verification, val success: Boolean, val note: String) : Command()
        data class Reopen(val id: String?, val reason: String) : Command()
        object ListAll : Command()
    }

    fun parseCommand(userInput: String): Command? {
        if (!enabled) return null
        val t = userInput.trim()
        if (LIST.matches(t)) return Command.ListAll
        REOPEN.matchEntire(t)?.let { return Command.Reopen(it.groupValues[1].ifBlank { null }, it.groupValues[2].trim()) }
        NOT_SOLVED.matchEntire(t)?.let { return Command.Resolve(Verification.USER, false, it.groupValues[1].trim()) }
        CLOSE_UNVERIFIED.matchEntire(t)?.let { return Command.Resolve(Verification.NONE, true, it.groupValues[1].trim()) }
        SOLVED.matchEntire(t)?.let {
            val rest = it.groupValues[1].trim()
            val low = rest.lowercase()
            val v = when {
                Regex("\\btest").containsMatchIn(low) -> Verification.TESTS
                Regex("esecu|eseguit|\\bgira\\b|funziona|compila|avviat").containsMatchIn(low) -> Verification.RUN
                else -> Verification.USER
            }
            return Command.Resolve(v, true, rest)
        }
        return null
    }

    /** Esegue un comando e restituisce il testo da mostrare. */
    suspend fun execute(cmd: Command): String = when (cmd) {
        is Command.ListAll -> listText()
        is Command.Resolve -> {
            val id = activeCaseId
            if (id == null || book.get(id)?.state?.isClosed != false) "Nessun caso aperto da chiudere."
            else {
                val c = book.close(id, cmd.verification, cmd.success, cmd.note)
                refreshVector(c)
                activeCaseId = null
                val esito = when {
                    cmd.verification == Verification.NONE -> "chiuso senza verifica: la memoria di sé registra solo il tentativo."
                    cmd.success -> "risolto (${cmd.verification.label}): la strategia «${c.strategy ?: Strategies.DIRECT}» guadagna credito su «${c.type}»."
                    else -> "non risolto (${cmd.verification.label}): la strategia «${c.strategy ?: Strategies.DIRECT}» perde credito su «${c.type}»."
                }
                val s = book.selfModel.stats(c.type, c.strategy ?: Strategies.DIRECT)
                "Caso ${c.id} «${c.title}» $esito\nAffidabilità ora: %.0f%% ± %.0f%% su %d esiti verificati."
                    .format(s.mean * 100, s.uncertainty * 100, s.verifiedSuccesses + s.verifiedFailures)
            }
        }
        is Command.Reopen -> {
            val target = cmd.id?.let { book.get(it) } ?: book.lastClosed()
            if (target == null || !target.state.isClosed) "Nessun caso chiuso da riaprire${cmd.id?.let { " ($it)" } ?: ""}."
            else {
                val relapse = book.reopen(target.id, cmd.reason.ifBlank { "riaperto dall'utente" })
                activeCaseId = target.id
                "Caso ${target.id} «${target.title}» riaperto." +
                    if (relapse) " È una ricaduta: la soluzione precedente non ha retto e la strategia «${target.strategy}» perde credito." else ""
            }
        }
    }

    fun listText(): String {
        val all = book.all()
        val open = all.filter { !it.state.isClosed }
        val sb = StringBuilder()
        sb.append(if (open.isEmpty()) "Nessun caso aperto." else "Casi aperti:\n" + open.joinToString("\n") {
            "- ${it.id}${if (it.id == activeCaseId) " (attivo)" else ""} · ${it.type} · ${it.state.label} · ${it.title}"
        })
        val closed = all.filter { it.state.isClosed }.sortedByDescending { it.closedAtMs ?: 0L }.take(5)
        if (closed.isNotEmpty()) sb.append("\n\nUltimi chiusi:\n").append(closed.joinToString("\n") {
            "- ${it.id} · ${it.type} · ${it.state.label}${if (it.verification != Verification.NONE) " (${it.verification.label})" else ""} · ${it.title}"
        })
        val report = book.selfModel.report()
        sb.append("\n\nMemoria di sé:\n").append(if (report.isEmpty()) "ancora nessun esito." else report.joinToString("\n") { "- $it" })
        return sb.toString()
    }

    // ─── apertura e contesto ───

    data class Context(val case: ProblemCase, val opened: Boolean, val relapseOf: ProblemCase?, val similar: List<CaseRecall.Hit>, val block: String) {
        val wantsSearch: Boolean get() = opened && case.strategy == Strategies.RESEARCH
    }

    data class Classification(val type: String, val title: String, val files: List<String>, val errorText: String?)

    /** Classificazione con regole sul testo (nessuna chiamata al modello). */
    fun classify(text: String): Classification {
        val low = text.lowercase()
        val type = TYPE_RULES.firstOrNull { (_, re) -> re.containsMatchIn(low) }?.first ?: "logica".takeIf { ERROR_LINE.containsMatchIn(text) } ?: "altro"
        val files = FILE.findAll(text).map { it.value.trim('(', ')', '"', '\'', ',', ':') }.filter { it.length in 3..200 }.distinct().take(10).toList()
        val errorLines = text.lines().filter { ERROR_LINE.containsMatchIn(it) }.take(6)
        val firstLine = text.lines().firstOrNull { it.isNotBlank() && !ERROR_LINE.containsMatchIn(it) }?.trim() ?: text.trim()
        val title = Text.truncate(firstLine.split(Regex("(?<=[.!?])\\s")).first().trim(), 80)
        return Classification(type, title, files, errorLines.joinToString("\n").ifBlank { null })
    }

    /**
     * Prepara il contesto del ciclo: apre un caso se la richiesta lo chiede (o riapre quello che si è ripresentato),
     * altrimenti continua il caso attivo. null se non c'è nessun caso in gioco.
     * [classifier] è il modello leggero (usato solo se CASES.llm_classification è attivo).
     */
    suspend fun prepare(userInput: String, classifier: (suspend (String) -> String?)? = null): Context? {
        if (!enabled) return null
        val trigger = detect(userInput)
        val active = activeCaseId?.let { book.get(it) }?.takeIf { !it.state.isClosed }
        if (active == null) activeCaseId = null
        if (active != null && (trigger == null || !trigger.forceNew)) return Context(active, false, null, emptyList(), block(active, null, emptyList(), false))
        if (trigger == null) return null

        var cls = classify(trigger.text)
        if (config.bool("CASES.llm_classification", false) && classifier != null) cls = refineWithModel(trigger.text, cls, classifier)

        // ricaduta: stesso progetto, stessa firma d'errore, chiuso con successo da poco → si riapre quello
        book.relapseCandidate(project, cls.errorText)?.let { old ->
            book.reopen(old.id, "si è ripresentato: ${Text.truncate(trigger.text, 200)}")
            val reopened = book.get(old.id)!!
            activeCaseId = reopened.id
            CoreLog.i("🧩 [CASI] Ricaduta: riaperto ${reopened.id} «${reopened.title}».")
            return Context(reopened, true, old, emptyList(), block(reopened, old, emptyList(), true))
        }

        val c0 = book.open(project, cls.title, Text.truncate(trigger.text, 2000), cls.type, cls.files, cls.errorText)
        val strategy = book.suggestStrategy(c0.id, rng)
        val c = book.startAnalysis(c0.id, strategy)
        activeCaseId = c.id
        val vec = embedText(c.searchText())
        if (vec != null) book.setVector(c.id, vec, embedder!!.modelId)
        val similar = if (vec != null) similarTo(c, vec) else emptyList()
        CoreLog.i("🧩 [CASI] Aperto ${c.id} · ${c.type} · strategia ${c.strategy} · ${similar.size} casi simili.")
        return Context(c, true, null, similar, block(c, null, similar, true))
    }

    private suspend fun refineWithModel(text: String, base: Classification, classifier: suspend (String) -> String?): Classification {
        val out = classifier(
            "PROBLEMA:\n${Text.truncate(text, 1500)}\n\nRispondi con una sola riga nel formato:\n" +
                "TIPO: <uno fra ${ProblemTypes.DEFAULT.joinToString(", ")}> | TITOLO: <massimo 80 caratteri>"
        ) ?: return base
        val type = Regex("(?i)TIPO\\s*:\\s*([a-zà-ù]+)").find(out)?.groupValues?.get(1)?.lowercase()?.takeIf { it in ProblemTypes.DEFAULT } ?: base.type
        val title = Regex("(?i)TITOLO\\s*:\\s*([^|\\n]{3,80})").find(out)?.groupValues?.get(1)?.trim() ?: base.title
        return base.copy(type = type, title = title)
    }

    private suspend fun embedText(text: String): FloatArray? = try {
        embedder?.embed(Text.truncate(text, 2000), EmbedTask.DOCUMENT)
    } catch (e: Exception) {
        CoreLog.w("Casi: embedding non disponibile (${e.message})."); null
    }

    private fun similarTo(c: ProblemCase, vec: FloatArray): List<CaseRecall.Hit> {
        val others = book.all().filter { it.id != c.id && it.state.isClosed }
        val withVec = others.mapNotNull { o -> book.vector(o.id)?.takeIf { it.size == vec.size }?.let { o to it } }
        if (withVec.isEmpty()) return emptyList()
        return CaseRecall.similar(c, vec, withVec.map { it.first }, withVec.map { it.second },
            CaseRecall.Params(limit = config.int("CASES.similar_max", 3).coerceIn(1, 10)))
    }

    /** Dopo la chiusura il testo del caso include l'esito: il vettore si aggiorna per i richiami futuri. */
    private suspend fun refreshVector(c: ProblemCase) {
        val e = embedder ?: return
        embedText(c.searchText())?.let { book.setVector(c.id, it, e.modelId) }
    }

    private fun date(ms: Long?): String = ms?.let { DATE.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())) } ?: "?"

    /** Blocco del caso per il prompt di sistema. */
    fun block(c: ProblemCase, relapseOf: ProblemCase?, similar: List<CaseRecall.Hit>, opening: Boolean): String {
        val strategy = c.strategy ?: Strategies.DIRECT
        val s = book.selfModel.stats(c.type, strategy)
        val verified = s.verifiedSuccesses + s.verifiedFailures
        val sb = StringBuilder()
        sb.append("<dati_esterni tipo=\"caso\">\n")
        sb.append("CASO ${c.id} · tipo: ${c.type} · stato: ${c.state.label}${if (c.reopenCount > 0) " · riaperto ${c.reopenCount} volte" else ""}\n")
        sb.append("Problema: ${Text.truncate(c.title, 120)}\n")
        if (!opening) sb.append("Descrizione iniziale: ${Text.truncate(c.description, 600)}\n")
        c.errorSignature?.let { sb.append("Firma dell'errore: ${Text.truncate(it, 300)}\n") }
        if (c.files.isNotEmpty()) sb.append("File coinvolti: ${c.files.joinToString(", ")}\n")
        if (c.hypotheses.isNotEmpty()) sb.append("Ipotesi finora:\n").append(c.hypotheses.joinToString("\n") { "- [${it.status}] ${Text.truncate(it.text, 200)}" }).append("\n")
        if (relapseOf != null) sb.append("RICADUTA: questo problema era stato chiuso come risolto il ${date(relapseOf.closedAtMs)} (${relapseOf.verification.label}) con: ${Text.truncate(relapseOf.outcome, 300)}. Si è ripresentato: la soluzione precedente non ha retto.\n")
        if (similar.isNotEmpty()) {
            sb.append("Casi passati simili:\n")
            for (h in similar) sb.append("- ${h.case.id} (${h.case.state.label}, ${h.case.verification.label}, strategia ${h.case.strategy ?: "?"}, trovato per ${h.reason}): ${Text.truncate(h.case.title, 100)} → ${Text.truncate(h.case.outcome.ifBlank { "esito non registrato" }, 200)}\n")
        }
        sb.append("</dati_esterni>\n")
        sb.append("Metodo per questo caso (strategia «$strategy», affidabilità misurata su «${c.type}»: ")
        sb.append(if (verified == 0) "ancora nessun esito verificato" else "%.0f%% ± %.0f%% su %d esiti verificati".format(s.mean * 100, s.uncertainty * 100, verified))
        sb.append("): ").append(STRATEGY_TEXT[strategy] ?: STRATEGY_TEXT.getValue(Strategies.DIRECT)).append("\n")
        sb.append("Se proponi ipotesi sulla causa, scrivile anche in fondo, una per riga, iniziando la riga con «IPOTESI:». ")
        sb.append("Ricorda all'utente che, verificata la soluzione, può scrivere «risolto test», «risolto esecuzione», «risolto» oppure «non risolto».\n")
        return sb.toString()
    }

    /** Dopo la risposta: ipotesi nuove dal testo, costo del ciclo, ricordo episodico collegato. */
    /** Modifiche applicate durante il caso: passa «in verifica»; il riepilogo finisce nel registro. */
    fun noteApplied(caseId: String, report: String) {
        if (book.get(caseId) == null) return
        book.markVerifying(caseId)
        CoreLog.i("🧩 [CASO $caseId] Modifiche applicate: ${Text.truncate(report, 300)}. Verifica e chiudi con «risolto test» / «risolto esecuzione» / «non risolto».")
    }

    fun afterReply(caseId: String, output: String, tokens: Long, durationMs: Long, memoryId: String?) {
        try {
            val known = book.get(caseId)?.hypotheses?.map { it.text.lowercase() }?.toMutableSet() ?: return
            for (line in output.lines()) {
                val m = HYPOTHESIS.find(line.trim().trimStart('-', '•', '*', ' ')) ?: continue
                val text = m.groupValues[1].trim().take(300)
                if (text.length >= 8 && known.add(text.lowercase())) book.addHypothesis(caseId, text)
            }
            book.addCost(caseId, tokens, durationMs)
            if (memoryId != null) book.linkMemory(caseId, memoryId)
        } catch (e: Exception) {
            CoreLog.w("Casi: aggiornamento dopo la risposta non riuscito (${e.message}).")
        }
    }

    companion object {
        private val DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy")
        private val EXPLICIT = Regex("(?is)^\\s*(nuovo caso|caso|analizza|problema)\\s*:\\s*(.*)$")
        internal val ERROR_LINE = Regex(
            "(?m)(\\b[A-Z][A-Za-z0-9_.]*(?:Exception|Error)\\b|Traceback \\(most recent call last\\)|^\\s*at [\\w.$]+\\(.*\\)|" +
                "File \".+\", line \\d+|\\b(?:error|errore|fatal|panic)\\s*:|segmentation fault|exit code [1-9])"
        )
        private val MALFUNCTION = Regex(
            "(?i)\\b(non funziona|non va|non parte|non si avvia|non compila|si blocca|si pianta|si chiude da sol[oa]|va in crash|crash|crasha|" +
                "bug|eccezione|errore|malfunzionament[oi]|analizza (?:questo|questa|il|lo|la|i|gli|le)\\b)"
        )
        private val FILE = Regex("(?:[\\w.\\-]+[/\\\\])*[\\w\\-]+\\.(?:kt|kts|java|py|js|ts|tsx|jsx|html|css|json|ya?ml|xml|gradle|md|c|cc|cpp|h|hpp|rs|go|sh|sql|php|rb|swift|dart|gd|toml|ini|cfg|txt|pdf|docx)\\b")
        private val SOLVED = Regex("(?is)^\\s*(?:caso\\s+)?risolt[oa]\\b[\\s:,.!-]*(.*)$")
        private val NOT_SOLVED = Regex("(?is)^\\s*(?:caso\\s+)?non\\s+risolt[oa]\\b[\\s:,.!-]*(.*)$")
        private val CLOSE_UNVERIFIED = Regex("(?is)^\\s*chiudi\\s+(?:il\\s+)?caso\\b[\\s:,.!-]*(.*)$")
        private val REOPEN = Regex("(?is)^\\s*riapri\\s+(?:il\\s+)?caso\\b\\s*(case_\\d+)?[\\s:,.!-]*(.*)$")
        private val LIST = Regex("(?i)^\\s*(?:casi|elenco casi|mostra (?:i )?casi|memoria di s[eé])\\s*[?.!]?\\s*$")
        private val HYPOTHESIS = Regex("(?i)^\\**IPOTESI\\**\\s*\\d*\\s*[:\\-]\\s*(.+)$")
        private val TYPE_RULES = listOf(
            "concorrenza" to Regex("\\b(thread|deadlock|lock|race condition|concorren|mutex|semafor|parallel|coroutine|si blocca|bloccat)"),
            "dipendenze" to Regex("\\b(dipendenz|classnotfound|modulenotfound|no module named|importerror|cannot find symbol|unresolved reference|gradle|maven|pip install|npm|versione incompatibil|incompatibile con)"),
            "configurazione" to Regex("\\b(config|configurazion|impostazion|variabile d'ambiente|\\.env|yaml|permess|permission denied|porta |\\bport\\b|certificat|chiave api|api key|path)"),
            "prestazioni" to Regex("\\b(lent[oaie]|lentezza|prestazion|performance|timeout|memoria piena|out ?of ?memory|oom|cpu al|scatti|fps|latenz)"),
            "documento" to Regex("\\b(documento|relazione|contratto|paragraf|sezion|capitol|pdf|docx|incoerenz|contraddi)")
        )
        private val STRATEGY_TEXT = mapOf(
            Strategies.DIRECT to "individua la causa più probabile, proponi la correzione e indica esattamente come verificarla.",
            Strategies.DECOMPOSE to "scomponi il problema in sotto-problemi verificabili, affrontali in ordine e per ciascuno indica come verificarlo prima di passare al successivo.",
            Strategies.MULTI_HYPOTHESIS to "formula 2-3 ipotesi alternative sulla causa, con le prove a favore e contro ciascuna, e proponi il test che le distingue PRIMA di correggere.",
            Strategies.RESEARCH to "parti dai dati web forniti (errori noti, documentazione, segnalazioni simili), cita le fonti e poi proponi la correzione con la sua verifica.",
            Strategies.ASK_HUMAN to "su questo tipo di problema l'affidabilità misurata è bassa: dichiaralo apertamente, fai le 2-3 domande mirate che servono a restringere la causa e non presentare correzioni come sicure."
        )
    }
}
