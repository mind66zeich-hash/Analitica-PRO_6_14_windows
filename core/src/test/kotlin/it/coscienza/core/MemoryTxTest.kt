package it.coscienza.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MemoryTxTest {
    private class Rig(val dir: File = tmpDir(), val config: AppConfig = testConfig()) {
        val emb = FakeEmbedder(config.int("MEMORY_GEOMETRY.embedding_dim", 16))
        val clock = FakeClock(System.currentTimeMillis())
        val store = StateStore(File(dir, "s.csn"))
        val mem = StratifiedContextMemory(config, store, emb, clock)
        val log = EventLog(File(dir, "e.jsonl"))
        val tx = LsnTransactionManager(log, clock)
        init { mem.load() }
        fun write(layer: String, text: String, t: LsnTransactionManager? = tx) = runBlocking {
            mem.writeStratifiedRecord(layer, text, "t", "g", "k", 1, t)
        }
    }

    @Test fun writeDedupAndRetrieval() {
        val r = Rig()
        assertTrue(r.write("semantic", "gatto nero sul tetto") is WriteOutcome.Written)
        assertTrue(r.write("semantic", "gatto nero sul tetto") is WriteOutcome.Duplicate)
        // lo stesso testo in un altro layer non è duplicato
        assertTrue(r.write("episodic", "gatto nero sul tetto") is WriteOutcome.Written)
        r.write("semantic", "motore diesel e carburante")
        val rec = runBlocking { r.mem.queryContextualRetrieval("gatto sul tetto", "", "semantic") }
        assertTrue(rec.isNotEmpty())
        assertTrue(rec[0].content.startsWith("gatto"))
        assertEquals(3, r.mem.size())
    }

    @Test fun chainedRecallAddsNeighboursAndOrdersChronologically() {
        val cfg = testConfig(64).also {
            it.set("MEMORY_GEOMETRY.max_top_k_recalls", 1)
            it.set("MEMORY_GEOMETRY.recall_expand", 1)
            it.set("MEMORY_GEOMETRY.recall_expand_min_score", 0.5)
            it.set("MEMORY_GEOMETRY.recall_chronological", true)
        }
        fun rig(c: AppConfig) = Rig(config = c)
        val r = Rig(config = cfg)
        // evento raccontato in due momenti: il secondo è vicino al primo ma non alla domanda
        r.mem.let { } // (embedder di test a 16 dimensioni: si usa testo con parole condivise)
        val older = "viaggio a lisbona hotel prenotato volo ryanair giugno"
        val newer = "viaggio a lisbona hotel cambiato volo ryanair luglio"
        val other = "motore diesel carburante officina ricambi freni"
        r.write("episodic", older); Thread.sleep(5)
        r.write("episodic", other); Thread.sleep(5)
        r.write("episodic", newer)
        val rec = runBlocking { r.mem.queryContextualRetrieval("prenotato giugno hotel", "", "episodic") }
        val texts = rec.map { it.content }
        assertTrue(texts.contains(older))
        assertTrue("vicino aggiunto per catena: $texts", texts.contains(newer))
        assertFalse(texts.contains(other))
        assertTrue(rec.first { it.content == newer }.viaNeighbour)
        // ordine cronologico: il più vecchio per primo
        assertEquals(older, texts.first())
        // disattivando la catena resta solo il nodo più simile
        cfg.set("MEMORY_GEOMETRY.recall_expand", 0)
        assertEquals(1, runBlocking { r.mem.queryContextualRetrieval("prenotato giugno hotel", "", "episodic") }.size)
    }

    @Test fun eventsUseTheirOwnDedupThreshold() {
        val cfg = testConfig(64).also {
            it.set("MEMORY_GEOMETRY.deduplication_threshold", 0.5)
            it.set("MEMORY_GEOMETRY.event_deduplication_threshold", 0.999)
        }
        val r = Rig(config = cfg)
        val a = "[EVENTO] quando: 12 ottobre | chi: utente | cosa: ricerca su eurusd e bce | dove: forex | esito: non indicato | stato: aperto"
        val b = "[EVENTO] quando: 13 ottobre | chi: utente | cosa: ricerca su eurusd e fed | dove: forex | esito: non indicato | stato: aperto"
        assertTrue(r.write("event", a) is WriteOutcome.Written)
        assertTrue("evento diverso non scartato", r.write("event", b) is WriteOutcome.Written)
        assertTrue("copia identica scartata", r.write("event", a) is WriteOutcome.Duplicate)
        // sugli altri livelli vale la soglia generale (più bassa)
        assertTrue(r.write("semantic", a) is WriteOutcome.Written)
        assertTrue(r.write("semantic", b) is WriteOutcome.Duplicate)
    }

    @Test fun persistReloadAndCrcFallback() {
        val r = Rig()
        r.write("semantic", "uno due tre")
        r.write("semantic", "quattro cinque sei")
        r.mem.setMeta("k", 5)
        r.mem.persist()
        val f = File(r.dir, "s.csn")
        val m2 = StratifiedContextMemory(r.config, StateStore(f), r.emb, r.clock)
        assertEquals(2, m2.load().records)
        assertEquals(5, m2.getMeta("k").jInt())
        // corrompo il file principale: deve ripartire dal .bak (una scrittura indietro)
        r.write("semantic", "sette otto nove")
        val bytes = f.readBytes(); bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte(); f.writeBytes(bytes)
        val m3 = StratifiedContextMemory(r.config, StateStore(f), r.emb, r.clock)
        val rep = m3.load()
        assertEquals(2, rep.records)
        assertTrue(rep.source.contains("bak", ignoreCase = true) || rep.warnings.isNotEmpty())
    }

    @Test fun commitKeepsAbortUndoes() {
        val r = Rig()
        r.tx.beginTransaction(1, "g")
        r.write("semantic", "dato permanente")
        r.tx.commitTransaction()
        r.tx.beginTransaction(2, "g")
        r.write("semantic", "dato temporaneo")
        assertEquals(2, r.mem.size())
        val rep = r.tx.executeRecoveryLoop(r.mem)
        assertEquals(1, rep.undone)
        assertEquals(1, r.mem.size())
        assertEquals("dato permanente", r.mem.records()[0].content)
        assertNull(r.tx.activeTransactionId)
        assertEquals(1, r.tx.commits); assertEquals(1, r.tx.aborts)
    }

    @Test fun undoDeleteRestoresInPlace() {
        val r = Rig()
        r.write("semantic", "primo", null); r.write("semantic", "secondo diverso", null); r.write("semantic", "terzo ancora altro", null)
        val ids = r.mem.records().map { it.id }
        r.tx.beginTransaction(1, "g")
        val victim = r.mem.records()[1]
        r.tx.logModification("DELETE", victim.layer, victim.id, victim.content, 1, victim.toMap(), r.mem.vectorOf(victim.id))
        r.mem.removeByIds(setOf(victim.id))
        assertEquals(2, r.mem.size())
        r.tx.executeRecoveryLoop(r.mem)
        assertEquals(ids, r.mem.records().map { it.id })
    }

    @Test fun bootRecoversOrphanTransaction() {
        val r = Rig()
        r.tx.beginTransaction(1, "g")
        r.write("semantic", "scritto prima del crash")
        // crash: nessun commit. Nuovo avvio con gli stessi file
        val mem2 = StratifiedContextMemory(r.config, StateStore(File(r.dir, "s.csn")), r.emb, r.clock)
        mem2.load()
        assertEquals(1, mem2.size())
        val tx2 = LsnTransactionManager(EventLog(File(r.dir, "e.jsonl")), r.clock)
        assertEquals(1, tx2.recoverOrphans(mem2).size)
        assertEquals(0, mem2.size())
        assertTrue(tx2.recoverOrphans(mem2).isEmpty()) // idempotente
    }

    @Test fun hashChainDetectsTamper() {
        val r = Rig()
        r.tx.beginTransaction(1, "g"); r.write("semantic", "a b c"); r.tx.commitTransaction()
        assertTrue(r.log.verify().valid)
        val f = File(r.dir, "e.jsonl")
        f.writeText(f.readText().replaceFirst("a b c", "x y z"))
        val v = EventLog(f).verify()
        assertFalse(v.valid)
        assertNotNull(v.firstBadLine)
    }

    @Test fun truncatedLastLineDoesNotBreakAppend() {
        val r = Rig()
        r.tx.beginTransaction(1, "g"); r.tx.commitTransaction()
        val f = File(r.dir, "e.jsonl")
        f.appendText("{\"lsn\":99,\"tipo\":\"tronc")
        val log2 = EventLog(f)
        val tx2 = LsnTransactionManager(log2, r.clock)
        tx2.beginTransaction(2, "g"); tx2.commitTransaction()
        assertEquals(2, log2.readAll().count { it["type"].jStr() == "COMMIT_TRANSACTION" })
    }

    @Test fun pruningDryRunAndReal() {
        val r = Rig()
        r.config.set("LOSSY_PRUNING.alpha_per_day", 1.0)
        r.config.set("LOSSY_PRUNING.sigma", 0.0)
        r.config.set("LOSSY_PRUNING.jump_rate_per_day", 0.0)
        r.config.set("LOSSY_PRUNING.max_evictions_per_sleep", 2)
        for (i in 1..4) r.write("semantic", "nodo numero$i parola$i diversa$i", null)
        r.clock.advance(10L * 86_400_000) // 10 giorni: exp(-10) << x_min
        // i record sono stati creati con Instant.now(): usiamo createdMs vero → forziamo lastPrune nel passato lontano
        val pr = StochasticPruner(r.config, java.util.Random(1))
        // dry run (default): nulla viene tolto
        r.tx.beginTransaction(1, "g")
        val dry = PruningRunner.run(r.config, r.mem, r.tx, pr, r.clock)!!
        assertTrue(dry.dryRun)
        assertEquals(4, r.mem.size())
        r.config.set("LOSSY_PRUNING.dry_run", false)
        val real = PruningRunner.run(r.config, r.mem, r.tx, pr, r.clock)!!
        assertEquals(2, real.evicted) // tetto per sleep
        assertEquals(2, r.mem.size())
        // l'espulsione è annullabile
        r.tx.executeRecoveryLoop(r.mem)
        assertEquals(4, r.mem.size())
    }

    @Test fun importExportAndEmbedPending() {
        val r = Rig()
        r.write("semantic", "alfa beta gamma", null)
        val json = r.mem.exportPayloadJson()
        val r2 = Rig()
        assertEquals(1, r2.mem.importPayload(json))
        assertEquals(1, r2.mem.pendingEmbeddingCount())
        assertEquals(1, runBlocking { r2.mem.embedPending(10) })
        assertEquals(0, r2.mem.pendingEmbeddingCount())
        assertEquals(0, r2.mem.importPayload(json)) // già presente
    }

    @Test fun zSelectionInLayersOfDifferentSizes() {
        val cfg = testConfig(256).also { it.set("MEMORY_GEOMETRY.recall_expand", 0) }
        val r = Rig(config = cfg)
        val topics = listOf("gatto", "motore", "vulcano", "violino", "pomodoro", "satellite", "ghiacciaio", "biblioteca", "tram")
        for (t in topics) r.write("semantic", "appunto su $t con dettagli di $t")
        // 9 nodi: z non raggiungibile, vale la soglia storica e il nodo giusto arriva (prima della correzione: astensione certa)
        val few = runBlocking { r.mem.queryContextualRetrieval("vulcano", "", "semantic") }
        assertEquals("appunto su vulcano con dettagli di vulcano", few.firstOrNull()?.content)
        val more = (1..30).map { "nota$it argomento$it parola$it" }
        for (t in more) r.write("semantic", t)
        // 39 nodi: z attivo; il nodo giusto spicca, una domanda estranea non richiama nulla
        val hit = runBlocking { r.mem.queryContextualRetrieval("vulcano dettagli", "", "semantic") }
        assertEquals("appunto su vulcano con dettagli di vulcano", hit.first().content)
        // domanda estranea: parole che nell'embedder di prova (hash in 256 caselle) non toccano nessun ricordo
        val used = (topics.flatMap { listOf("appunto", "su", it, "con", "dettagli", "di") } + more.flatMap { it.split(" ") })
            .map { Math.floorMod(it.hashCode(), 256) }.toSet()
        val unrelated = (1..500).map { "estraneo$it" }.filter { Math.floorMod(it.hashCode(), 256) !in used }.take(3).joinToString(" ")
        assertTrue(runBlocking { r.mem.queryContextualRetrieval(unrelated, "", "semantic") }.isEmpty())
        // con la modalità storica la domanda estranea riceve comunque dei ricordi
        cfg.set("MEMORY_GEOMETRY.selection_mode", "absolute")
        cfg.set("MEMORY_GEOMETRY.retrieval_min_score", -1.0)
        assertTrue(runBlocking { r.mem.queryContextualRetrieval(unrelated, "", "semantic") }.isNotEmpty())
    }
}
