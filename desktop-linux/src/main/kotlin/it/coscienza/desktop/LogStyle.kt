package it.coscienza.desktop

import java.awt.Color

/** Categoria di una riga del registro: decide il colore. Le emoji restano nel testo. */
enum class LogKind(val label: String, val fg: Color) {
    WEB("Ricerca web", Color(0x00, 0x7C, 0x89)),
    MODEL("Chiamata modello", Color(0x1F, 0x4E, 0xD8)),
    MEMORY("Memoria", Color(0x7B, 0x2D, 0x9E)),
    SLEEP("Sleep / consolidamento", Color(0xB0, 0x1E, 0x8C)),
    COMMIT("Commit", Color(0x1B, 0x8A, 0x3A)),
    TX("Transazione", Color(0x6B, 0x72, 0x80)),
    ROLLBACK("Rollback / abort", Color(0xD0, 0x4A, 0x0A)),
    VALIDATOR("Validatore", Color(0x80, 0x80, 0x00)),
    CYCLE("Ciclo", Color(0x45, 0x5A, 0x7A)),
    DMN("Rete di default / endogeno", Color(0x3F, 0x3F, 0xA8)),
    FALLBACK("Ripiego modello", Color(0x8B, 0x5A, 0x2B)),
    PLAIN("Altro", Color(0x22, 0x22, 0x22)),
    WARN("Avviso", Color(0x7A, 0x4A, 0x00)),
    ERROR("Errore", Color(0xB0, 0x00, 0x20))
}

data class StyledLine(val time: String, val level: Char, val text: String, val kind: LogKind) {
    val bold get() = level != 'I'
    val background: Color? get() = when (level) { 'W' -> Color(0xFF, 0xF4, 0xC2); 'E' -> Color(0xFF, 0xD6, 0xD6); else -> null }
}

object LogStyle {
    private val LINE = Regex("^(\\d\\d:\\d\\d:\\d\\d) ([IWE]) (.*)$", RegexOption.DOT_MATCHES_ALL)

    fun parse(line: String): StyledLine {
        val m = LINE.matchEntire(line) ?: return StyledLine("", 'I', line, classify(line, 'I'))
        val level = m.groupValues[2][0]
        return StyledLine(m.groupValues[1], level, m.groupValues[3], classify(m.groupValues[3], level))
    }

    fun classify(text: String, level: Char): LogKind {
        val t = text.lowercase()
        return when {
            level == 'E' -> LogKind.ERROR
            level == 'W' -> LogKind.WARN
            "tx commit" in t -> LogKind.COMMIT
            "rollback" in t || "tx abort" in t || "abort" in t -> LogKind.ROLLBACK
            "tx begin" in t -> LogKind.TX
            "duckduckgo" in t || "web forager" in t || "ricorsione" in t || "investigation" in t || "rss" in t -> LogKind.WEB
            "sleep" in t || "consolidamento" in t || "pruning" in t -> LogKind.SLEEP
            "risonanza" in t || "[memoria]" in t || "ltm" in t || "deduplicazione" in t -> LogKind.MEMORY
            "validator" in t || "giudice" in t -> LogKind.VALIDATOR
            "start loop cycle" in t -> LogKind.CYCLE
            "dmn" in t || "endogen" in t || "default mode" in t -> LogKind.DMN
            "consumo token" in t || "token in" in t || " ms" in t && "[" in t -> LogKind.MODEL
            "fallback" in t || "ripiego" in t -> LogKind.FALLBACK
            else -> LogKind.PLAIN
        }
    }
}
