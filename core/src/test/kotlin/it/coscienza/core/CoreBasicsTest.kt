package it.coscienza.core

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import kotlin.math.abs

class CoreBasicsTest {
    @Test fun jsonRoundTrip() {
        val src = """{"a":1,"b":[1.5,"x\nè",true,null],"c":{"d":"é"}}"""
        val v = Json.parse(src)
        val back = Json.parse(Json.stringify(v))
        assertEquals(v, back)
        assertEquals(1L, (v.jMap()!!["a"]).jLong())
        assertNull(Json.parseOrNull("{rotto"))
    }

    @Test fun cleanSearchQueryMatchesPython() {
        assertEquals("notizie su Roma", Text.cleanSearchQuery("[INNESCO ENDOGENO] Cerca: notizie su Roma. Altro testo"))
        assertEquals("tempo reale", Text.cleanSearchQuery("cerca tempo reale!"))
        assertEquals(200, Text.cleanSearchQuery("x".repeat(500)).length)
    }

    @Test fun textHelpers() {
        assertEquals("ciao", Text.stripThink("<think>pensiero</think>ciao"))
        assertEquals(16, Text.stableHash("abc").length)
        assertEquals("14 ottobre 2026", Text.dateIt(LocalDateTime.of(2026, 10, 14, 1, 1)))
        assertTrue(Text.truncate("a".repeat(30), 10).endsWith("[…]"))
    }

    @Test fun licenseMatchesPythonVectors() {
        val raw = "123456748abc-uuid"
        assertEquals("9A4AE7BD8247748A", License.hwHash(raw))
        assertEquals("F58DDD95829DC78F", License.keyFor("9A4AE7BD8247748A", "20261231"))
        val f = File(tmpDir(), ".license.key")
        val now = LocalDateTime.of(2026, 10, 14, 12, 0)
        assertTrue(License.check(f, raw, "SBAGLIATA", now) is LicenseStatus.NeedsActivation)
        val ok = License.check(f, raw, "F58DDD95829DC78F", now)
        assertTrue(ok is LicenseStatus.Activated)
        assertEquals("F58DDD95829DC78F|20261231", f.readText())
        assertTrue(License.check(f, raw, "", now) is LicenseStatus.Activated)
        assertTrue(License.check(f, raw, "", LocalDateTime.of(2027, 2, 1, 0, 0)) is LicenseStatus.Expired)
        assertTrue(License.check(f, "altro hw", "", now) is LicenseStatus.Invalid)
        f.writeText("rotto")
        assertTrue(License.check(f, raw, "", now) is LicenseStatus.Invalid)
    }

    @Test fun configMergeAndPaths() {
        val c = AppConfig.fromJson("""{"COGNITIVE_SETTINGS":{"token_budget":123}}""")
        assertEquals(123, c.int("COGNITIVE_SETTINGS.token_budget", 0))
        assertEquals(0.92, c.dbl("MEMORY_GEOMETRY.deduplication_threshold", 0.0), 1e-12)
        c.set("X.Y.Z", 5)
        assertEquals(5, c.int("X.Y.Z", 0))
        assertEquals(c.toJson(), c.copy().toJson())
    }

    @Test fun eigenDecomposition() {
        val a = arrayOf(doubleArrayOf(2.0, 1.0, 0.0), doubleArrayOf(1.0, 3.0, 1.0), doubleArrayOf(0.0, 1.0, 4.0))
        val e = SymmetricEigen(a)
        // A v = λ v per ogni coppia, autovalori crescenti
        for (j in 0 until 3) {
            for (i in 0 until 3) {
                var s = 0.0
                for (k in 0 until 3) s += a[i][k] * e.v[k][j]
                assertEquals(e.eigenvalues[j] * e.v[i][j], s, 1e-9)
            }
        }
        assertTrue(e.eigenvalues[0] <= e.eigenvalues[1] && e.eigenvalues[1] <= e.eigenvalues[2])
        assertEquals(9.0, e.eigenvalues.sum(), 1e-9)
    }

    @Test fun resonanceBandKeepsNormAndProjects() {
        val emb = FakeEmbedder(8)
        val rows = kotlinx.coroutines.runBlocking {
            listOf("alfa beta", "beta gamma", "gamma delta", "delta eps", "eps zeta alfa", "zeta eta", "eta theta beta", "theta iota", "iota kappa", "kappa alfa")
                .map { emb.embed(it, EmbedTask.DOCUMENT)!! }
        }
        val b = ResonanceBand.compute(rows, 8, 0.5)
        assertNotNull(b)
        val q = DoubleArray(8) { if (it == 1) 1.0 else 0.0 }
        val qr = b!!.project(q)
        var dot = 0.0; var n2 = 0.0
        for (i in 0 until 8) { dot += qr[i] * (q[i] - qr[i]); n2 += qr[i] * qr[i] }
        assertEquals(0.0, dot, 1e-9) // proiezione ortogonale
        assertTrue(n2 <= 1.0 + 1e-9)
    }

