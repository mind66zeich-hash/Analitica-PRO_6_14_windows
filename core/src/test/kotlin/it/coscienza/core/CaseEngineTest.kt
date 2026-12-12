package it.coscienza.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlinx.coroutines.launch

/** I casi dentro il ciclo del motore, con modelli finti. */
class CaseEngineTest {
    private class Rig(val dir: File = tmpDir(), val clock: FakeClock = FakeClock(1_000_000_000_000L), val reply: (String) -> String = { "Risposta." }) {
        val mainPrompts = ArrayList<String>()
        val cfg = testConfig(128).also {
            it.set("CONSISTENCY_VALIDATOR_SOGLIE.goal_alignment_check", false)
            it.set("INVESTIGATION_LOOP.auto_search", "keyword")
        }
        val provider = FakeProvider { _, req ->
            val sys = req.messages.first().content
            when {
                "giudice di coerenza" in sys -> "ALLINEATA"
                "validatore di reportistica" in sys -> "INFOS_OK"
                "modulo di ricerca web" in sys -> "- Fonte: Esempio (http://esempio.it) | Dettaglio: dato"
                "modulo di riassunto" in sys || "modulo di ricostruzione" in sys -> "NESSUNA"
                else -> { mainPrompts.add(sys); reply(req.messages.last().content) }
            }
        }
        val asm = CoreAssembly(
            dir, cfg, FakeHttp { _, _, _, _ -> HttpResponse(404, "", emptyMap()) }, { "k" }, FixedInteroception(Interoception.Senses(2.0, 2.0, 30.0)),
            clock = clock, providersOverride = mapOf("gemini" to provider, "groq" to provider), embedderOverride = FakeEmbedder(128), rng = java.util.Random(5)
        ).also { it.boot() }
        fun run(text: String, endogenous: Boolean = false) = runBlocking { asm.engine.processInteraction(text, endogenous) }
    }

    private val errorV1 = "java.lang.IllegalStateException: lock held\n  at it.app.SaveManager.write(SaveManager.kt:118)"
    private val errorV2 = "java.lang.IllegalStateException: lock held\n  at it.app.SaveManager.write(SaveManager.kt:140)"

    @Test fun analysisRequestOpensCaseAndFollowUpsContinueIt() {
        val r = Rig(reply = { "Probabile causa: due scritture contemporanee.\nIPOTESI: scritture parallele sullo stesso file\nIPOTESI: lock non rilasciato dopo un'eccezione" })
        val notices = ArrayList<String>()
        val job = kotlinx.coroutines.GlobalScope.launchCollect(r.asm.engine) { if (it is EngineEvent.Notice) notices.add(it.text) }

        val res = r.run("analizza: l'app si blocca quando salvo il file src/SaveManager.kt\n$errorV1")
        assertTrue(res.toString(), res is CycleResult.Replied)
        val c = r.asm.caseBook.all().single()
        assertEquals("concorrenza", c.type)
        assertEquals(CaseState.ANALYZING, c.state)
        assertTrue(c.strategy in Strategies.AUTOMATIC)
        assertTrue("SaveManager.kt" in c.files.joinToString())
        assertNotNull(c.errorSignature)
        assertTrue(r.mainPrompts.last().contains("CASO ${c.id}"))
        assertTrue(r.mainPrompts.last().contains("Metodo per questo caso"))
        // ipotesi lette dalla risposta, costo e ricordo collegati
        val after = r.asm.caseBook.get(c.id)!!
        assertEquals(listOf("scritture parallele sullo stesso file", "lock non rilasciato dopo un'eccezione"), after.hypotheses.map { it.text })
        assertTrue(after.tokens > 0)
        assertEquals(1, after.memoryIds.size)
        assertTrue(r.asm.memory.records().first { it.id == after.memoryIds[0] }.content.startsWith("[${c.id}]"))
        assertEquals(c.id, r.asm.memory.getMeta("active_case"))

        // il messaggio successivo continua il caso (nessun caso nuovo) e porta le ipotesi nel prompt
        r.run("ho controllato: in effetti ci sono due thread che salvano")
        assertEquals(1, r.asm.caseBook.all().size)
        assertTrue(r.mainPrompts.last().contains("[aperta] scritture parallele sullo stesso file"))
        job.cancel()
        assertTrue(notices.any { it.startsWith("Aperto ${c.id}") })
    }

