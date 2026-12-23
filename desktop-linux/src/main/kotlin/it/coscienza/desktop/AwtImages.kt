package it.coscienza.desktop

import it.coscienza.core.ImageData
import it.coscienza.core.ImageLoader
import java.awt.Image
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/**
 * Immagini allegate (desktop): lettura con ImageIO, rotazione secondo l'EXIF delle foto, riduzione al lato massimo,
 * ricompressione (PNG per schermate e immagini con trasparenza, JPEG per le foto). WEBP e formati non letti da ImageIO
 * passano al nucleo, che invia i byte originali.
 */
object AwtImages : ImageLoader {
    override fun load(file: File, maxSide: Int): ImageData? {
        val src = ImageIO.read(file) ?: return null
        val ext = file.extension.lowercase()
        val oriented = if (ext == "jpg" || ext == "jpeg") rotate(src, exifOrientation(file)) else src
        val scaled = scale(oriented, maxSide)
        val png = ext == "png" || ext == "gif" || ext == "bmp" || scaled.colorModel.hasAlpha()
        val bytes = if (png) encodePng(scaled) else encodeJpeg(scaled, 0.88f)
        return ImageData(file.name, if (png) "image/png" else "image/jpeg", Base64.getEncoder().encodeToString(bytes), scaled.width, scaled.height)
    }

    fun scale(img: BufferedImage, maxSide: Int): BufferedImage {
        val big = maxOf(img.width, img.height)
        if (big <= maxSide) return img
        var cur = img
        var w = img.width; var h = img.height
        val tw = Math.round(img.width.toDouble() * maxSide / big).toInt().coerceAtLeast(1)
        val th = Math.round(img.height.toDouble() * maxSide / big).toInt().coerceAtLeast(1)
        // riduzione a passi (metà alla volta) per non perdere la leggibilità del testo
        do {
            w = maxOf(tw, w / 2); h = maxOf(th, h / 2)
            val type = if (img.colorModel.hasAlpha()) BufferedImage.TYPE_INT_ARGB else BufferedImage.TYPE_INT_RGB
            val next = BufferedImage(w, h, type)
            val g = next.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.drawImage(cur, 0, 0, w, h, null)
            g.dispose()
            cur = next
        } while (w != tw || h != th)
        return cur
    }

    fun encodePng(img: BufferedImage): ByteArray = ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()

    fun encodeJpeg(img: BufferedImage, quality: Float): ByteArray {
        val rgb = if (img.type == BufferedImage.TYPE_INT_RGB) img else BufferedImage(img.width, img.height, BufferedImage.TYPE_INT_RGB).also {
            val g = it.createGraphics(); g.color = java.awt.Color.WHITE; g.fillRect(0, 0, it.width, it.height); g.drawImage(img, 0, 0, null); g.dispose()
        }
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val out = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(out).use { ios ->
            writer.output = ios
            val p = writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = quality }
            writer.write(null, IIOImage(rgb, null, null), p)
            writer.dispose()
        }
        return out.toByteArray()
    }

    /** Orientamento EXIF (1 = normale, 3 = 180°, 6 = 90° orario, 8 = 90° antiorario), letto dal segmento APP1 del JPEG. */
    internal fun exifOrientation(file: File): Int = try {
        val b = file.inputStream().use { it.readNBytes(128 * 1024) }
        var i = 2
        var result = 1
        while (i + 4 < b.size && (b[i].toInt() and 0xFF) == 0xFF) {
            val marker = b[i + 1].toInt() and 0xFF
            val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (marker == 0xE1 && i + 10 < b.size && String(b, i + 4, 4, Charsets.ISO_8859_1) == "Exif") {
                val t = i + 10
                val le = b[t].toInt() == 'I'.code
                fun u16(o: Int) = if (le) (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) else ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
                fun u32(o: Int) = if (le) u16(o) or (u16(o + 2) shl 16) else (u16(o) shl 16) or u16(o + 2)
                val ifd = t + u32(t + 4)
                val n = u16(ifd)
                for (k in 0 until n) {
                    val e = ifd + 2 + k * 12
                    if (e + 12 > b.size) break
                    if (u16(e) == 0x0112) { result = u16(e + 8); break }
                }
                break
            }
            if (marker == 0xDA) break
            i += 2 + len
        }
        result
    } catch (e: Exception) { 1 }

    private fun rotate(img: BufferedImage, orientation: Int): BufferedImage {
        val (w, h) = img.width to img.height
        val tx = AffineTransform()
        val out: BufferedImage
        when (orientation) {
            3 -> { out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB); tx.translate(w.toDouble(), h.toDouble()); tx.rotate(Math.PI) }
            6 -> { out = BufferedImage(h, w, BufferedImage.TYPE_INT_RGB); tx.translate(h.toDouble(), 0.0); tx.rotate(Math.PI / 2) }
            8 -> { out = BufferedImage(h, w, BufferedImage.TYPE_INT_RGB); tx.translate(0.0, w.toDouble()); tx.rotate(-Math.PI / 2) }
            else -> return img
        }
        val g = out.createGraphics(); g.drawImage(img, tx, null); g.dispose()
        return out
    }

    /** Immagine incollata dagli appunti (es. una schermata): salvata come PNG nella cartella allegati. */
    fun savePasted(img: Image, dir: File): File? = try {
        val bi = if (img is BufferedImage) img else {
            val w = img.getWidth(null); val h = img.getHeight(null)
            if (w <= 0 || h <= 0) return null
            BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).also { val g = it.createGraphics(); g.drawImage(img, 0, 0, null); g.dispose() }
        }
        dir.mkdirs()
        val f = File(dir, "incollata_" + SimpleDateFormat("yyyyMMdd_HHmmss").format(Date()) + ".png")
        ImageIO.write(bi, "png", f)
        // tiene solo le ultime 30 immagini incollate
        dir.listFiles { x -> x.name.startsWith("incollata_") }?.sortedByDescending { it.name }?.drop(30)?.forEach { it.delete() }
        f
    } catch (e: Exception) { null }
}
