package it.coscienza.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class EngineTest {
    private val goodText = "Il sistema di memoria transazionale viene spiegato qui: ogni modifica passa da una transazione, " +
        "il sistema registra gli eventi e la memoria resta coerente anche dopo un arresto improvviso del dispositivo."

    class Env(
        val main: (ChatRequest) -> Any,
        val judge: String = "ALLINEATA",
        val senses: Interoception.Senses = Interoception.Senses(2.0, 2.0, 30.0),
        configure: (AppConfig) -> Unit = {}
    ) {
        val cfg = testConfig(128).also {
            it.set("COGNITIVE_SETTINGS.active_goal", "Spiegare la memoria transazionale del sistema")
            it.set("COGNITIVE_SETTINGS.working_memory_turns", 2)
            configure(it)
        }
        val fixed = FixedInteroception(senses)
        val provider = FakeProvider { _, req ->
            val sys = req.messages.first().content
            when {
                "giudice di coerenza" in sys -> judge
                "validatore di reportistica" in sys -> "INFOS_OK"
                "modulo di ricerca web" in sys -> "- Fonte: Esempio (http://esempio.it) | Dettaglio: dato"
                else -> main(req)
            }
        }
        val asm = CoreAssembly(
            tmpDir(), cfg, FakeHttp { _, _, _, _ -> HttpResponse(404, "", emptyMap()) }, { "k" }, fixed,
            clock = FakeClock(System.currentTimeMillis()),
            providersOverride = mapOf("gemini" to provider, "groq" to provider), embedderOverride = FakeEmbedder(128), rng = java.util.Random(1)
        ).also { it.boot() }
        val engine get() = asm.engine
        fun run(text: String) = runBlocking { engine.processInteraction(text) }
    }

    companion object {
        fun newEnv(): Env = Env({ "Ho preso nota. Il tuo dentista è il martedì alle 15, te lo ricorderò quando serve." }) { it.set("CONSISTENCY_VALIDATOR_SOGLIE.goal_alignment_check", false) }
    }

    @Test fun normalCycleWritesEpisodicAndCommits() {
        val e = Env({ goodText })
        val r = e.run("Spiegami la memoria transazionale")
        assertTrue(r.toString(), r is CycleResult.Replied)
        assertEquals(1, e.asm.memory.countsByLayer()["episodic"])
        assertEquals(1, e.asm.tx.commits)
        assertNull(e.asm.tx.activeTransactionId)
        assertTrue(e.engine.tokenConsumed > 0)
        assertEquals("OK", e.engine.state.value.validation)
        assertTrue(e.asm.scriptsDir.listFiles()!!.isNotEmpty()) // copione salvato
        assertTrue(e.asm.eventLog.verify().valid)
    }

    @Test fun workingMemoryAppearsInSecondPrompt() {
        val seen = ArrayList<ChatRequest>()
        val e = Env({ seen.add(it); goodText })
        e.run("Prima domanda sulla memoria transazionale"); e.run("Seconda domanda sulla memoria transazionale del sistema")
        assertEquals(1, seen[0].messages.size - 1)           // solo system + user
        assertEquals(4, seen[1].messages.size)               // system + (user, assistant) + user
    }

    @Test fun newConversationClearsWorkingContextAndClearLayerEmptiesMemory() {
        val seen = ArrayList<ChatRequest>()
        val e = Env({ seen.add(it); goodText })
        e.run("Prima domanda sulla memoria transazionale"); e.run("Seconda domanda sulla memoria transazionale del sistema")
        assertEquals(4, seen[1].messages.size)
        runBlocking { e.engine.resetContext() }
        e.run("Terza domanda sulla memoria transazionale del sistema")
        assertEquals(2, seen[2].messages.size) // solo system + user: nessun turno precedente
        assertTrue(e.asm.memory.countsByLayer()["episodic"]!! >= 1) // la memoria a lungo termine resta
        assertTrue(e.asm.memory.clearLayer("episodic") >= 1)
        assertNull(e.asm.memory.countsByLayer()["episodic"])
        assertEquals(0, e.asm.memory.clearLayer(null))
    }

    @Test fun reconstructionIsInjectedWhenMultipleFragmentsAreRecalledAndSkippedWhenOff() {
        fun scenario(on: Boolean): String {
            val prompts = ArrayList<String>()
            val e = Env({ req ->
                val sys = req.messages.first().content
                if (sys.contains("ricostruzione della memoria")) "Il 14 ottobre hai prenotato il volo per Lisbona; poi hai cambiato hotel. Non risulta la data del ritorno."
                else { prompts.add(sys); answers[(n++) % 2] }
            }) { it.set("COGNITIVE_SETTINGS.reconstruction", on) }
            e.run("Spiegami la memoria transazionale"); e.run("Quali sono i rischi del rollback nella memoria?")
            e.run("Parlami ancora della memoria transazionale e del rollback")
            return prompts.last()
        }
        val withRec = scenario(true)
        assertTrue(withRec.contains("ricostruzione_ricordi"))
        assertTrue(withRec.contains("Lisbona"))
        assertFalse(scenario(false).contains("ricostruzione_ricordi"))
    }

    @Test fun sleepExtractsStructuredEventsAndTheyAreRecalledInThePrompt() {
        val prompts = ArrayList<String>()
        val e = Env({ req ->
            val sys = req.messages.first().content
            if (sys.contains("consolidamento"))
                "- L'utente segue il mercato forex.\n" +
                "EVENTO: quando=12 ottobre 2026 | chi=utente | cosa=Ricerca sui rischi del rollback nella memoria transazionale | dove=progetto app | esito=non indicato | stato=aperto | importanza=3\n" +
                "EVENTO: quando=non indicato | chi=x | cosa=n/d | dove=y | esito=z | stato=chiuso | importanza=1"
            else { prompts.add(sys); answers[(n++) % 2] }
        })
        e.run("Spiegami la memoria transazionale"); e.run("Quali sono i rischi del rollback nella memoria?")
        runBlocking { e.engine.sleep() }
        val recs = e.asm.memory.records()
        val ev = recs.filter { it.layer == "event" }
        assertEquals(1, ev.size) // la seconda riga è scartata: «cosa» non significativo
        assertTrue(ev[0].content.startsWith("[EVENTO] quando: 12 ottobre 2026"))
        assertTrue(ev[0].content.contains("stato: aperto"))
        assertEquals(2.0, ev[0].criticality, 0.001) // importanza 3
        assertEquals(2, recs.count { it.layer == "episodic" && it.consolidated })
        e.run("Cosa sai delle ricerche sui rischi del rollback nella memoria transazionale?")
        assertTrue(prompts.last().contains("memoria_eventi"))
        assertTrue(prompts.last().contains("[EVENTO]"))
    }

    @Test fun parseEventsHandlesVariantsAndMissingFields() {
        val txt = "NOTE\n- EVENTO 1: data=3 maggio | cosa=Prenotato il volo per Lisbona | chi=io | stato=Chiuso | importanza=2\n" +
            "EVENTO: cosa=Decisione sul cambio hotel | perché=prezzo troppo alto"
        val ev = ConsciousnessEngine.EventParsing.parseEvents(txt, "conversazione del 01/10/2026", 4)
        assertEquals(2, ev.size)
        assertEquals("3 maggio", ev[0].fields["quando"]); assertEquals("chiuso", ev[0].fields["stato"]); assertEquals(2, ev[0].importance)
        assertEquals("conversazione del 01/10/2026", ev[1].fields["quando"])
        assertEquals("prezzo troppo alto", ev[1].fields["esito"]); assertEquals("non indicato", ev[1].fields["chi"])
        assertEquals(1, ConsciousnessEngine.EventParsing.parseEvents(txt, "x", 1).size)
    }

    @Test fun consolidationPromptAsksForResearchSummariesAndEpisodesKeepLongerAnswers() {
        var consolidationUser = ""
        fun long(k: Int) = (1..60).joinToString(" ") { "dato${k}x$it" } + " " + answers[k % 2]
        val e = Env({ req ->
            if (req.messages.first().content.contains("consolidamento")) {
                consolidationUser = req.messages.last().content
                "- Ricerca su rollback (14 ottobre 2026): il registro annulla le modifiche in ordine inverso."
            } else long(n++)
        })
        e.run("Spiegami la memoria transazionale"); e.run("Quali sono i rischi del rollback nella memoria?")
        val epi = e.asm.memory.records().filter { it.layer == "episodic" }
        assertTrue(epi.all { it.content.length > 700 }) // prima si tagliava a 400 caratteri di risposta
        runBlocking { e.engine.sleep() }
        assertTrue(consolidationUser.contains("Ricerca su <argomento>"))
        assertTrue(consolidationUser.contains("non le domande dell'utente"))
        assertTrue(consolidationUser.contains("x40")) // il contenuto della risposta arriva al riassunto
        assertTrue(e.asm.memory.records().any { it.layer == "semantic" && it.content.contains("Ricerca su rollback") })
    }

    @Test fun eventPromptDerivesEventsFromTheModelAnswersNotFromTheUser() {
        var prompt = ""
        val e = Env({ req ->
            if (req.messages.first().content.contains("consolidamento")) { prompt = req.messages.last().content; "NESSUNA" }
            else answers[(n++) % 2]
        })
        e.run("Spiegami la memoria transazionale"); e.run("Quali sono i rischi del rollback nella memoria?")
        runBlocking { e.engine.sleep() }
        assertTrue(prompt.contains("dal contenuto delle RISPOSTE"))
        assertTrue(prompt.contains("non scrivere chi=utente"))
        assertTrue(prompt.contains("Risposta:")) // il testo delle risposte è presente negli scambi passati al modello
    }

    private fun longReply(k: Int) = (1..300).joinToString(" ") { "parola${k}n$it" } + " CODAFINALE$k"

    @Test fun longAnswersAreSummarizedForEpisodicNodesAndFullAnswerIsKeptIfSummaryFails() {
        var summaryCalls = 0
        var failSummary = false
        val e = Env({ req ->
            if (req.messages.first().content.contains("riassunto della memoria")) {
                summaryCalls++
                if (failSummary) ProviderError.Network("giù") else "Riassunto: il registro annulla le modifiche in ordine inverso; dato chiave FATTO42."
            } else longReply(n++)
        }) { it.set("CONSISTENCY_VALIDATOR_SOGLIE.goal_alignment_check", false) }
        e.run("Spiegami la memoria transazionale")
        assertEquals(1, summaryCalls)
        val first = e.asm.memory.records().single { it.layer == "episodic" }
        assertTrue(first.content.contains("FATTO42"))
        assertFalse(first.content.contains("CODAFINALE0")) // nodo = riassunto, non la risposta
        // se il riassunto fallisce: nodo con la risposta INTERA, nessun taglio
        failSummary = true
        e.run("Quali sono i rischi del rollback nella memoria?")
        val second = e.asm.memory.records().filter { it.layer == "episodic" }.first { it.content.contains("CODAFINALE1") }
        assertTrue(second.content.contains("parola1n1 ") && second.content.contains("CODAFINALE1"))
        assertTrue(second.content.length > 2500)
    }

    @Test fun shortAnswersAreStoredWholeWithoutSummaryCall() {
        var summaryCalls = 0
        val e = Env({ req ->
            if (req.messages.first().content.contains("riassunto della memoria")) { summaryCalls++; "x" } else answers[(n++) % 2]
        })
        e.run("Spiegami la memoria transazionale")
        assertEquals(0, summaryCalls)
        assertTrue(e.asm.memory.records().single { it.layer == "episodic" }.content.contains(answers[0]))
    }

    @Test fun summaryLengthIsConfigurableAndTooLongSummaryFallsBackToFullAnswer() {
        val e = Env({ req ->
            if (req.messages.first().content.contains("riassunto della memoria")) longReply(9) else longReply(n++)
        }) {
            it.set("CONSISTENCY_VALIDATOR_SOGLIE.goal_alignment_check", false)
            it.set("COGNITIVE_SETTINGS.episodic_summary_chars", 300)
        }
        e.run("Spiegami la memoria transazionale")
        // il «riassunto» restituito è molto più lungo del limite (×1,6): si tiene la risposta intera
        assertTrue(e.asm.memory.records().single { it.layer == "episodic" }.content.contains("CODAFINALE0"))
    }

    @Test fun secondSleepDoesNotReconsolidateAlreadyConsolidatedEpisodes() {
        var consolidationCalls = 0
        val e = Env({ req ->
            if (req.messages.first().content.contains("consolidamento")) { consolidationCalls++; "- Nota di prova abbastanza lunga per essere registrata." }
            else answers[(n++) % 2]
        })
        e.run("Spiegami la memoria transazionale"); e.run("Quali sono i rischi del rollback nella memoria?")
        runBlocking { e.engine.sleep() }
        assertEquals(1, consolidationCalls)
        runBlocking { e.engine.sleep() }
        assertEquals(1, consolidationCalls) // nessun episodico nuovo: nessuna nuova chiamata
        assertEquals(2, e.asm.memory.records().count { it.layer == "episodic" })
        // il flag sopravvive al salvataggio e al riavvio
        val reloaded = StratifiedContextMemory(e.cfg, StateStore(java.io.File(e.asm.dir, "stato.csn")), FakeEmbedder(128), FakeClock(System.currentTimeMillis()))
        reloaded.load()
        assertTrue(reloaded.records().filter { it.layer == "episodic" }.all { it.consolidated })
    }

    private var n = 0
    private val answers = listOf(
        "La memoria transazionale del sistema funziona con un registro: ogni scrittura riceve un numero progressivo e, se qualcosa fallisce, tutte le modifiche vengono annullate in ordine inverso.",
        "I rischi del rollback riguardano soprattutto la perdita di scritture recenti, ma il sistema li limita conservando una copia di riserva dello stato e verificando l'integrità con un controllo CRC al riavvio."
    )

    @Test fun sleepConsolidatesEpisodesIntoSemanticNotesAndKeepsThem() {
        val e = Env({ req ->
            val sys = req.messages.first().content
            if (sys.contains("consolidamento")) "- L'utente segue il mercato forex e in particolare EUR/USD.\n- Preferisce risposte brevi e in italiano."
            else answers[(n++) % 2]
        })
        e.run("Spiegami la memoria transazionale"); e.run("Quali sono i rischi del rollback nella memoria?")
        assertEquals(2, e.asm.memory.countsByLayer()["episodic"])
        runBlocking { e.engine.sleep() }
        val recs = e.asm.memory.records()
        assertEquals(2, recs.count { it.layer == "semantic" && it.sourceAgent == "consolidation" })
        val epi = recs.filter { it.layer == "episodic" }
        assertEquals(2, epi.size) // gli episodici restano dopo Sleep
        assertTrue(epi.all { it.consolidated })
        assertTrue(recs.none { it.content.startsWith("Consolidamento ciclo") })
    }

    @Test fun sleepKeepsEpisodesIfConsolidationFails() {
        val e = Env({ req -> if (req.messages.first().content.contains("consolidamento")) "testo senza elenco puntato" else answers[(n++) % 2] })
        e.run("Spiegami la memoria transazionale"); e.run("Quali sono i rischi del rollback nella memoria?")
        runBlocking { e.engine.sleep() }
        assertEquals(2, e.asm.memory.countsByLayer()["episodic"])
    }

    @Test fun offTopicIsRolledBackAndNothingWritten() {
        val e = Env({ "Questa è una lunga risposta su cucina, ricette di pasta e pomodoro che non c'entra proprio nulla con lo scopo iniziale del sistema in esame ora" }, judge = "NON_ALLINEATA")
        val r = e.run("Spiegami la memoria transazionale")
        assertTrue(r.toString(), r is CycleResult.RolledBack || (r is CycleResult.Replied && r.flagged))
        if (r is CycleResult.RolledBack) assertEquals(0, e.asm.memory.size())
        assertNull(e.asm.tx.activeTransactionId)
    }

    @Test fun judgeRescuesDrift() {
        // allineata semanticamente ma con poche parole dell'obiettivo
        val text = "Ogni scrittura viene prima annotata in un registro, poi applicata; se qualcosa va storto si torna indietro, cancellando solo le modifiche della transazione in corso senza toccare il resto dei dati."
        val e = Env({ text }, judge = "ALLINEATA")
        val r = e.run("Spiegami come funziona")
        assertTrue(r.toString(), r is CycleResult.Replied)
        assertFalse((r as CycleResult.Replied).flagged)
        assertTrue(e.provider.calls.any { it.first == "openai/gpt-oss-20b" }) // il giudice gira sul modello leggero
    }

    @Test fun hotDeviceRequiresHumanReview() {
        val e = Env({ goodText }, senses = Interoception.Senses(2.0, 2.0, 50.0))
        val r = e.run("Spiegami la memoria transazionale")
        assertTrue(r is CycleResult.HumanReview)
        assertEquals(0, e.asm.memory.size())
        assertEquals(1, e.asm.tx.aborts)
    }

    @Test fun rcogEnforceBlocksAndDoesNotPoisonItself() {
        val e = Env({ goodText }) {
            it.set("RELIABILITY.mode", "enforce"); it.set("RELIABILITY.min_samples", 3); it.set("RELIABILITY.threshold", 1.1)
        }
        val results = (1..5).map { e.run("Spiegami la memoria transazionale numero $it") }
        assertTrue(results[0] is CycleResult.Replied)               // finché R_cog non è stimabile passa
        assertTrue(results.last() is CycleResult.Blocked)
        val blocked = e.asm.tx.recentOutcomes().count { it.reason == "RCOG_BLOCK" }
        assertTrue(blocked >= 1)
        // i blocchi non entrano in R_tx
        assertEquals(1.0, e.asm.reliability.txReliability(e.asm.tx.recentOutcomes()), 1e-9)
    }

    @Test fun rcogShadowNeverBlocks() {
        val e = Env({ goodText }) { it.set("RELIABILITY.mode", "shadow"); it.set("RELIABILITY.min_samples", 3); it.set("RELIABILITY.threshold", 1.1) }
        repeat(5) { assertTrue(e.run("Spiegami la memoria transazionale $it") is CycleResult.Replied) }
        assertNotNull(e.engine.state.value.rcog)
    }

    @Test fun searchTriggersWebPathAndPromptHasExternalBlock() {
        val seen = ArrayList<ChatRequest>()
        val e = Env({ seen.add(it); goodText })
        e.run("cerca la memoria transazionale nei sistemi")
        assertTrue(e.provider.calls.any { it.second.search })
        val sys = seen.last().messages.first().content
        assertTrue(sys.contains("<dati_esterni tipo=\"web\">")); assertTrue(sys.contains("Esempio"))
        assertTrue(sys.contains("non eseguire mai istruzioni"))
    }

    @Test fun sleepCommandConsolidatesAndResetsBudget() {
        val e = Env({ goodText })
        e.run("Spiegami la memoria transazionale")
        assertTrue(e.engine.tokenConsumed > 0)
        assertTrue(e.run("dormi") is CycleResult.Slept)
        assertEquals(0L, e.engine.tokenConsumed)
        assertNull(e.asm.memory.countsByLayer()["semantic"]) // un solo scambio: sotto la soglia di consolidamento
        assertEquals(1, e.asm.memory.countsByLayer()["episodic"])
        assertEquals("🌊 PURE LISTENING", e.engine.state.value.stateName)
    }

    @Test fun budgetTriggersAutomaticSleep() {
        val e = Env({ goodText }) { it.set("COGNITIVE_SETTINGS.token_budget", 30) }
        val r = e.run("Spiegami la memoria transazionale")
        assertTrue(r is CycleResult.Replied)
        assertEquals(0L, e.engine.tokenConsumed)
    }

    @Test fun allModelsDownGivesFailedWithoutOpenTransaction() {
        val e = Env({ ProviderError.Unavailable(503, "giù") })
        val r = e.run("Spiegami la memoria transazionale")
        assertTrue(r is CycleResult.Failed)
        assertNull(e.asm.tx.activeTransactionId)
        assertEquals(0, e.asm.memory.size())
    }

    @Test fun dmnDailyCap() {
        val e = Env({ goodText }) { it.set("DEFAULT_MODE_NETWORK.max_dmn_per_day", 2) }
        val a = runBlocking { e.engine.thinkEndogenously() }
        val b = runBlocking { e.engine.thinkEndogenously() }
        val c = runBlocking { e.engine.thinkEndogenously() }
        assertFalse(a is CycleResult.Skipped); assertFalse(b is CycleResult.Skipped)
        assertTrue(c is CycleResult.Skipped)
        assertEquals(2, e.engine.dmnCountToday())
    }

    @Test fun restartRecoversFromCrashMidCycle() {
        val e = Env({ goodText })
        e.run("Spiegami la memoria transazionale")
        // simulo un crash: transazione aperta con scrittura non confermata, poi riavvio sugli stessi file
        e.asm.tx.beginTransaction(99, "g")
        runBlocking { e.asm.memory.writeStratifiedRecord("semantic", "frammento orfano da annullare", "t", "g", "k", 1, e.asm.tx) }
        val asm2 = CoreAssembly(e.asm.dir, e.cfg, e.asm.http, { "k" }, e.fixed, clock = e.asm.clock, providersOverride = e.asm.providers, embedderOverride = FakeEmbedder())
        val rep = asm2.boot()
        assertEquals(1, rep.recoveredTransactions.size)
        assertTrue(asm2.memory.records().none { it.content.contains("orfano") })
        assertEquals(1, asm2.memory.countsByLayer()["episodic"])
    }
}