    @Test fun validatorCodes() {
        val v = ConsistencyValidator(testConfig())
        val cold = Interoception.Senses(1.0, 1.0, 30.0)
        val goal = "Formalizzare modello matematico per prevenire il Memory Drift"
        assertEquals("OK", v.evaluateStateDrift("breve", goal, cold))
        val aligned = "Il modello matematico per formalizzare e prevenire il memory drift viene descritto qui con molte parole utili per superare la soglia minima di quindici parole totali"
        assertEquals("OK", v.evaluateStateDrift(aligned, goal, cold))
        val off = "Questa è una lunga risposta su cucina, ricette di pasta e pomodoro che non c'entra proprio nulla con lo scopo iniziale del sistema di memoria in esame ora"
        val code = v.evaluateStateDrift(off, goal, cold)
        assertTrue(code == "ROLLBACK_REQUIRED" || code == "DRIFT_DETECTED")
        assertEquals("HUMAN_REVIEW_REQUIRED", v.evaluateStateDrift(aligned, goal, Interoception.Senses(1.0, 1.0, 50.0)))
        assertEquals("HUMAN_REVIEW_REQUIRED", v.evaluateStateDrift(aligned + " incoerente inconsistente contraddizione mancanza dati", goal, cold))
        // "per contraddizione" non conta
        v.evaluateStateDrift(aligned + " per contraddizione", goal, cold)
        assertEquals(0, v.metrics.contradictionCount)
    }

    @Test fun suggestedQueries() {
        val t = "Testo.\n\n## 3. Query di approfondimento\n- `ricerca uno`\n- `ricerca due`\n\n## Fine\n- `non questa`"
        assertEquals(listOf("ricerca uno", "ricerca due"), ConsistencyValidator.extractSuggestedQueries(t))
    }

    @Test fun reliabilityMath() {
        val c = testConfig()
        c.set("RELIABILITY.mode", "enforce")
        val r = ReliabilityTracker(c)
        assertNull(r.compute(30.0, 43.0, emptyList()).value) // pochi campioni
        assertEquals(1.0, r.availability(30.0, 43.0), 1e-12)
        assertEquals(0.0, r.availability(43.0, 43.0), 1e-12)
        assertEquals(0.5, r.availability(40.5, 43.0), 1e-9)
        repeat(20) { r.addDriftSample(0.1 + 0.01 * (it % 2)) }
        val stable = r.compute(30.0, 43.0, listOf(TxOutcome(true, 0)))
        assertTrue(stable.value!! > 0.9)
        val r2 = ReliabilityTracker(c)
        val rnd = java.util.Random(3)
        repeat(30) { r2.addDriftSample(rnd.nextDouble()) }
        val noisy = r2.compute(30.0, 43.0, listOf(TxOutcome(true, 0)))
        assertTrue(noisy.value!! < 0.35)
        assertFalse(r2.allows(noisy))
        // ABORT per RCOG_BLOCK ignorati
        val onlyBlocks = List(10) { TxOutcome(false, 0, "RCOG_BLOCK") }
        assertEquals(1.0, r.txReliability(onlyBlocks), 1e-12)
        assertTrue(r.txReliability(List(10) { TxOutcome(false, 3000, "X") }) < 0.01)
    }

    @Test fun prunerStatistics() {
        val c = testConfig()
        c.set("LOSSY_PRUNING.sigma", 0.0)
        c.set("LOSSY_PRUNING.jump_rate_per_day", 0.0)
        val p = StochasticPruner(c, java.util.Random(1))
        // senza rumore: X' = X exp(-(α)Δ)
        assertEquals(Math.exp(-0.05 * 10), p.evolve(1.0, 10.0), 1e-9)
        // con salti e compensatore: media ≈ X e^{-αt}
        val c2 = testConfig()
        c2.set("LOSSY_PRUNING.sigma", 0.2); c2.set("LOSSY_PRUNING.jump_rate_per_day", 0.3); c2.set("LOSSY_PRUNING.jump_eta", 0.4)
        val p2 = StochasticPruner(c2, java.util.Random(7))
        val n = 40000
        var s = 0.0
        repeat(n) { s += p2.evolve(1.0, 5.0) }
        assertEquals(Math.exp(-0.05 * 5), s / n, 0.01)
        // Poisson
        var m = 0.0
        repeat(n) { m += p2.poisson(2.0) }
        assertEquals(2.0, m / n, 0.05)
    }

    @Test fun limiterWindows() {
        val clk = FakeClock()
        val l = ModelLimiter(clk)
        l.configure("m", RateLimits(rpm = 2, rpd = 3, tpm = 1000, tpd = 0))
        assertEquals(0L, l.waitMs("m", 100))
        l.record("m", 100); l.record("m", 100)
        assertEquals(60_000L, l.waitMs("m", 100))
        clk.advance(60_001)
        assertEquals(0L, l.waitMs("m", 100))
        assertEquals(ModelLimiter.INFINITE, l.waitMs("m", 5000)) // più grande della finestra
        l.record("m", 100)
        assertEquals(ModelLimiter.INFINITE.let { it }, l.waitMs("m", 5000))
        clk.advance(61_000)
        // rpd 3 raggiunto: occorre attendere quasi un giorno
        assertTrue(l.waitMs("m", 10) > 3_600_000L)
        l.noteRateLimited("zz", 5000)
        val l2 = ModelLimiter(clk); l2.configure("q", RateLimits(10, 0, 0, 0)); l2.noteRateLimited("q", 7000)
        assertEquals(7000L, l2.waitMs("q", 1))
        val l3 = ModelLimiter(clk); l3.configure("m", RateLimits(2, 3, 1000, 0)); l3.importState(l.exportState())
        assertTrue(l3.waitMs("m", 10) > 3_600_000L)
    }
}
