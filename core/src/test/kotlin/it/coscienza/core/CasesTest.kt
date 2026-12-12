package it.coscienza.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Random

class CasesTest {
    private fun book(dir: File = tmpDir(), clock: FakeClock = FakeClock(1_000_000L)) =
        CaseBook(CaseStore(File(dir, "casi.json")), clock).also { it.load() }

    @Test fun lifecycleAndPersistence() {
        val dir = tmpDir()
        val clock = FakeClock(1_000_000L)
        val b = book(dir, clock)
        val c = b.open("app", "Blocco al salvataggio", "L'app si blocca salvando", "concorrenza", listOf("src/SaveManager.kt"),
            "java.lang.IllegalStateException: lock held\n  at SaveManager.write(SaveManager.kt:118)")
        b.startAnalysis(c.id, Strategies.DECOMPOSE)
        val h = b.addHypothesis(c.id, "scritture parallele sullo stesso file")
        b.addEvidence(c.id, h.id, "due thread chiamano write()", supports = true)
        b.resolveHypothesis(c.id, h.id, confirmed = true)
        b.close(c.id, Verification.TESTS, success = true, outcome = "aggiunto lock per file", tokens = 1200, durationMs = 5000)

        val reloaded = book(dir, clock)
        val r = reloaded.get(c.id)!!
        assertEquals(CaseState.CLOSED, r.state)
        assertEquals("confermata", r.hypotheses.single().status)
        assertEquals(listOf("due thread chiamano write()"), r.hypotheses.single().evidenceFor)
        val s = reloaded.selfModel.stats("concorrenza", Strategies.DECOMPOSE)
        assertEquals(2.0, s.alpha, 0.0); assertEquals(1.0, s.beta, 0.0); assertEquals(1200L, s.tokensTotal)
        assertTrue(r.searchText().contains("scritture parallele"))
    }

    @Test fun unverifiedCloseDoesNotChangeReliability() {
        val b = book()
        val c = b.open("app", "t", "d", "logica")
        b.startAnalysis(c.id, Strategies.DIRECT)
        b.close(c.id, Verification.NONE, success = true, outcome = "sembra a posto")
        assertEquals(CaseState.CLOSED_UNVERIFIED, b.get(c.id)!!.state)
        val s = b.selfModel.stats("logica", Strategies.DIRECT)
        assertEquals(1.0, s.alpha, 0.0); assertEquals(1.0, s.beta, 0.0)
        assertEquals(1, s.unverified); assertEquals(1, s.attempts)
        // riaprire un caso non verificato non è una ricaduta
        assertFalse(b.reopen(c.id, "di nuovo"))
    }

    @Test fun relapseTurnsSuccessIntoFailureOnlyInsideWindow() {
        val clock = FakeClock(0L)
        val b = book(clock = clock)
        val c = b.open("app", "t", "d", "dipendenze", errorText = "ClassNotFoundException: org.foo.Bar")
        b.startAnalysis(c.id, Strategies.RESEARCH)
        b.close(c.id, Verification.RUN, success = true, outcome = "aggiunta dipendenza")
        assertEquals(c.id, b.relapseCandidate("app", "ClassNotFoundException: org.foo.Bar")?.id)
        clock.advance(3L * 24 * 3600 * 1000)
        assertTrue(b.reopen(c.id, "l'errore è tornato"))
        val s = b.selfModel.stats("dipendenze", Strategies.RESEARCH)
        assertEquals(1.0, s.alpha, 0.0); assertEquals(2.0, s.beta, 0.0); assertEquals(1, s.relapses)

        val d = b.open("app", "t2", "d2", "dipendenze")
        b.startAnalysis(d.id, Strategies.RESEARCH)
        b.close(d.id, Verification.RUN, success = true, outcome = "ok")
        clock.advance(40L * 24 * 3600 * 1000)
        assertFalse("fuori finestra non è una ricaduta", b.reopen(d.id, "altro problema"))
        assertNull(b.relapseCandidate("app", "ClassNotFoundException: org.foo.Bar"))
    }