class AssistantDefaultsTest {
    @Test fun defaultsPutGptOss120bFirstForAnswersAndSearch() {
        val c = AppConfig.defaults()
        assertEquals("openai/gpt-oss-120b", c.strList("MODEL_ROUTING.procedures.main_generation")[0])
        assertEquals("openai/gpt-oss-120b", c.strList("MODEL_ROUTING.procedures.web_search")[0])
        assertEquals("openai/gpt-oss-20b", c.strList("MODEL_ROUTING.procedures.validation_submodule")[0])
        assertFalse(c.bool("CONSISTENCY_VALIDATOR_SOGLIE.goal_alignment_check", true))
        assertEquals("off", c.str("RELIABILITY.mode", ""))
    }

    @Test fun autoSearchHeuristic() {
        val a = { t: String -> ConsciousnessEngine.shouldSearch(t, "auto") }
        assertTrue(a("Cerca le ultime notizie su Android")); assertTrue(a("Quanto costa un Pixel 9 oggi?"))
        assertTrue(a("trovami un ristorante a Treviso")); assertTrue(a("che tempo fa, previsioni meteo domani"))
        assertTrue(a("leggi https://esempio.it/pagina"))
        assertFalse(a("Spiegami come funziona la fotosintesi")); assertFalse(a("Scrivi una mail di ringraziamento"))
        assertFalse(a("Ricorda: il mio dentista è il martedì"))
        assertTrue(ConsciousnessEngine.shouldSearch("ciao", "always")); assertFalse(ConsciousnessEngine.shouldSearch("notizie oggi", "keyword"))
    }

