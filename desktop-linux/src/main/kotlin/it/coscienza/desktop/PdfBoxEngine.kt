package it.coscienza.desktop

import it.coscienza.core.ImageData
import it.coscienza.core.PdfEngine
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import java.io.File
import java.util.Base64

/**
 * PDF con Apache PDFBox (incluso nel programma): testo pagina per pagina anche su Windows, senza pdftotext,
 * e pagine scansionate trasformate in immagini da mandare al modello (che le legge come una foto: OCR).
 */
object PdfBoxEngine : PdfEngine {
    override fun pages(file: File): List<String>? = try {
        Loader.loadPDF(file).use { doc ->
            val stripper = PDFTextStripper().apply { sortByPosition = true }
            (1..doc.numberOfPages).map { n ->
                stripper.startPage = n; stripper.endPage = n
                stripper.getText(doc)
            }
        }
    } catch (e: Exception) {
        null
    }

    override fun render(file: File, pages: List<Int>, maxSide: Int): List<ImageData> = try {
        Loader.loadPDF(file).use { doc ->
            val renderer = PDFRenderer(doc)
            pages.filter { it in 0 until doc.numberOfPages }.map { i ->
                val box = doc.getPage(i).cropBox
                val longest = maxOf(box.width, box.height).coerceAtLeast(1f)
                val dpi = (maxSide * 72f / longest).coerceIn(50f, 300f)
                val img = renderer.renderImageWithDPI(i, dpi, ImageType.RGB)
                val bytes = AwtImages.encodeJpeg(AwtImages.scale(img, maxSide), 0.85f)
                ImageData("${file.nameWithoutExtension}_pagina${i + 1}.jpg", "image/jpeg", Base64.getEncoder().encodeToString(bytes), img.width, img.height)
            }
        }
    } catch (e: Exception) {
        emptyList()
    }
}
