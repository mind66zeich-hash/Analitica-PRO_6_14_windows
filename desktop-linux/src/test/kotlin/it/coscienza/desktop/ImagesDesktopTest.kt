package it.coscienza.desktop

import org.junit.Assert.*
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO

class ImagesDesktopTest {
    private fun tmp(): File = Files.createTempDirectory("coscienza-img").toFile()

    @Test fun largePngIsScaledAndStaysPng() {
        val f = File(tmp(), "schermata.png")
        ImageIO.write(BufferedImage(3000, 1000, BufferedImage.TYPE_INT_RGB), "png", f)
        val d = AwtImages.load(f, 1280)!!
        assertEquals("image/png", d.mime)
        assertEquals(1280, d.width); assertEquals(427, d.height)
        val back = ImageIO.read(java.util.Base64.getDecoder().decode(d.base64).inputStream())
        assertEquals(1280, back.width)
    }

    @Test fun jpegPhotoFollowsExifOrientation() {
        val img = BufferedImage(200, 100, BufferedImage.TYPE_INT_RGB)
        val out = ByteArrayOutputStream(); ImageIO.write(img, "jpeg", out)
        val jpg = out.toByteArray()
        // segmento APP1 Exif con Orientation = 6 (ruotare di 90° in senso orario)
        val tiff = byteArrayOf('M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0, 0, 0, 0, 0, 0, 0)
        val payload = "Exif".toByteArray() + byteArrayOf(0, 0) + tiff
        val len = payload.size + 2
        val app1 = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (len shr 8).toByte(), (len and 0xFF).toByte()) + payload
        val f = File(tmp(), "foto.jpg").also { it.writeBytes(jpg.copyOfRange(0, 2) + app1 + jpg.copyOfRange(2, jpg.size)) }
        assertEquals(6, AwtImages.exifOrientation(f))
        val d = AwtImages.load(f, 1280)!!
        assertEquals("image/jpeg", d.mime)
        assertEquals(100, d.width); assertEquals(200, d.height)
    }

    @Test fun notAnImageReturnsNull() {
        val f = File(tmp(), "finta.png").also { it.writeText("non sono un'immagine") }
        assertNull(AwtImages.load(f, 1280))
    }
}