    @Test fun thompsonExploresWithoutDataAndExploitsWithData() {
        val m = SelfModel()
        val rnd = Random(42)
        val fresh = (1..400).map { m.chooseStrategy("prestazioni", rnd) }.groupingBy { it }.eachCount()
        assertEquals("senza dati prova tutte le strategie", Strategies.AUTOMATIC.toSet(), fresh.keys)
        repeat(9) { m.recordOutcome("prestazioni", Strategies.MULTI_HYPOTHESIS, Verification.TESTS, true) }
        m.recordOutcome("prestazioni", Strategies.MULTI_HYPOTHESIS, Verification.TESTS, false)
        repeat(9) { m.recordOutcome("prestazioni", Strategies.DIRECT, Verification.TESTS, false) }
        m.recordOutcome("prestazioni", Strategies.DIRECT, Verification.TESTS, true)
        val picks = (1..400).count { m.chooseStrategy("prestazioni", rnd) == Strategies.MULTI_HYPOTHESIS }
        assertTrue("sfrutta la strategia migliore: $picks/400", picks > 280)
        assertTrue(m.stats("prestazioni", Strategies.MULTI_HYPOTHESIS).uncertainty < m.stats("prestazioni", Strategies.DECOMPOSE).uncertainty)
        assertTrue(m.report().first().startsWith("prestazioni · ipotesi_multiple"))
    }

    @Test fun betaSamplerHasTheRightMean() {
        val rnd = Random(1)
        val mean = (1..20000).map { BetaSampler.sample(3.0, 7.0, rnd) }.average()
        assertEquals(0.3, mean, 0.01)
    }

    @Test fun askHumanWhenNothingWorks() {
        val m = SelfModel()
        assertFalse(m.shouldAskHuman("configurazione"))
        for (s in Strategies.AUTOMATIC) repeat(3) { m.recordOutcome("configurazione", s, Verification.USER, false) }
        assertTrue(m.shouldAskHuman("configurazione"))
        val b = book()
        val c = b.open("p", "t", "d", "logica")
        assertTrue(b.suggestStrategy(c.id, Random(3)) in Strategies.AUTOMATIC)
    }

    @Test fun errorSignatureIgnoresLinesPathsAndValues() {
        val a = ErrorSignature.normalize("java.lang.NullPointerException: value 'abc' at 0x7ffe12\n  at it.app.SaveManager.write(/home/simone/app/src/SaveManager.kt:118)")
        val b = ErrorSignature.normalize("java.lang.NullPointerException: value 'xyz' at 0x1a2b\n\n  at it.app.SaveManager.write(C:\\Users\\m\\app\\src\\SaveManager.kt:131)")
        assertNotNull(a); assertEquals(a, b)
        assertNotEquals(a, ErrorSignature.normalize("java.lang.IllegalStateException: lock held"))
        assertNull(ErrorSignature.normalize("   "))
    }

