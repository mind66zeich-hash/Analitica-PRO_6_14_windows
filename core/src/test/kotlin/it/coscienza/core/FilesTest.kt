package it.coscienza.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Allegati, progetto, modifiche con anteprima, copia di sicurezza e annulla. */
class FilesTest {
    private fun projectDir(): File = tmpDir().also { d ->
        File(d, "src").mkdirs()
        File(d, "src/App.kt").writeText("fun main() {\n    val x = 1\n    println(x)\n}\n")
        File(d, "src/Util.kt").writeText("object Util {\n    fun twice(n: Int) = n * 2\n}\n")
        File(d, "README.md").writeText("# Demo\nlock held quando salvo\n")
        File(d, "build/out").mkdirs(); File(d, "build/out/Gen.kt").writeText("generato")
        File(d, ".git").mkdirs(); File(d, ".git/config").writeText("x")
        File(d, "logo.png").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0, 0, 1))
    }

    private fun flow(dir: File = tmpDir(), cfg: AppConfig = testConfig(16)) = FileFlow(cfg, dir)

    // ─── lettura ───

    @Test fun readsTextBinaryAndDocx() {
        val d = tmpDir()
        val t = File(d, "a.py").also { it.writeText("print('ciao')\r\n") }
        assertEquals("print('ciao')\n", FileReading.read(t, 1000).text)
        val bin = File(d, "x.dat").also { it.writeBytes(byteArrayOf(1, 0, 2, 3)) }
        assertTrue("binario" in FileReading.read(bin, 1000).note)
        val latin = File(d, "l.txt").also { it.writeBytes(byteArrayOf('c'.code.toByte(), 0xE0.toByte())) }
        assertEquals("cà", FileReading.read(latin, 1000).text)
        val long = File(d, "long.txt").also { it.writeText("x".repeat(5000)) }
        assertTrue(FileReading.read(long, 1000).truncated)
        val docx = File(d, "doc.docx")
        ZipOutputStream(docx.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("word/document.xml"))
            z.write("<w:document><w:body><w:p><w:r><w:t>Primo &amp; paragrafo</w:t></w:r></w:p><w:p><w:r><w:t>Secondo</w:t></w:r></w:p></w:body></w:document>".toByteArray())
            z.closeEntry()
        }
        assertEquals("Primo & paragrafo\nSecondo", FileReading.read(docx, 1000).text)
        val block = FileReading.block(listOf(FileReading.read(t, 1000)))
        assertTrue(block.contains("### File: a.py (2 righe)") && block.contains("```python"))
    }

    // ─── progetto ───

    @Test fun projectIndexesSafelyAndReadsAndSearches() {
        val d = projectDir()
        val p = Project(d)
        assertEquals(listOf("src/App.kt", "src/Util.kt", "README.md"), p.files.map { it.rel })
        assertNull("niente uscite dalla cartella", p.resolve("../fuori.txt"))
        assertNull(p.resolve("/etc/passwd"))
        assertNotNull(p.resolve("./src/App.kt"))
        val r = p.read("src/App.kt", 2, 3)
        assertTrue(r, r.contains("2|     val x = 1") && r.contains("3|     println(x)") && !r.contains("fun main"))
        assertTrue(p.read("App.kt").contains("Forse intendevi: src/App.kt"))
        val s = p.search("LOCK HELD")
        assertTrue(s, s.contains("README.md:2:"))
        assertTrue(p.search("/twice\\(\\w+/").contains("src/Util.kt:2:"))
        assertTrue(p.tree().contains("src/App.kt"))
    }

    // ─── parser e sostituzioni ───

    @Test fun parsesEditBlocksAndNewFiles() {
        val out = """
            Ecco la correzione.
            **MODIFICA: `src/App.kt`**
            ```kotlin
            <<<<<<< CERCA
                val x = 1
            =======
                val x = 2
            >>>>>>> FINE
            ```
            NUOVO FILE: src/Nuovo.kt
            ```kotlin
            class Nuovo
            ```
        """.trimIndent()
        val e = EditParser.parse(out)
        assertEquals(2, e.size)
        assertEquals(FileEdit("src/App.kt", "    val x = 1", "    val x = 2"), e[0])
        assertEquals(FileEdit("src/Nuovo.kt", null, "class Nuovo\n"), e[1])
    }

    @Test fun replacerToleratesWhitespaceAndLineNumbersButNotAmbiguity() {
        val text = "a\n    b  \nc\nb\n"
        assertEquals(Replacer.Result.Ok("a\n    B\nc\nb\n"), Replacer.replace(text, "    b  \nc", "    B\nc"))
        assertEquals(Replacer.Result.Ok("a\n    B\nc\nb\n"), Replacer.replace(text, "b\nc", "    B\nc"))
        assertEquals(Replacer.Result.Ok("a\n    X\nc\nb\n"), Replacer.replace(text, "2|     b\n3| c", "    X\nc"))
        assertTrue(Replacer.replace(text, "b", "z") is Replacer.Result.Ambiguous)
        assertEquals(Replacer.Result.NotFound, Replacer.replace(text, "zzz", "y"))
    }

    @Test fun unifiedDiffMarksChanges() {
        val d = LineDiff.unified("a\nb\nc\n", "a\nB\nc\nd\n", "f.txt")
        assertTrue(d, d.contains("-b\n+B\n") && d.contains("+d\n") && d.startsWith("--- f.txt"))
        assertEquals(2 to 1, LineDiff.stats(d))
        assertTrue(LineDiff.unified(null, "x\n", "n.txt").contains("(nuovo file)"))
    }

    @Test fun sideBySideRowsPairChangesAndHideFarContext() {
        val before = (1..20).joinToString("\n") { "riga $it" } + "\n"
        val after = before.replace("riga 10\n", "riga DIECI\nnuova\n")
        val rows = LineDiff.rows(before, after, sideBySide = true)
        val changed = rows.single { it.kind == '~' }
        assertEquals(LineDiff.Row('~', 10, "riga 10", 10, "riga DIECI"), changed)
        assertEquals(LineDiff.Row('+', null, null, 11, "nuova"), rows[rows.indexOf(changed) + 1])
        assertEquals("6 righe uguali", rows.first().left)
        assertEquals('…', rows.last().kind)
        val single = LineDiff.rows(before, after, sideBySide = false)
        assertEquals(listOf('-', '+', '+'), single.filter { it.kind != ' ' && it.kind != '…' }.map { it.kind })
        assertTrue(LineDiff.rows(null, "a\nb\n", true).all { it.kind == '+' })
    }

    // ─── proponi → applica → annulla ───

    @Test fun proposeApplyUndoWithBackup() {
        val data = tmpDir()
        val d = projectDir()
        val ff = flow(data)
        ff.openProject(d.path)
        val p = ff.propose("MODIFICA: src/App.kt\n<<<<<<< CERCA\n    val x = 1\n=======\n    val x = 42\n>>>>>>> FINE\nNUOVO FILE: src/Nuovo.kt\n```\nclass Nuovo\n```")
        assertEquals(p.errors.toString(), 2, p.changes.size)
        assertEquals("niente scritto prima della conferma", "fun main() {\n    val x = 1\n    println(x)\n}\n", File(d, "src/App.kt").readText())
        assertFalse(File(d, "src/Nuovo.kt").exists())
        assertEquals(2, ff.pending.value.size)

        val res = ff.apply()
        assertTrue(res, res.contains("✓ src/App.kt") && res.contains("✓ src/Nuovo.kt (creato)"))
        assertTrue(File(d, "src/App.kt").readText().contains("val x = 42"))
        assertEquals("class Nuovo\n", File(d, "src/Nuovo.kt").readText())
        assertTrue(ff.pending.value.isEmpty())
        assertTrue("copia di sicurezza", File(data, "modifiche").walk().any { it.name == "1_App.kt" })

        // annulla (sopravvive al riavvio: lo storico è su disco)
        val ff2 = flow(data).also { it.openProject(d.path) }
        val u = ff2.undo(false)
        assertTrue(u, u.contains("App.kt: ripristinato") && u.contains("Nuovo.kt: rimosso"))
        assertTrue(File(d, "src/App.kt").readText().contains("val x = 1"))
        assertFalse(File(d, "src/Nuovo.kt").exists())
        assertEquals("Nessuna modifica da annullare.", ff2.undo(false))
    }

    @Test fun refusesOutsideStaleAndProtectsLaterEdits() {
        val d = projectDir()
        val ff = flow()
        ff.openProject(d.path)
        val outside = ff.propose("NUOVO FILE: ../evil.sh\n```\nrm -rf /\n```\nNUOVO FILE: .git/hooks/x\n```\nx\n```")
        assertTrue(outside.changes.isEmpty())
        assertEquals(2, outside.errors.size)
        assertFalse(File(d.parentFile, "evil.sh").exists())

        val bad = ff.propose("MODIFICA: src/App.kt\n<<<<<<< CERCA\nnon esiste\n=======\nx\n>>>>>>> FINE")
        assertTrue(bad.errors.single().contains("non trovato"))

        // il file cambia fra proposta e applicazione: rifiutato
        ff.propose("MODIFICA: src/Util.kt\n<<<<<<< CERCA\n    fun twice(n: Int) = n * 2\n=======\n    fun twice(n: Int) = n + n\n>>>>>>> FINE")
        File(d, "src/Util.kt").appendText("// modifica a mano\n")
        assertTrue(ff.apply().contains("è cambiato dopo la proposta"))

        // annulla non sovrascrive modifiche fatte dopo, se non «forzato»
        ff.propose("MODIFICA: src/App.kt\n<<<<<<< CERCA\n    println(x)\n=======\n    println(x + 1)\n>>>>>>> FINE")
        ff.apply()
        File(d, "src/App.kt").appendText("// dopo\n")
        assertTrue(ff.undo(false).contains("modificato dopo l'applicazione"))
        assertTrue(ff.undo(true).contains("ripristinato"))
        assertFalse(File(d, "src/App.kt").readText().contains("// dopo"))
    }

    @Test fun attachmentsAreWritableWithoutProject() {
        val d = tmpDir()
        val f = File(d, "script.py").also { it.writeText("x = 1\r\nprint(x)\r\n") }
        val ff = flow()
        val atts = ff.attach(listOf(f))
        assertEquals("x = 1\nprint(x)\n", atts.single().text)
        val p = ff.propose("MODIFICA: script.py\n<<<<<<< CERCA\nx = 1\n=======\nx = 2\n>>>>>>> FINE")
        assertEquals(p.errors.toString(), 1, p.changes.size)
        ff.apply()
        assertEquals("le righe di Windows restano CRLF", "x = 2\r\nprint(x)\r\n", f.readText())
        // un file non allegato e fuori progetto no
        assertTrue(ff.propose("NUOVO FILE: altro.py\n```\nx\n```").changes.isEmpty())
    }

    @Test fun commandsParseOnlyWhenTheyShould() {
        val ff = flow()
        assertNull("senza progetto «leggi x» è una frase normale", ff.parseCommand("leggi README.md"))
        assertNull(ff.parseCommand("file"))
        assertNull(ff.parseCommand("progetto interessante, che ne pensi?"))
        assertTrue(ff.parseCommand("apri progetto ~/codice/app") is FileFlow.Command.Open)
        val d = projectDir()
        ff.openProject(d.path)
        assertEquals(FileFlow.Command.Read("src/App.kt", 10, 20), ff.parseCommand("leggi src/App.kt 10-20"))
        assertEquals(FileFlow.Command.Search("lock held"), ff.parseCommand("cerca nei file lock held"))
        assertNull("la ricerca web resta ricerca web", ff.parseCommand("cerca le novità di llama.cpp"))
        assertEquals(FileFlow.Command.Apply(listOf(1, 3)), ff.parseCommand("applica 1,3"))
        assertEquals(FileFlow.Command.Apply(null), ff.parseCommand("applica tutto"))
        assertEquals(FileFlow.Command.Undo(true), ff.parseCommand("annulla forzato"))
        assertTrue(ff.parseCommand("file") is FileFlow.Command.Tree)
        assertEquals(listOf(FileFlow.ToolRequest("LEGGI", "src/App.kt", 5, 30), FileFlow.ToolRequest("CERCA", "lock")),
            ff.toolRequests("Devo vedere il codice.\nLEGGI: `src/App.kt` 5-30\nCERCA: lock"))
    }

    // ─── nel ciclo del motore ───

    private class Rig(val reply: (List<ChatMessage>) -> String) {
        val dir = tmpDir()
        val mainCalls = ArrayList<List<ChatMessage>>()
        val cfg = testConfig(128).also {
            it.set("CONSISTENCY_VALIDATOR_SOGLIE.goal_alignment_check", false)
            it.set("INVESTIGATION_LOOP.auto_search", "keyword")
        }
        val provider = FakeProvider { _, req ->
            val sys = req.messages.first().content
            when {
                "giudice di coerenza" in sys -> "ALLINEATA"
                "modulo di riassunto" in sys || "modulo di ricostruzione" in sys -> "NESSUNA"
                "classificazione dei problemi" in sys -> "TIPO: logica | TITOLO: x"
                else -> { mainCalls.add(req.messages.toList()); reply(req.messages) }
            }
        }
        val asm = CoreAssembly(
            dir, cfg, FakeHttp { _, _, _, _ -> HttpResponse(404, "", emptyMap()) }, { "k" }, FixedInteroception(Interoception.Senses(2.0, 2.0, 30.0)),
            clock = FakeClock(1_000_000_000_000L), providersOverride = mapOf("gemini" to provider, "groq" to provider), embedderOverride = FakeEmbedder(128), rng = java.util.Random(5)
        ).also { it.boot() }
        fun run(text: String, atts: List<Attachment> = emptyList()) = runBlocking { asm.engine.processInteraction(text, attachments = atts) }
    }

    @Test fun engineReadsProjectFilesProposesAndAppliesOnCommand() {
        val d = projectDir()
        val r = Rig { msgs ->
            val last = msgs.last().content
            if ("file_progetto" !in last) "Devo leggere il codice.\nLEGGI: src/App.kt"
            else "Il valore è sbagliato.\nMODIFICA: src/App.kt\n<<<<<<< CERCA\n    val x = 1\n=======\n    val x = 7\n>>>>>>> FINE"
        }
        val opened = r.run("apri progetto ${d.path}")
        assertTrue(opened is CycleResult.Replied && opened.validation == "FILE_COMMAND")
        assertTrue("i comandi non chiamano il modello", r.mainCalls.isEmpty())
        assertEquals(d.canonicalPath, r.asm.memory.getMeta("project_root"))

        val res = r.run("perché stampa 1? correggilo")
        assertTrue(res.toString(), res is CycleResult.Replied)
        assertEquals("una lettura + la risposta", 2, r.mainCalls.size)
        assertTrue("albero nel prompt", r.mainCalls[0][0].content.contains("src/App.kt") && r.mainCalls[0][0].content.contains("LEGGI:"))
        assertTrue("il file letto arriva al modello", r.mainCalls[1].last().content.contains("2|     val x = 1"))
        assertFalse("le richieste non restano nella risposta", (res as CycleResult.Replied).text.contains("LEGGI:"))
        assertEquals(1, r.asm.fileFlow.pending.value.size)
        assertTrue(File(d, "src/App.kt").readText().contains("val x = 1"))

        val applied = r.run("applica")
        assertTrue((applied as CycleResult.Replied).text.contains("✓ src/App.kt"))
        assertTrue(File(d, "src/App.kt").readText().contains("val x = 7"))
        assertEquals(2, r.mainCalls.size)

        // al riavvio il progetto si riapre
        val again = CoreAssembly(r.dir, r.cfg, FakeHttp { _, _, _, _ -> HttpResponse(404, "", emptyMap()) }, { "k" },
            FixedInteroception(Interoception.Senses(2.0, 2.0, 30.0)), clock = FakeClock(1_000_000_000_000L),
            providersOverride = mapOf("gemini" to r.provider, "groq" to r.provider), embedderOverride = FakeEmbedder(128)).also { it.boot() }
        assertEquals(d.canonicalPath, again.fileFlow.project?.root?.path)
        assertTrue(again.fileFlow.undo(false).contains("ripristinato"))
    }

    @Test fun attachmentsReachTheModelAndLinkTheCase() {
        val d = tmpDir()
        val f = File(d, "SaveManager.kt").also { it.writeText("class SaveManager {\n  fun write() = lock()\n}\n") }
        val r = Rig { "Vedo il problema.\nIPOTESI: lock non rilasciato" }
        val atts = r.asm.fileFlow.attach(listOf(f))
        r.run("analizza: si blocca quando salvo", atts)
        val user = r.mainCalls.last().last().content
        assertTrue(user.startsWith("analizza: si blocca quando salvo"))
        assertTrue(user.contains("### File: SaveManager.kt") && user.contains("fun write() = lock()"))
        val c = r.asm.caseBook.all().single()
        assertTrue(c.files.toString(), "SaveManager.kt" in c.files)
        val epi = r.asm.memory.records().first { it.layer == "episodic" }.content
        assertTrue(epi, epi.contains("[file allegati: SaveManager.kt]") && !epi.contains("fun write"))
    }
}
