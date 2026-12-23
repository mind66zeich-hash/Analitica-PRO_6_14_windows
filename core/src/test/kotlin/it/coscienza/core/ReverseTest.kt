package it.coscienza.core

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Reverse engineering: JavaScript minificato e source map, eseguibili, .pyc, mappa del codice, comando «decompila». */
class ReverseTest {
    private fun res(name: String): File = File(javaClass.classLoader.getResource("reverse/$name")!!.toURI())
    private fun copyRes(name: String, dir: File = tmpDir()): File = res(name).copyTo(File(dir, name))

    @Test fun beautifyKeepsEveryTokenAndAddsLines() {
        val src = res("underscore.min.js").readText()
        assertTrue(JsTools.isMinified(src))
        val pretty = JsTools.beautify(src)
        // nessun carattere perso o aggiunto, a parte gli spazi
        assertEquals(src.filterNot { it.isWhitespace() }, pretty.filterNot { it.isWhitespace() })
        val lines = pretty.lines()
        assertTrue("righe: ${lines.size}", lines.size > 500)
        assertTrue(lines.maxOf { it.length } < 600)
        assertFalse(JsTools.isMinified(pretty))
    }

    @Test fun beautifyHandlesRegexTemplatesAndComments() {
        val src = "var a=/[}{;]+/g.test(x),b=`ciao \${n+{k:1}.k} ;{`;/* nota; { */function f(){if(a){return b}else{return 1/2}}// fine;{\nf();"
        val out = JsTools.beautify(src)
        assertEquals(src.filterNot { it.isWhitespace() }, out.filterNot { it.isWhitespace() })
        assertTrue(out.contains("/[}{;]+/g"))
        assertTrue(out.contains("`ciao \${n+{k:1}.k} ;{`"))
        assertTrue(out.contains("} else {"))
        assertTrue(out.contains("\nf();"))
    }

    @Test fun inlineSourceMapGivesOriginalCode() {
        val dir = tmpDir()
        val map = """{"version":3,"file":"gioco.min.js","sources":["webpack:///./src/giocatore.ts","webpack:///../../etc/passwd"],"sourcesContent":["export class Giocatore { salta() { return 1 } }","root:x"],"names":[],"mappings":"AAAA"}"""
        val b64 = java.util.Base64.getEncoder().encodeToString(map.toByteArray())
        val js = File(dir, "gioco.min.js")
        js.writeText("class a{b(){return 1}}" + "x".repeat(10) + "\n//# sourceMappingURL=data:application/json;base64,$b64\n")
        val a = FileReading.read(js, 20000)
        assertTrue(a.kind, a.kind.contains("source map"))
        assertTrue(a.text.contains("export class Giocatore"))
        assertTrue(a.text.contains("src/giocatore.ts"))
        assertTrue(a.converted)

        // «decompila»: originali scritti in una cartella dentro la destinazione (anche il percorso con «..» resta dentro)
        val ff = FileFlow(testConfig(), tmpDir())
        val out = ff.execute(ff.parseCommand("decompila ${js.path}")!!)
        assertTrue(out, out.contains("2 file originali"))
        val proj = ff.project!!
        assertTrue(File(proj.root, "originali/src/giocatore.ts").isFile)
        assertTrue(File(proj.root, "originali/etc/passwd").isFile)
        assertTrue(proj.root.walkTopDown().all { it.canonicalPath.startsWith(proj.root.canonicalPath) })
        assertTrue(File(proj.root, "gioco.min.leggibile.js").isFile)
    }

    @Test fun minifiedJsAttachmentIsReformatted() {
        val f = copyRes("underscore.min.js")
        val a = FileReading.read(f, 200000)
        assertTrue(a.kind.contains("minificato"))
        assertTrue(a.text.lines().size > 500)
        // un JS normale resta modificabile come prima
        val g = File(tmpDir(), "normale.js").apply { writeText("function somma(a, b) {\n  return a + b;\n}\n") }
        val b = FileReading.read(g, 20000)
        assertFalse(b.converted)
        assertEquals("", b.kind)
    }

