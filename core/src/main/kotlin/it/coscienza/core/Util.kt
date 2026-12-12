package it.coscienza.core

import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

interface Clock {
    fun nowMs(): Long
}

object RealClock : Clock {
    override fun nowMs(): Long = System.currentTimeMillis()
}

/** Log del nucleo: l'app aggancia qui il proprio buffer; i test possono catturare i messaggi. */
object CoreLog {
    @Volatile
    var sink: (level: String, message: String) -> Unit = { level, msg -> println("[$level] $msg") }

    fun i(msg: String) = sink("INFO", msg)
    fun w(msg: String) = sink("WARN", msg)
    fun e(msg: String) = sink("ERROR", msg)
}

object Text {
    val MESI_IT = listOf(
        "gennaio", "febbraio", "marzo", "aprile", "maggio", "giugno",
        "luglio", "agosto", "settembre", "ottobre", "novembre", "dicembre"
    )

    private val QUERY_PREFIX = Regex("(?i)^[\\s\\-\\[\\]]*cerca\\b\\s*:?\\s*")
    private val SENTENCE_SPLIT = Regex("(?<=[.!?])\\s")
    private val THINK_BLOCK = Regex("(?is)<think>.*?</think>")

    /** Rimuove il tag di innesco e il prefisso 'cerca:'; tiene solo la prima frase (max 200 caratteri). */
    fun cleanSearchQuery(text: String): String {
        var t = text.replace("[INNESCO ENDOGENO]", "").trim()
        t = QUERY_PREFIX.replaceFirst(t, "")
        t = SENTENCE_SPLIT.split(t, 2)[0]
        t = t.trim().trimEnd('.', '!', '?').trim()
        return if (t.length > 200) t.substring(0, 200) else t
    }

    fun sha256Hex(text: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(String.format("%02x", b.toInt() and 0xff))
        return sb.toString()
    }

    /** Hash stabile tra esecuzioni (16 caratteri esadecimali). */
    fun stableHash(text: String): String = sha256Hex(text).substring(0, 16)

    fun truncate(text: String, limit: Int): String =
        if (text.length <= limit) text else text.substring(0, limit) + " […]"

    /** Stima prudente dei token (italiano e LaTeX: circa 3 caratteri per token). */
    fun estimateTokens(text: String): Int = (text.length + 2) / 3

    fun stripThink(text: String): String = THINK_BLOCK.replace(text, "").trim()

    private val ID_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSSSSS")
    fun nodeId(now: LocalDateTime = LocalDateTime.now()): String = "node_" + now.format(ID_FORMAT)
    fun isoNow(now: LocalDateTime = LocalDateTime.now()): String = now.toString()

    fun dateIt(now: LocalDateTime = LocalDateTime.now()): String =
        "${now.dayOfMonth} ${MESI_IT[now.monthValue - 1]} ${now.year}"
}

/** Impronta stabile a 32 bit per riconoscere file corrotti. */
fun crc32(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset): Long {
    val c = java.util.zip.CRC32()
    c.update(bytes, offset, length)
    return c.value
}
