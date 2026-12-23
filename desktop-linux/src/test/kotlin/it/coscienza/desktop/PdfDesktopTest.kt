package it.coscienza.desktop

import it.coscienza.core.FileReading
import it.coscienza.core.ReadOptions
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.junit.Assert.*
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO

class PdfDesktopTest {
    private fun tmp(): File = Files.createTempDirectory("coscienza-pdf").toFile()

    private fun samplePdf(f: File): File {
        PDDocument().use { doc ->
            val p1 = PDPage(); doc.addPage(p1)
            PDPageContentStream(doc, p1).use { cs ->
                cs.beginText(); cs.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA), 14f); cs.newLineAtOffset(72f, 700f)
                cs.showText("Fattura numero 42 del 21 dicembre 2026, totale 120 euro"); cs.endText()
            }
            doc.addPage(PDPage()) // pagina «scansionata»: senza testo
            doc.save(f)
        }
        return f
    }

    @Test fun pdfBoxReadsTextAndRendersPagesWithoutText() {
        val f = samplePdf(File(tmp(), "fattura.pdf"))
        val pages = PdfBoxEngine.pages(f)!!
        assertEquals(2, pages.size)
        assertTrue(pages[0], pages[0].contains("Fattura numero 42"))
        assertTrue(pages[1].isBlank())
        val a = FileReading.read(f, 10000, opts = ReadOptions(pdf = PdfBoxEngine, maxImages = 4, maxSide = 800))
        assertTrue(a.text, a.text.startsWith("2 pagine") && a.text.contains("Fattura numero 42") && a.text.contains("scansionate): 2"))
        assertEquals(1, a.images.size)
        val img = ImageIO.read(java.util.Base64.getDecoder().decode(a.images[0].base64).inputStream())
        assertTrue(maxOf(img.width, img.height) in 790..800)
        assertNull("file non PDF", PdfBoxEngine.pages(File(tmp(), "x.pdf").also { it.writeText("niente") }))
    }

    @Test fun tiffIsConverted() {
        val f = File(tmp(), "scansione.tif")
        assertTrue(ImageIO.write(BufferedImage(300, 200, BufferedImage.TYPE_INT_RGB), "tiff", f))
        val d = AwtImages.load(f, 1280)!!
        assertEquals("image/jpeg", d.mime)
        assertEquals(300, d.width)
    }
}