    @Test fun elfSharedLibraryShowsExportsLibrariesAndStrings() {
        val t = BinaryInfo.describe(res("libgioco.so"))!!
        assertTrue(t, t.startsWith("ELF 64 bit"))
        assertTrue(t.contains("libc.so"))
        assertTrue(t.contains("calcola_punteggio"))
        assertTrue(t.contains("printf"))
        assertTrue(t.contains("/home/utente/.gioco/salvataggi.json"))
        assertTrue(t.contains("Simboli di debug presenti"))
        assertTrue(t.contains("segreto"))     // funzione interna, visibile solo con la tabella dei simboli
        val s = BinaryInfo.describe(res("libgioco-strip.so"))!!
        assertTrue(s.contains("strippato"))
        assertFalse(s.contains("segreto"))
        // come allegato: convertito, non modificabile
        val a = FileReading.read(res("libgioco.so"), 20000)
        assertTrue(a.kind.contains("ELF"))
        assertTrue(a.converted)
    }

    @Test fun windowsExeShowsImports() {
        val t = BinaryInfo.describe(res("esempio-win.exe"))!!
        assertTrue(t, t.startsWith("Windows PE 64 bit, x86-64"))
        assertTrue(t.contains("KERNEL32.dll", ignoreCase = true))
        assertTrue(t.contains("CreateProcessW"))
        assertTrue(t.contains("Sezioni: .text"))
    }

    @Test fun wasmModuleShowsImportsAndExports() {
        // modulo minimo: tipo () -> i32, import env.log (funzione), funzione propria esportata come "punteggio"
        val bytes = byteArrayOf(0, 0x61, 0x73, 0x6d, 1, 0, 0, 0,
            1, 5, 1, 0x60, 0, 1, 0x7f,
            2, 11, 1, 3, 'e'.code.toByte(), 'n'.code.toByte(), 'v'.code.toByte(), 3, 'l'.code.toByte(), 'o'.code.toByte(), 'g'.code.toByte(), 0, 0,
            3, 2, 1, 0,
            7, 13, 1, 9) + "punteggio".toByteArray() + byteArrayOf(0, 1,
            10, 6, 1, 4, 0, 0x41, 42, 0x0b)
        val f = File(tmpDir(), "gioco.wasm").apply { writeBytes(bytes) }
        val t = BinaryInfo.describe(f)!!
        assertTrue(t, t.contains("WebAssembly"))
        assertTrue(t.contains("env.log (funzione)"))
        assertTrue(t.contains("punteggio (funzione)"))
    }

    @Test fun pycShowsFunctionsClassesAndStrings() {
        val t = BinaryInfo.describe(res("esempio.cpython-313.pyc"))!!
        assertTrue(t, t.contains("versione 3.13"))
        assertTrue(t.contains("class Giocatore"))
        assertTrue(t.contains("def segna(self, n)"))
        assertTrue(t.contains("def salva(giocatore, percorso)"))
        assertTrue(t.contains("Partita salvata in"))
        assertTrue(t.contains("json"))
    }

