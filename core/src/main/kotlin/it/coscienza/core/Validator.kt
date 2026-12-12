package it.coscienza.core

import it.coscienza.core.Interoception.Senses

/**
 * Validatore di coerenza: allineamento all'obiettivo (radicali di 6 caratteri), contraddizioni, instabilità del ciclo.
 * Esiti: OK, WARN, DRIFT_DETECTED, ROLLBACK_REQUIRED, HUMAN_REVIEW_REQUIRED (stessi codici della versione Python).
 */
class ConsistencyValidator(private val config: AppConfig) {

    data class Metrics(
        val contradictionCount: Int,
        val goalAlignmentScore: Double,
        val loopInstability: Double
    )

    @Volatile var metrics: Metrics = Metrics(0, 1.0, 0.0)
        private set
    @Volatile var executionCounts: Int = 0
        private set

    /** Spento di default: un assistente generale non ha un unico argomento a cui ancorare le risposte. */
    private val alignmentCheck get() = config.bool("CONSISTENCY_VALIDATOR_SOGLIE.goal_alignment_check", false)
    private val maxContradictions get() = config.int("CONSISTENCY_VALIDATOR_SOGLIE.max_contradictions_allowed", 4)
    private val criticalTemp get() = config.dbl("CONSISTENCY_VALIDATOR_SOGLIE.critical_gpu_temp_escalation", 43.0)
    private val rollbackInstability get() = config.dbl("CONSISTENCY_VALIDATOR_SOGLIE.rollback_instability_trigger", 0.60)
    private val rollbackMinBound get() = config.dbl("CONSISTENCY_VALIDATOR_SOGLIE.rollback_alignment_min_bound", 0.15)
    private val driftMaxBound get() = config.dbl("CONSISTENCY_VALIDATOR_SOGLIE.drift_detected_max_bound", 0.35)

    @Synchronized
    fun evaluateStateDrift(outputText: String, activeGoal: String, body: Senses): String {
        executionCounts++
        val low = outputText.lowercase()
        val contradictionCount = CONTRADICTIONS.findAll(low).count()
        val astensione = ABSTENTION.containsMatchIn(low)

        var alignment = metrics.goalAlignmentScore
        var instability = metrics.loopInstability
        val wordCount = outputText.trim().split(WHITESPACE).count { it.isNotEmpty() }

        if (!alignmentCheck || wordCount < 15 || astensione || outputText.contains("|---|")) {
            alignment = 1.0
            instability = maxOf(0.0, instability - 0.05)
        } else {
            // confronto sui radicali (primi 6 caratteri) per tollerare le flessioni
            val stems = WORD.findAll(activeGoal).map { it.value }.filter { it.length > 3 }
                .map { it.lowercase().take(6) }.toSet()
            if (stems.isNotEmpty()) {
                val matched = stems.count { low.contains(it) }
                alignment = matched.toDouble() / stems.size
            }
            instability = if (alignment < 0.40) minOf(1.0, instability + 0.15) else maxOf(0.0, instability - 0.05)
        }
        metrics = Metrics(contradictionCount, alignment, instability)

        if (body.deviceTemperature >= criticalTemp || contradictionCount >= maxContradictions) return "HUMAN_REVIEW_REQUIRED"
        if (instability >= rollbackInstability || alignment < rollbackMinBound) return "ROLLBACK_REQUIRED"
        if (alignment >= rollbackMinBound && alignment < driftMaxBound) return "DRIFT_DETECTED"
        if (contradictionCount > 0) return "WARN"
        return "OK"
    }

    /** Usato quando il giudice LLM ritiene la risposta allineata nonostante il punteggio a radicali. */
    @Synchronized
    fun overrideAlignment(score: Double) {
        metrics = metrics.copy(goalAlignmentScore = score, loopInstability = maxOf(0.0, metrics.loopInstability - 0.05))
    }

    companion object {
        private val WORD = Regex("[\\p{L}\\p{N}_]+")
        private val WHITESPACE = Regex("\\s+")

        // frasi di astensione esplicite (non qualunque "non è/sono")
        private val ABSTENTION = Regex(
            "\\bnon ho (?:trovato|dati|informazioni|elementi)\\b|\\bnon sono (?:presenti|disponibili)\\b|" +
                "\\bnon posso (?:confermare|verificare)\\b|\\bnon risultano\\b|\\bdati insufficienti\\b|" +
                "\\bnon è possibile (?:confermare|verificare)\\b"
        )

        // "per contraddizione" è una tecnica di dimostrazione, non un errore
        private val CONTRADICTIONS = Regex("\\bincoerent[\\p{L}\\p{N}_]*|\\binconsistent[\\p{L}\\p{N}_]*|(?<!per )\\bcontraddizion[\\p{L}\\p{N}_]*|\\bmancanza dati\\b")

        private val SUGGESTION_HEADING = Regex(
            "(?i)##\\s+\\d*\\.?\\s*.*(?:query|ricerca|approfondimento|suggeriment|passi).*"
        )
        private val NEXT_HEADING = Regex("\\n##\\s+")
        private val QUOTED_ITEM = Regex(
            "(?m)(?:-\\s+[`“\"'«]|•\\s+[`“\"'«]|\\*\\s+[`“\"'«]|^>\\s+[`“\"'«]|\\d+\\.\\s+[`“\"'«])(.*?)(?:[`”\"'»])"
        )

        /** Estrae le query suggerite dalla sezione di approfondimento della risposta (se presente). */
        fun extractSuggestedQueries(outputText: String): List<String> {
            val parts = SUGGESTION_HEADING.split(outputText, 2)
            val target = if (parts.size > 1) {
                NEXT_HEADING.split(parts[1], 2)[0]
            } else {
                outputText.lines().takeLast(15).joinToString("\n")
            }
            return QUOTED_ITEM.findAll(target).map { it.groupValues[1] }.toList()
        }
    }
}
