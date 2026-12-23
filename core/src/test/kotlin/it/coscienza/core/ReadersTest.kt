package it.coscienza.core

import org.junit.Assert.*
import org.junit.Assume
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Nuovi formati: fogli, presentazioni, RTF, EPUB, ZIP, email, SQLite, PDF (motore finto), video. */
class ReadersTest {
    private fun zip(f: File, entries: Map<String, String>): File {
        ZipOutputStream(f.outputStream()).use { z -> for ((n, t) in entries) { z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
        return f
    }

    @Test fun xlsxBecomesCsvWithSharedStringsAndLimits() {
        val f = zip(File(tmpDir(), "conti.xlsx"), mapOf(
            "xl/workbook.xml" to """<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Spese" sheetId="1" r:id="rId1"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="x/worksheet" Target="worksheets/sheet1.xml"/></Relationships>""",
            "xl/sharedStrings.xml" to """<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><si><t>Voce</t></si><si><t>Importo</t></si><si><r><t>Affitto, </t></r><r><t>casa</t></r></si></sst>""",
            "xl/worksheets/sheet1.xml" to """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
                <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>
                <row r="2"><c r="A2" t="s"><v>2</v></c><c r="B2"><v>650.5</v></c><c r="D2" t="b"><v>1</v></c></row>
                <row r="3"><c r="A3" t="inlineStr"><is><t>Luce</t></is></c><c r="B3"><f>B2/10</f><v>65.05</v></c></row>
                </sheetData></worksheet>"""
        ))
        val t = FileReading.read(f, 10000).text
        assertTrue(t, t.contains("## Foglio «Spese»: 3 righe"))
        assertTrue(t, t.contains("Voce,Importo\n\"Affitto, casa\",650.5,,VERO\nLuce,65.05"))
        assertTrue(FileReading.read(f, 10000, opts = ReadOptions(maxRows = 1)).text.contains("(mostrate le prime 1 non vuote)"))
        assertTrue(FileReading.read(f, 10000).converted)
    }

    @Test fun odsHandlesRepeatsAndValues() {
        val f = zip(File(tmpDir(), "c.ods"), mapOf("content.xml" to """<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"><office:body><office:spreadsheet>
            <table:table table:name="Dati"><table:table-row><table:table-cell><text:p>A</text:p></table:table-cell><table:table-cell table:number-columns-repeated="2"><text:p>x</text:p></table:table-cell></table:table-row>
            <table:table-row><table:table-cell office:value-type="float" office:value="3.5"><text:p>3,5</text:p></table:table-cell></table:table-row>
            <table:table-row table:number-rows-repeated="1048570"><table:table-cell table:number-columns-repeated="1024"/></table:table-row>
            </table:table></office:spreadsheet></office:body></office:document-content>"""))
        val t = FileReading.read(f, 10000).text
        assertEquals("## Foglio «Dati»: 2 righe non vuote\nA,x,x\n3.5", t)
    }

    @Test fun pptxSlidesInOrderWithNotes() {
        val p = "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""
        val f = zip(File(tmpDir(), "s.pptx"), mapOf(
            "ppt/presentation.xml" to """<p:presentation $p><p:sldIdLst><p:sldId id="256" r:id="rId2"/><p:sldId id="257" r:id="rId1"/></p:sldIdLst></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="x/slide" Target="slides/slide1.xml"/><Relationship Id="rId2" Type="x/slide" Target="slides/slide2.xml"/></Relationships>""",
            "ppt/slides/slide1.xml" to """<p:sld $p><a:p><a:r><a:t>Seconda</a:t></a:r></a:p></p:sld>""",
            "ppt/slides/slide2.xml" to """<p:sld $p><a:p><a:r><a:t>Titolo </a:t></a:r><a:r><a:t>iniziale</a:t></a:r></a:p><a:p><a:r><a:t>punto uno</a:t></a:r></a:p></p:sld>""",
            "ppt/slides/_rels/slide2.xml.rels" to """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId9" Type="http://x/notesSlide" Target="../notesSlides/notesSlide1.xml"/></Relationships>""",
            "ppt/notesSlides/notesSlide1.xml" to """<p:notes $p><a:p><a:r><a:t>Ricordarsi i dati</a:t></a:r></a:p><a:p><a:r><a:t>2</a:t></a:r></a:p></p:notes>"""
        ))
        assertEquals("## Diapositiva 1\nTitolo iniziale\npunto uno\nNote del relatore: Ricordarsi i dati\n\n## Diapositiva 2\nSeconda", FileReading.read(f, 10000).text)
    }

    @Test fun odpPagesAndNotes() {
        val f = zip(File(tmpDir(), "s.odp"), mapOf("content.xml" to """<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0"><office:body><office:presentation>
            <draw:page draw:name="Apertura"><draw:frame><draw:text-box><text:p>Benvenuti</text:p></draw:text-box></draw:frame><presentation:notes><draw:frame><draw:text-box><text:p>Sorridere</text:p></draw:text-box></draw:frame></presentation:notes></draw:page>
            <draw:page draw:name="page2"><draw:frame><draw:text-box><text:p>Fine</text:p></draw:text-box></draw:frame></draw:page>
            </office:presentation></office:body></office:document-content>"""))
        assertEquals("## Diapositiva 1 – Apertura\nBenvenuti\nNote del relatore: Sorridere\n\n## Diapositiva 2\nFine", FileReading.read(f, 10000).text)
    }

    @Test fun rtfStripsControlWordsAndDecodes() {
        val rtf = """{\rtf1\ansi\ansicpg1252{\fonttbl{\f0 Arial;}}{\colortbl;\red0\green0\blue0;}{\*\generator Word;}
            \f0\fs24 Caff\'e8 \b forte\b0\par Seconda riga\tab tab \u8364?uro \{graffe\}\par}"""
        assertEquals("Caffè forte\nSeconda riga\ttab €uro {graffe}", DocReaders.rtf(rtf))
    }

    @Test fun epubChaptersInSpineOrder() {
        val f = zip(File(tmpDir(), "l.epub"), mapOf(
            "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>""",
            "OEBPS/content.opf" to """<package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:title>Il libro</dc:title><dc:creator>Autore</dc:creator></metadata>
                <manifest><item id="c1" href="cap%201.xhtml"/><item id="c2" href="testo/c2.xhtml"/></manifest><spine><itemref idref="c2"/><itemref idref="c1"/></spine></package>""",
            "OEBPS/cap 1.xhtml" to "<html><body><h1>Uno</h1><p>Primo &amp; ultimo</p></body></html>",
            "OEBPS/testo/c2.xhtml" to "<html><head><style>p{}</style></head><body><p>Prima<br/>riga</p></body></html>"
        ))
        assertEquals("# Il libro — Autore\n\nPrima\nriga\n\nUno\nPrimo & ultimo", FileReading.read(f, 10000).text)
    }

    @Test fun zipListsAndReadsTextAndInnerDocs() {
        val d = tmpDir()
        val inner = java.io.ByteArrayOutputStream()
        ZipOutputStream(inner).use { z -> z.putNextEntry(ZipEntry("word/document.xml")); z.write("<w:document><w:body><w:p><w:r><w:t>Dentro il docx</w:t></w:r></w:p></w:body></w:document>".toByteArray()); z.closeEntry() }
        val f = File(d, "a.zip")
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("src/main.py")); z.write("print('ciao')".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("img/logo.png")); z.write(byteArrayOf(1, 0, 2)); z.closeEntry()
            z.putNextEntry(ZipEntry("doc/lettera.docx")); z.write(inner.toByteArray()); z.closeEntry()
        }
        val t = FileReading.read(f, 10000).text
        assertTrue(t, t.startsWith("Archivio ZIP: 3 file") && t.contains("img/logo.png"))
        assertTrue(t.contains("### src/main.py\nprint('ciao')"))
        assertTrue(t.contains("### doc/lettera.docx\nDentro il docx"))
    }

