package it.coscienza.core

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * Registro eventi append-only a righe JSON. Ogni riga porta "prev" (impronta della riga precedente) e "h"
 * (impronta propria): una modifica o cancellazione di una riga si rileva con verify().
 */
class EventLog(private val file: File) {
    data class ChainReport(val valid: Boolean, val entries: Int, val firstBadLine: Int?)

    @Volatile var lastHash: String = GENESIS
        private set
    @Volatile var lastLsn: Long = 0
        private set

    init {
        file.parentFile?.mkdirs()
        if (file.exists() && file.length() > 0) {
            for (m in readAll()) {
                m["lsn"].jLong()?.let { if (it > lastLsn) lastLsn = it }
                m["h"].jStr()?.let { lastHash = it }
            }
            // se l'ultima riga è stata troncata da un arresto improvviso, la isola con un a capo
            val raf = java.io.RandomAccessFile(file, "r")
            val needNewline = raf.use { r ->
                r.seek(r.length() - 1)
                r.read() != '\n'.code
            }
            if (needNewline) FileOutputStream(file, true).use { it.write('\n'.code); it.fd.sync() }
        }
        CoreLog.i("📜 [EVENT SOURCING] Registro LSN agganciato. Ultimo identificatore stabile: $lastLsn")
    }

    @Synchronized
    fun append(entry: LinkedHashMap<String, Any?>) {
        entry["prev"] = lastHash
        val body = Json.stringify(entry)
        val h = Text.sha256Hex(body).substring(0, 16)
        entry["h"] = h
        val line = Json.stringify(entry) + "\n"
        FileOutputStream(file, true).use { out ->
            out.write(line.toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        lastHash = h
        entry["lsn"].jLong()?.let { if (it > lastLsn) lastLsn = it }
    }

    fun readAll(): List<Map<String, Any?>> {
        if (!file.exists()) return emptyList()
        val out = ArrayList<Map<String, Any?>>()
        for (line in file.readLines(Charsets.UTF_8)) {
            if (line.isBlank()) continue
            val m = Json.parseOrNull(line).jMap() ?: continue
            out.add(m)
        }
        return out
    }

    fun verify(): ChainReport {
        if (!file.exists()) return ChainReport(true, 0, null)
        var prev: String? = null
        var count = 0
        var lineNo = 0
        for (line in file.readLines(Charsets.UTF_8)) {
            lineNo++
            if (line.isBlank()) continue
            val m = Json.parseOrNull(line).jMap()
            if (m == null) return ChainReport(false, count, lineNo)
            val h = m["h"].jStr() ?: continue // righe senza impronta (formato precedente): non verificabili
            val body = LinkedHashMap(m)
            body.remove("h")
            val expected = Text.sha256Hex(Json.stringify(body)).substring(0, 16)
            if (expected != h) return ChainReport(false, count, lineNo)
            if (prev != null && m["prev"].jStr() != prev) return ChainReport(false, count, lineNo)
            prev = h
            count++
        }
        return ChainReport(true, count, null)
    }

    companion object {
        const val GENESIS = "0000000000000000"
    }
}

/** Una modifica registrata nella transazione (con l'immagine precedente per poterla annullare). */
data class ModLog(
    val lsn: Long,
    val action: String, // INSERT | DELETE
    val layer: String,
    val recordId: String,
    val content: String,
    val matrixIndex: Int,
    val beforeRecord: Map<String, Any?>? = null,
    val beforeVector: String? = null
)

data class TxOutcome(val committed: Boolean, val recoveryMs: Long, val reason: String = "")
data class RecoveryReport(val undone: Int, val latencyMs: Long)

object VectorCodec {
    fun encode(v: FloatArray): String {
        val buf = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (x in v) buf.putFloat(x)
        return Base64.getEncoder().encodeToString(buf.array())
    }

    fun decode(s: String): FloatArray {
        val bytes = Base64.getDecoder().decode(s)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(bytes.size / 4)
        for (i in out.indices) out[i] = buf.float
        return out
    }
}

/**
 * Gestore transazionale con numeri di sequenza (LSN) crescenti.
 * - ogni interazione apre una transazione: START, MODIFY_RECORD*, poi COMMIT oppure ABORT;
 * - l'UNDO scorre le modifiche a LSN decrescente e le annulla per identificativo (non per indice di riga);
 * - all'avvio recoverOrphans() annulla le transazioni rimaste senza COMMIT né ABORT (arresto improvviso).
 */
class LsnTransactionManager(val log: EventLog, private val clock: Clock = RealClock) {
    @Volatile var currentLsn: Long = log.lastLsn
        private set
    @Volatile var activeTransactionId: String? = null
        private set
    val transactionLogs = ArrayList<ModLog>()

    private val recent = ArrayDeque<TxOutcome>()
    var commits = 0
        private set
    var aborts = 0
        private set
    var rollbacks = 0
        private set

    init {
        // storico recente dal registro, per l'indice di affidabilità
        val terminal = log.readAll().filter {
            val t = it["type"].jStr()
            t == "COMMIT_TRANSACTION" || t == "ABORT_TRANSACTION"
        }
        for (m in terminal.takeLast(MAX_RECENT)) {
            val md = m["metadata"].jMap()
            recent.addLast(TxOutcome(m["type"].jStr() == "COMMIT_TRANSACTION", md?.get("recovery_ms").jLong() ?: 0L, md?.get("reason").jStr() ?: ""))
        }
    }

    fun recentOutcomes(): List<TxOutcome> = recent.toList()

    private fun remember(o: TxOutcome) {
        recent.addLast(o)
        while (recent.size > MAX_RECENT) recent.removeFirst()
    }

    private fun entry(type: String, txId: String?, extra: Map<String, Any?> = emptyMap()): LinkedHashMap<String, Any?> {
        currentLsn += 1
        val e = LinkedHashMap<String, Any?>()
        e["lsn"] = currentLsn
        e["timestamp"] = Text.isoNow()
        e["tx_id"] = txId
        e["type"] = type
        e.putAll(extra)
        return e
    }

    fun beginTransaction(cycleId: Int, activeGoal: String): String {
        if (activeTransactionId != null) {
            abortTransaction("NUOVA_TRANSAZIONE_SOVRAPPOSTA")
        }
        val txId = "tx_${cycleId}_${currentLsn + 1}"
        activeTransactionId = txId
        transactionLogs.clear()
        log.append(entry("START_TRANSACTION", txId, mapOf("metadata" to mapOf("cycle" to cycleId, "goal" to activeGoal.take(40)))))
        CoreLog.i("🔒 [TX BEGIN] Transazione '$txId' registrata sotto LSN: $currentLsn")
        return txId
    }

    fun logModification(
        action: String, layer: String, recordId: String, content: String, matrixIndex: Int,
        beforeRecord: Map<String, Any?>? = null, beforeVector: FloatArray? = null
    ) {
        val txId = activeTransactionId ?: return
        val extra = LinkedHashMap<String, Any?>()
        extra["layer"] = layer
        extra["record_id"] = recordId
        extra["action"] = action
        extra["content"] = content
        extra["matrix_index"] = matrixIndex
        if (beforeRecord != null) extra["before_record"] = beforeRecord
        if (beforeVector != null) extra["before_vector"] = VectorCodec.encode(beforeVector)
        val e = entry("MODIFY_RECORD", txId, extra)
        log.append(e)
        transactionLogs.add(
            ModLog(currentLsn, action, layer, recordId, content, matrixIndex, beforeRecord,
                beforeVector?.let { VectorCodec.encode(it) })
        )
    }

    fun commitTransaction() {
        val txId = activeTransactionId ?: return
        log.append(entry("COMMIT_TRANSACTION", txId, mapOf("metadata" to mapOf("status" to "SUCCESS"))))
        CoreLog.i("✨ [TX COMMIT] Transazione '$txId' completata (LSN: $currentLsn).")
        commits++
        remember(TxOutcome(true, 0L))
        activeTransactionId = null
        transactionLogs.clear()
    }

    /** Chiude la transazione con ABORT senza toccare i dati (nessuna modifica da annullare). */
    fun abortTransaction(reason: String, recoveryMs: Long = 0L) {
        val txId = activeTransactionId ?: return
        log.append(entry("ABORT_TRANSACTION", txId, mapOf("metadata" to mapOf("reason" to reason, "recovery_ms" to recoveryMs))))
        CoreLog.i("🛑 [TX ABORT] Transazione '$txId' chiusa ($reason).")
        aborts++
        remember(TxOutcome(false, recoveryMs, reason))
        activeTransactionId = null
        transactionLogs.clear()
    }

    /** UNDO delle modifiche della transazione attiva, poi ABORT. */
    fun executeRecoveryLoop(memory: StratifiedContextMemory, reason: String = "VALIDATION_FAILED_OR_DRIFT"): RecoveryReport {
        val txId = activeTransactionId
        if (txId == null) {
            CoreLog.i("🌿 [RECOVERY] Nessuna transazione attiva da ripristinare.")
            return RecoveryReport(0, 0)
        }
        val started = clock.nowMs()
        var undone = 0
        if (transactionLogs.isNotEmpty()) {
            CoreLog.w("🚨 [RECOVERY CORE] Fase di UNDO per '$txId' (modifiche da annullare: ${transactionLogs.size}).")
            undone = undoAll(transactionLogs.sortedByDescending { it.lsn }, memory)
            rollbacks++
        }
        val latency = clock.nowMs() - started
        abortTransaction(reason, latency)
        return RecoveryReport(undone, latency)
    }

    /** All'avvio: annulla le transazioni con START ma senza COMMIT/ABORT e le chiude con ABORT. */
    fun recoverOrphans(memory: StratifiedContextMemory): List<String> {
        val entries = log.readAll()
        val closed = HashSet<String>()
        val started = LinkedHashMap<String, Boolean>()
        val mods = HashMap<String, MutableList<ModLog>>()
        for (m in entries) {
            val tx = m["tx_id"].jStr() ?: continue
            when (m["type"].jStr()) {
                "START_TRANSACTION" -> started[tx] = true
                "COMMIT_TRANSACTION", "ABORT_TRANSACTION" -> closed.add(tx)
                "MODIFY_RECORD" -> mods.getOrPut(tx) { ArrayList() }.add(
                    ModLog(
                        lsn = m["lsn"].jLong() ?: 0L,
                        action = m["action"].jStr() ?: "INSERT",
                        layer = m["layer"].jStr() ?: "",
                        recordId = m["record_id"].jStr() ?: "",
                        content = m["content"].jStr() ?: "",
                        matrixIndex = m["matrix_index"].jInt() ?: 0,
                        beforeRecord = m["before_record"].jMap(),
                        beforeVector = m["before_vector"].jStr()
                    )
                )
            }
        }
        val recovered = ArrayList<String>()
        for (tx in started.keys) {
            if (tx in closed) continue
            val list = mods[tx].orEmpty().sortedByDescending { it.lsn }
            val t0 = clock.nowMs()
            CoreLog.w("🚨 [BOOT RECOVERY] Transazione orfana '$tx' (${list.size} modifiche).")
            undoAll(list, memory)
            val e = entry("ABORT_TRANSACTION", tx, mapOf("metadata" to mapOf("reason" to "BOOT_RECOVERY", "recovery_ms" to (clock.nowMs() - t0))))
            log.append(e)
            aborts++
            remember(TxOutcome(false, clock.nowMs() - t0, "BOOT_RECOVERY"))
            recovered.add(tx)
        }
        return recovered
    }

    private fun undoAll(sortedDesc: List<ModLog>, memory: StratifiedContextMemory): Int {
        var undone = 0
        for (m in sortedDesc) {
            when (m.action) {
                "INSERT" -> {
                    CoreLog.i("⏪ [UNDO LSN ${m.lsn}] Rimozione nodo '${m.recordId}' dal livello '${m.layer}'.")
                    if (memory.removeByIds(setOf(m.recordId)) > 0) undone++
                }
                "DELETE" -> {
                    val rec = m.beforeRecord?.let { MemoryRecord.fromMap(it) }
                    val vec = m.beforeVector?.let { VectorCodec.decode(it) }
                    if (rec != null && vec != null && !memory.contains(rec.id)) {
                        CoreLog.i("⏪ [UNDO LSN ${m.lsn}] Ripristino nodo '${rec.id}' eliminato.")
                        memory.insertRestored(rec, vec, m.matrixIndex)
                        undone++
                    }
                }
            }
        }
        try {
            memory.persist()
        } catch (e: Exception) {
            CoreLog.e("🚨 [FAIL-CRITICAL] Impossibile consolidare il rollback fisico sul disco: ${e.message}")
        }
        return undone
    }

    companion object {
        const val MAX_RECENT = 200
    }
}