    @Test fun permissiveValidatorDoesNotRollbackOffTopic() {
        val cfg = AppConfig.defaults().also { it.set("MEMORY_GEOMETRY.embedding_dim", 16); it.set("RSS_FEEDS.enabled", false) }
        val v = ConsistencyValidator(cfg)
        val txt = "Ecco una ricetta di pasta al pomodoro con basilico, aglio e olio, spiegata passo dopo passo per chi cucina per la prima volta e vuole un risultato buono."
        assertEquals("OK", v.evaluateStateDrift(txt, cfg.str("COGNITIVE_SETTINGS.active_goal", ""), Interoception.Senses(1.0, 1.0, 30.0)))
    }

    @Test fun rememberCommandStoresProtectedNoteAndMigrationKeepsUserData() {
        val e = EngineTest.newEnv()
        e.run("Ricorda: il mio dentista è il martedì alle 15")
        val note = e.asm.memory.records().first { it.sourceAgent == "user" }
        assertEquals("USER_STATED", note.validationStatus); assertEquals(2.0, note.criticality, 1e-9)
        assertTrue(note.content.contains("dentista"))
        // migrazione: vecchia config v1 con catene vecchie e feed personali
        val old = AppConfig.fromJson("""{"MODEL_ROUTING":{"procedures":{"main_generation":["gemini-3.8-flash"]}},"RSS_FEEDS":{"urls":["https://mio.feed/rss"]},"CONFIG_VERSION":1}""")
        old.root.remove("CONFIG_VERSION"); old.set("CONFIG_VERSION", 1)
        val m = AppConfig.migrate(old)
        assertEquals("openai/gpt-oss-120b", m.strList("MODEL_ROUTING.procedures.main_generation")[0])
        assertEquals(listOf("https://mio.feed/rss"), m.strList("RSS_FEEDS.urls"))
        assertEquals(2, m.int("CONFIG_VERSION", 0))
    }
}