    @Test fun similarCasesUseSignatureConsensusAndAbstention() = runBlocking {
        val emb = FakeEmbedder(256)
        val b = book()
        val topics = listOf(
            "timeout di rete nel client http durante il download" to "prestazioni",
            "query sql lenta sulla tabella ordini senza indice" to "prestazioni",
            "variabile di configurazione mancante nel file yaml" to "configurazione",
            "dipendenza gradle in conflitto con la versione di kotlin" to "dipendenze",
            "calcolo dello sconto sbagliato con arrotondamento" to "logica",
            "pagina di login che non mostra l'errore di password" to "logica",
            "deadlock fra due thread sul pool di connessioni" to "concorrenza",
            "documento tecnico con sezioni in contraddizione" to "documento"
        )
        val cases = ArrayList<ProblemCase>()
        for ((t, ty) in topics) cases.add(b.open("app", t, t, ty))
        // un caso con la firma d'errore del nuovo problema, descritto con parole del tutto diverse (parafrasi)
        cases.add(b.open("app", "crash alla chiusura", "l'applicazione termina in modo anomalo quando si esce", "concorrenza",
            listOf("src/Exit.kt"), "java.lang.IllegalStateException: lock held\n at SaveManager.write(SaveManager.kt:118)"))
        val vectors = cases.map { emb.embed(it.searchText(), EmbedTask.DOCUMENT)!! }

        val q = ProblemCase("q", "app", "blocco salvando il file", "salvataggio bloccato", "concorrenza",
            errorSignature = ErrorSignature.normalize("java.lang.IllegalStateException: lock held\n at SaveManager.write(SaveManager.kt:131)"), openedAtMs = 0)
        val hits = CaseRecall.similar(q, emb.embed(q.searchText(), EmbedTask.QUERY)!!, cases, vectors)
        assertEquals("crash alla chiusura", hits.first().case.title)
        assertTrue(hits.first().reason.startsWith("firma d'errore"))

        // stesso testo di un caso esistente: lo ritrova il consenso
        val q2 = ProblemCase("q2", "app", "query sql lenta sulla tabella ordini", "query sql lenta sulla tabella ordini senza indice", "prestazioni", openedAtMs = 0)
        val hits2 = CaseRecall.similar(q2, emb.embed(q2.searchText(), EmbedTask.QUERY)!!, cases, vectors)
        assertEquals("query sql lenta sulla tabella ordini senza indice", hits2.first().case.title)

        // niente di collegato: astensione
        val q3 = ProblemCase("q3", "app", "colore del logo nel tema scuro", "il logo è invisibile su sfondo nero", "altro", openedAtMs = 0)
        assertTrue(CaseRecall.similar(q3, emb.embed(q3.searchText(), EmbedTask.QUERY)!!, cases, vectors).isEmpty())

        // altro progetto: conta solo la firma d'errore
        val q4 = q.copy(id = "q4", project = "altro")
        assertEquals(listOf("crash alla chiusura"), CaseRecall.similar(q4, emb.embed(q4.searchText(), EmbedTask.QUERY)!!, cases, vectors).map { it.case.title })
    }

    @Test fun manyCasesUseCalibratedConsensusWithAbstention() = runBlocking {
        val emb = FakeEmbedder(512)
        val b = book()
        val words = listOf("rete", "sql", "yaml", "gradle", "sconto", "login", "thread", "documento", "cache", "json", "socket", "pdf",
            "android", "swing", "ollama", "embedding", "drone", "meteo", "orto", "calcio", "musica", "flac", "godot", "licenza", "sleep")
        val cases = words.mapIndexed { i, w -> b.open("app", "problema $w numero$i", "dettagli su $w e componente$i", "logica") }
        val vectors = cases.map { emb.embed(it.searchText(), EmbedTask.DOCUMENT)!! }
        assertTrue(cases.size >= 17)
        val q = ProblemCase("q", "app", "problema ollama", "dettagli su ollama e componente14", "logica", openedAtMs = 0)
        val hits = CaseRecall.similar(q, emb.embed(q.searchText(), EmbedTask.QUERY)!!, cases, vectors)
        assertEquals("problema ollama numero14", hits.first().case.title)
        assertTrue(hits.first().reason.startsWith("consenso") || hits.first().reason.startsWith("semantico forte"))
        val none = ProblemCase("n", "app", "zzz qqq", "parole mai viste prima kkk", "logica", openedAtMs = 0)
        assertTrue(CaseRecall.similar(none, emb.embed(none.searchText(), EmbedTask.QUERY)!!, cases, vectors).isEmpty())
    }

    @Test fun zIsNotUsedWhenThresholdIsUnreachable() {
        // 9 candidati: z massimo √8 = 2,83 < 3,5. Senza il controllo si asterrebbe sempre.
        val scores = doubleArrayOf(0.95, 0.5, 0.52, 0.49, 0.51, 0.5, 0.48, 0.5, 0.47)
        val lab = Selection("zscore", 3.0, 3.5)
        assertTrue("regola del Lab: astensione certa", lab.select(scores, 4).second.abstained)
        val core = Selection("zscore", 3.0, 3.5, fallback = 0.9, zMaxFraction = 0.75)
        assertFalse(core.zAttainable(9)); assertTrue(core.zAttainable(23)); assertFalse(core.zAttainable(22))
        assertEquals(listOf(0), core.select(scores, 4).first)
    }
}