    @Test fun emlHeadersMultipartAndAttachments() {
        val eml = "From: =?UTF-8?B?TWFyaW8gUm9zc2k=?= <m@r.it>\r\nTo: a@b.it\r\nSubject: =?ISO-8859-1?Q?Caff=E8_domani?=\r\nDate: Mon, 21 Dec 2026 10:00:00 +0100\r\n" +
            "Content-Type: multipart/mixed; boundary=\"XX\"\r\n\r\n--XX\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\nCiao, ci vediamo alle 10 =E2=82=AC=\r\n ok\r\n" +
            "--XX\r\nContent-Type: application/pdf; name=\"fattura.pdf\"\r\nContent-Disposition: attachment; filename=\"fattura.pdf\"\r\nContent-Transfer-Encoding: base64\r\n\r\nJVBERi0=\r\n--XX--\r\n"
        val t = DocReaders.eml(eml.toByteArray(Charsets.ISO_8859_1))
        assertTrue(t, t.startsWith("Da: Mario Rossi <m@r.it>\nA: a@b.it\nData: Mon, 21 Dec 2026 10:00:00 +0100\nOggetto: Caffè domani"))
        assertTrue(t, t.contains("Ciao, ci vediamo alle 10 € ok"))
        assertTrue(t.endsWith("Allegati dell'email: fattura.pdf"))
        val html = "Subject: x\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<html><body><p>Uno</p><ul><li>due</li></ul><script>x()</script></body></html>"
        assertTrue(DocReaders.eml(html.toByteArray()).endsWith("Uno\n• due"))
    }