    @Test fun codeMapListsDeclarationsAndCallers() {
        val dir = tmpDir()
        File(dir, "src").mkdirs()
        File(dir, "src/Gioco.kt").writeText("package g\n\nclass Gioco {\n    fun avvia() {\n        val p = calcolaPunti(3)\n    }\n}\n\nfun calcolaPunti(n: Int): Int = n * 2\n")
        File(dir, "src/menu.py").writeText("from gioco import calcolaPunti\n\ndef mostra():\n    print(calcolaPunti(1))\n\nclass Menu:\n    def apri(self):\n        pass\n")
        File(dir, "index.html").writeText("<script>\nfunction inizia() {\n  const salta = () => 1;\n  calcolaPunti(2);\n}\n</script>\n")
        File(dir, "Main.java").writeText("public class Main {\n    public static void main(String[] args) {\n        if (args.length > 0) {\n            run(args);\n        }\n    }\n    private static int run(String[] a) {\n        return 0;\n    }\n}\n")
        val ff = FileFlow(testConfig(), tmpDir())
        ff.openProject(dir.path)
        val map = ff.execute(ff.parseCommand("mappa")!!)
        assertTrue(map, map.contains("src/Gioco.kt: class Gioco(3), ·fun avvia(4), fun calcolaPunti(9)"))
        assertTrue(map.contains("def mostra(3)"))
        assertTrue(map.contains("·def apri(7)"))
        assertTrue(map.contains("function inizia(2)"))
        assertTrue(map.contains("·function salta(3)"))
        assertTrue(map.contains("metodo main(2)"))
        assertTrue(map.contains("metodo run(7)"))
        assertFalse(map.contains("metodo if"))
        val where = ff.execute(ff.parseCommand("chi usa calcolaPunti")!!)
        assertTrue(where, where.contains("definito in: src/Gioco.kt:9 (fun)"))
        assertTrue(where.contains("src/Gioco.kt → fun avvia"))
        assertTrue(where.contains("src/menu.py → def mostra"))
        assertTrue(where.contains("index.html → function inizia"))
        assertFalse(where.contains("menu.py:1"))   // la riga di import non conta
        // richieste del modello
        val reqs = ff.toolRequests("MAPPA: src\nDOVE: calcolaPunti")
        assertEquals(listOf("MAPPA", "DOVE"), reqs.map { it.kind })
        val material = ff.runTools(reqs)
        assertTrue(material.contains("Mappa del codice di «src»"))
        assertFalse(material.contains("index.html: "))
        assertEquals("ok", ff.stripRequests("MAPPA: src\nok"))
    }

    @Test fun decompileCommandParsing() {
        val ff = FileFlow(testConfig(), tmpDir())
        assertTrue(ff.parseCommand("decompila /tmp/app.apk") is FileFlow.Command.Decompile)
        assertTrue(ff.parseCommand("decompila gioco.min.js") is FileFlow.Command.Decompile)
        assertTrue(ff.parseCommand("decompila") is FileFlow.Command.Decompile)
        assertNull(ff.parseCommand("decompila questo e dimmi cosa fa"))
        assertTrue(ff.isDecompileCommand("Decompila."))
        // senza percorso: l'ultimo file allegato che si può decompilare
        val so = copyRes("libgioco.so")
        ff.attach(listOf(so))
        val out = ff.execute(FileFlow.Command.Decompile(""))
        assertTrue(out, out.contains("Struttura di «libgioco.so»"))
        // APK senza motore (come su Android): messaggio chiaro
        val apk = File(tmpDir(), "app.apk").apply { writeBytes(byteArrayOf(0x50, 0x4b, 3, 4)) }
        assertTrue(ff.decompile(apk.path).contains("solo nella versione desktop"))
        assertTrue(FileReading.read(apk, 1000).note.contains("solo nella versione desktop"))
    }

    @Test fun decompileWithFakeEngineOpensTheOutputAsProject() {
        val ff = FileFlow(testConfig(), tmpDir())
        ff.decompilerEngine = object : DecompilerEngine {
            override fun summary(file: File, maxChars: Int) = "2 classi"
            override fun export(file: File, outDir: File): DecompileResult {
                File(outDir, "sources/it/esempio").mkdirs()
                File(outDir, "sources/it/esempio/Main.java").writeText("public class Main {\n    public void avvia() {}\n}\n")
                return DecompileResult(1, 1, 0, 0)
            }
        }
        val dir = tmpDir()
        val jar = File(dir, "gioco.jar").apply { writeBytes(byteArrayOf(0x50, 0x4b, 3, 4)) }
        val out = ff.decompile(jar.path)
        assertTrue(out, out.contains("1 classi"))
        assertEquals(File(dir, "gioco_jar_decompilato").canonicalPath, ff.project!!.root.path)
        // una seconda volta non sovrascrive: nuova cartella
        ff.decompile(jar.path)
        assertEquals(File(dir, "gioco_jar_decompilato_2").canonicalPath, ff.project!!.root.path)
        val a = FileReading.read(jar, 1000, opts = ff.readOptions(4))
        assertEquals("2 classi", a.text)
        assertEquals("archivio Java decompilato", a.kind)
    }
}