    @Test fun commandsCloseVerifyAndRelapse() {
        val dir = tmpDir()
        val clock = FakeClock(1_000_000_000_000L)
        val r = Rig(dir, clock)
        r.run("analizza: blocco al salvataggio\n$errorV1")
        val id = r.asm.caseBook.all().single().id
        val strategy = r.asm.caseBook.get(id)!!.strategy!!
        val calls = r.mainPrompts.size

        val closed = r.run("risolto test, aggiunto un lock per file")
        assertTrue(closed is CycleResult.Replied && closed.validation == "CASE_COMMAND")
        assertEquals("i comandi non chiamano il modello", calls, r.mainPrompts.size)
        val c = r.asm.caseBook.get(id)!!
        assertEquals(CaseState.CLOSED, c.state); assertEquals(Verification.TESTS, c.verification)
        assertTrue(c.outcome.contains("aggiunto un lock per file"))
        assertEquals(2.0, r.asm.caseBook.selfModel.stats("concorrenza", strategy).alpha, 0.0)
        assertNull(r.asm.memory.getMeta("active_case"))
        assertTrue((r.run("non risolto") as CycleResult.Replied).text.startsWith("Nessun caso aperto"))

        // stesso errore (riga diversa) dopo 3 giorni, senza prefisso: ricaduta, si riapre lo stesso caso
        clock.advance(3L * 24 * 3600 * 1000)
        r.run("di nuovo si blocca salvando:\n$errorV2")
        assertEquals(1, r.asm.caseBook.all().size)
        val re = r.asm.caseBook.get(id)!!
        assertEquals(CaseState.REOPENED, re.state)
        assertTrue(r.mainPrompts.last().contains("RICADUTA"))
        val s = r.asm.caseBook.selfModel.stats("concorrenza", strategy)
        assertEquals(1, s.relapses); assertEquals(1.0, s.alpha, 0.0); assertEquals(2.0, s.beta, 0.0)

        // elenco e persistenza: un nuovo avvio ritrova casi e caso attivo
        assertTrue((r.run("casi") as CycleResult.Replied).text.contains(id))
        val r2 = Rig(dir, clock)
        assertEquals(id, r2.asm.caseFlow.activeCaseId)
        assertEquals(CaseState.REOPENED, r2.asm.caseBook.get(id)!!.state)
        r2.run("chiudi caso")
        assertEquals(CaseState.CLOSED_UNVERIFIED, r2.asm.caseBook.get(id)!!.state)
        assertTrue((r2.run("riapri caso $id") as CycleResult.Replied).text.contains("riaperto"))
    }

    @Test fun ordinaryMessagesAndEndogenousThoughtsDoNotOpenCases() {
        val r = Rig()
        r.run("Che tempo farà domani a Treviso?")
        r.run("[INNESCO ENDOGENO] l'app non funziona", endogenous = true)
        assertTrue(r.asm.caseBook.all().isEmpty())
        r.cfg.set("CASES.auto_detect", false)
        r.run("il programma non funziona")
        assertTrue(r.asm.caseBook.all().isEmpty())
        r.run("problema: il programma non funziona")
        assertEquals(1, r.asm.caseBook.all().size)
        r.cfg.set("CASES.enabled", false)
        r.run("nuovo caso: un altro problema")
        assertEquals(1, r.asm.caseBook.all().size)
    }

    @Test fun closedSimilarCaseAppearsInTheNewCasePrompt() {
        val r = Rig()
        r.run("analizza: il download del file json va in timeout sulla rete aziendale")
        r.run("risolto esecuzione: aumentato il timeout del client http")
        assertEquals(Verification.RUN, r.asm.caseBook.all().single().verification)
        r.run("nuovo caso: il download del file json va in timeout sulla rete di casa")
        assertEquals(2, r.asm.caseBook.all().size)
        val prompt = r.mainPrompts.last()
        assertTrue(prompt, prompt.contains("Casi passati simili"))
        assertTrue(prompt.contains("aumentato il timeout del client http"))
    }

    @Test fun classificationRulesAndCommands() {
        val r = Rig()
        val f = r.asm.caseFlow
        assertEquals("dipendenze", f.classify("ModuleNotFoundError: No module named 'numpy'").type)
        assertEquals("prestazioni", f.classify("la pagina è lentissima, timeout dopo 30 secondi").type)
        assertEquals("configurazione", f.classify("permission denied leggendo config.yaml").type)
        assertEquals("logica", f.classify("TypeError: undefined is not a function").type)
        assertEquals(Verification.TESTS, (f.parseCommand("risolto: i test passano") as CaseFlow.Command.Resolve).verification)
        assertEquals(Verification.RUN, (f.parseCommand("Risolto, ora funziona") as CaseFlow.Command.Resolve).verification)
        assertEquals(Verification.USER, (f.parseCommand("risolto") as CaseFlow.Command.Resolve).verification)
        assertFalse((f.parseCommand("non risolto, stesso errore") as CaseFlow.Command.Resolve).success)
        assertNull(f.parseCommand("ho risolto il problema del meteo ieri"))
        assertTrue(f.parseCommand("casi") is CaseFlow.Command.ListAll)
        val research = ProblemCase("x", "p", "t", "d", "dipendenze", strategy = Strategies.RESEARCH, openedAtMs = 0)
        assertTrue(CaseFlow.Context(research, true, null, emptyList(), "").wantsSearch)
        assertFalse(CaseFlow.Context(research, false, null, emptyList(), "").wantsSearch)
    }
}

/** Raccoglie gli eventi del motore in background (per i test). */
@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
fun kotlinx.coroutines.GlobalScope.launchCollect(engine: ConsciousnessEngine, block: (EngineEvent) -> Unit) =
    kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { engine.events.collect { block(it) } }