    @Test fun sqliteSchemaCountsRowsOverflowAndAlias() {
        val src = File(javaClass.classLoader.getResource("esempio.sqlite")!!.toURI())
        val f = File(tmpDir(), "dati.db").also { src.copyTo(it) }
        val t = FileReading.read(f, 100000, opts = ReadOptions(maxRows = 5)).text
        assertTrue(t, t.startsWith("Database SQLite: 2 tabelle, 1 viste, 1 indici, 0 trigger"))
        assertTrue(t, t.contains("## Tabella clienti — 599 righe"))
        assertTrue(t, t.contains("id,nome,citta,saldo,foto\n1,Mario Rossi,Treviso,120.5,[blob 2 byte]\n2,\"Anna, \"\"la\"\" Bianchi\",Pieve di Soligo,-3.0,\n3,Cliente 3,Conegliano,3.0,"))
        assertTrue(t, t.contains("… (mostrate 5 righe su 599)"))
        assertTrue("testo lungo su pagine di overflow, accorciato a 200", t.contains("## Tabella note — 1 righe") && t.contains("x".repeat(200) + " […]"))
        assertTrue(t.contains("CREATE INDEX idx_citta") && t.contains("CREATE VIEW v"))
        assertEquals(Pair(listOf("id", "nome", "saldo"), 0), SqliteReader.columns("CREATE TABLE t (\"id\" INTEGER PRIMARY KEY, nome TEXT, saldo REAL CHECK (saldo > 0), PRIMARY KEY (id))"))
        val notDb = File(tmpDir(), "finto.db").also { it.writeText("ciao a tutti") }
        assertEquals("ciao a tutti", FileReading.read(notDb, 1000).text)
    }

    @Test fun pdfUsesEngineAndRendersScannedPages() {
        val f = File(tmpDir(), "doc.pdf").also { it.writeText("%PDF-finto") }
        val engine = object : PdfEngine {
            override fun pages(file: File) = listOf("Pagina con molto testo leggibile qui dentro", "", "   ", "Altro testo lungo a sufficienza per contare")
            override fun render(file: File, pages: List<Int>, maxSide: Int) = pages.map { ImageData("p${it + 1}.png", "image/png", "QQ==") }
        }
        val a = FileReading.read(f, 10000, opts = ReadOptions(pdf = engine, maxImages = 1))
        assertTrue(a.text, a.text.startsWith("4 pagine\n\n[pagina 1]\nPagina con molto testo"))
        assertEquals(listOf("p2.png"), a.images.map { it.name })
        assertTrue(a.text, a.text.contains("Pagine senza testo (scansionate): 2, 3") && a.text.contains("Le altre non sono state inviate"))
        assertTrue(a.converted && !a.isImage)
        assertTrue(FileReading.block(listOf(a)).contains("[doc.pdf: 1 immagini allegate"))
    }

    @Test fun unsupportedFormatsExplainWhatToDo() {
        val d = tmpDir()
        assertTrue(FileReading.read(File(d, "a.doc").also { it.writeBytes(byteArrayOf(1, 2)) }, 100).note.contains("salvalo come .docx"))
        assertTrue(FileReading.read(File(d, "a.mp3").also { it.writeBytes(byteArrayOf(1, 2)) }, 100).note.contains("non sente l'audio"))
    }

    @Test fun attachSharesOneImageBudgetAndOnlyPlainTextIsWritable() {
        val d = tmpDir()
        val ff = FileFlow(testConfig().also { it.set("FILES.max_images", 2) }, tmpDir())
        ff.pdfEngine = object : PdfEngine {
            override fun pages(file: File) = listOf("", "", "")
            override fun render(file: File, pages: List<Int>, maxSide: Int) = pages.map { ImageData("p$it.png", "image/png", "QQ==") }
        }
        val png = File(d, "a.png").also { it.writeBytes(byteArrayOf(1, 2, 3)) }
        val pdf = File(d, "b.pdf").also { it.writeText("x") }
        val csv = File(d, "c.csv").also { it.writeText("a,b\n1,2\n") }
        val atts = ff.attach(listOf(pdf, png, csv))
        assertEquals(listOf("b.pdf", "a.png", "c.csv"), atts.map { it.name })
        assertEquals("1 immagine + 1 pagina = limite 2", 1, atts[0].images.size)
        assertEquals(1, atts[1].images.size)
        assertTrue(ff.propose("MODIFICA: c.csv\n<<<<<<< CERCA\n1,2\n=======\n1,3\n>>>>>>> FINE").changes.size == 1)
        assertTrue(ff.propose("NUOVO FILE: b.pdf\n```\nx\n```").changes.isEmpty())
    }

    @Test fun videoFramesWithFfmpegWhenAvailable() {
        Assume.assumeTrue(VideoFrames.available())
        val v = File(tmpDir(), "clip.mp4")
        val p = ProcessBuilder("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc=duration=4:size=320x240:rate=10", "-pix_fmt", "yuv420p", v.absolutePath).start()
        p.waitFor()
        Assume.assumeTrue(v.isFile && v.length() > 0)
        val a = FileReading.read(v, 1000, opts = ReadOptions(videoFrames = 3, maxImages = 4, maxSide = 200))
        assertEquals(a.note, 3, a.images.size)
        assertTrue(a.text, a.text.contains("durata 0:04, 320×240") && a.text.contains("3 fotogrammi"))
        assertEquals("image/jpeg", a.images[0].mime)
        assertEquals(0, FileReading.read(v, 1000, opts = ReadOptions(maxImages = 0)).images.size)
    }
}
