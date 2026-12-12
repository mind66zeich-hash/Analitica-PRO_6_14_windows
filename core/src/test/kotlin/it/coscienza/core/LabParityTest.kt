package it.coscienza.core

import org.junit.Assert.*
import org.junit.Test

/**
 * Parità con il LTM Lab Python: i valori attesi in lab_parity.json sono prodotti dal codice del Lab
 * (selection.select, spectral_fast.band_projector + perturb, lexical._tokens, composite.consensus_decision)
 * con lo script make_fixture.py. I vettori passano da double a float nel core: tolleranze di conseguenza.
 */
class LabParityTest {
    private val fixture: Map<String, Any?> by lazy {
        val text = javaClass.getResource("/lab_parity.json")!!.readText()
        Json.parse(text).jMap()!!
    }

    private fun doubles(v: Any?): DoubleArray = v.jList()!!.map { it.jDouble()!! }.toDoubleArray()
    private fun floats(v: Any?): FloatArray = v.jList()!!.map { it.jDouble()!!.toFloat() }.toFloatArray()

    @Test fun bandSizeAndScoresMatchLab() {
        for (b in fixture["bands"].jList()!!.map { it.jMap()!! }) {
            val d = b["d"].jInt()!!
            val solver = b["solver"].jStr()!!
            val rows = b["rows"].jList()!!.map { floats(it) }
            val band = ResonanceBand.compute(rows, d, 0.5, solver)!!
            assertEquals("banda ($solver, n=${rows.size})", b["band_size"].jInt()!!, band.size)
            assertEquals(b["rho"].jDouble()!!, band.rho, 1e-4 * maxOf(1.0, band.rho))
            if (solver == "dual") assertEquals("dual", band.solver)
            // stessa query perturbata del Lab: Q_ε = ((1+εα) q_r + (1+εβ) q_⊥)/‖·‖
            val q = doubles(b["query"])
            val qn = Math.sqrt(q.sumOf { it * it })
            val qq = DoubleArray(d) { q[it] / qn }
            val qr = band.project(qq)
            val raw = DoubleArray(d) { (1 + 0.3 * 2.0) * qr[it] + (1 + 0.3 * 0.2) * (qq[it] - qr[it]) }
            val rn = Math.sqrt(raw.sumOf { it * it })
            val expected = doubles(b["perturbed"])
            for (i in 0 until d) assertEquals(expected[i], raw[i] / rn, 1e-5)
            val scores = doubles(b["scores"])
            for ((i, row) in rows.withIndex()) {
                var dot = 0.0
                for (k in 0 until d) dot += row[k] * raw[k] / rn
                assertEquals(scores[i], dot / Vec.norm(row), 1e-5)
            }
        }
    }

    @Test fun dualAndEighGiveSameProjector() {
        val b = fixture["bands"].jList()!!.map { it.jMap()!! }.first { it["solver"] == "dual" }
        val d = b["d"].jInt()!!
        val rows = b["rows"].jList()!!.map { floats(it) }
        val dual = ResonanceBand.compute(rows, d, 0.5, "dual")!!
        val eigh = ResonanceBand.compute(rows, d, 0.5, "eigh")!!
        assertEquals(eigh.size, dual.size)
        val rnd = java.util.Random(7)
        repeat(5) {
            val q = DoubleArray(d) { rnd.nextGaussian() }
            val a = dual.project(q); val c = eigh.project(q)
            for (i in 0 until d) assertEquals(c[i], a[i], 1e-8)
        }
    }

    @Test fun selectionMatchesLab() {
        for (c in fixture["selection"].jList()!!.map { it.jMap()!! }) {
            val r = c["rule"].jMap()!!
            val rule = Selection(r["mode"].jStr()!!, r["value"].jDouble()!!, r["abstain_z"].jDouble(), r["abstain_abs"].jDouble(),
                r["floor"].jDouble(), r["min_candidates"].jInt()!!)
            val (chosen, info) = rule.select(doubles(c["scores"]), c["limit"].jInt()!!, c["ids"].jList()!!.map { it.jStr()!! })
            val exp = c["chosen"].jList()!!.map { it.jInt()!! }
            assertEquals("regola $r", exp, chosen)
            assertEquals(c["abstained"].jBool()!!, info.abstained)
            assertEquals(c["z_used"].jBool()!!, info.zUsed)
        }
    }

    @Test fun lexicalTokensMatchLab() {
        for (c in fixture["lexical"].jList()!!.map { it.jMap()!! }) {
            assertEquals(c["text"].jStr(), c["tokens"].jList()!!.map { it.jStr()!! }.toSet(), Lexical.tokens(c["text"].jStr()!!))
        }
    }

    @Test fun consensusMatchesLab() {
        for (c in fixture["consensus"].jList()!!.map { it.jMap()!! }) {
            val ids = c["ids"].jList()!!.map { it.jStr()!! }
            val contents = c["contents"].jList()!!.map { it.jStr()!! }
            val lex = Lexical.pool(c["query"].jStr()!!, contents, ids, c["pool"].jInt()!!)
            val expLex = c["lex"].jMap()!!.mapKeys { it.key.toInt() }.mapValues { it.value.jDouble()!! }
            assertEquals(expLex.keys, lex.keys)
            for ((k, v) in expLex) assertEquals(v, lex[k]!!, 1e-12)
            val p = Consensus.Params(c["pool"].jInt()!!, c["pool_z"].jDouble()!!, c["lex_min"].jDouble()!!, c["strong_z"].jDouble()!!, c["abstain_z"].jDouble())
            val dec = Consensus.decide(doubles(c["scores"]), ids, lex, p)
            assertEquals(c["chosen"].jList()!!.map { it.jInt()!! }, dec.chosen)
        }
    }

    @Test fun coreSelectionAbstainsWhenNothingStandsOut() {
        // 30 ricordi tutti ugualmente lontani dalla domanda: con la soglia storica ne passerebbero 4, con lo z nessuno
        val scores = DoubleArray(30) { 0.80 + (it % 7) * 0.002 }
        val zRule = Selection("zscore", 3.0, 3.5, fallback = 0.25)
        assertTrue(zRule.select(scores, 4).first.isEmpty())
        assertEquals(4, Selection("absolute", 0.25).select(scores, 4).first.size)
        // uno che spicca davvero passa
        scores[11] = 0.95
        assertEquals(listOf(11), zRule.select(scores, 4).first)
        // pochi candidati: z non stimabile, vale la soglia storica
        val few = doubleArrayOf(0.3, 0.2, 0.9)
        assertEquals(listOf(2, 0), zRule.select(few, 4).first)
    }
}
