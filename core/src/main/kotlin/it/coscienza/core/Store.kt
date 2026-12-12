package it.coscienza.core

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.ZoneId

/** Un ricordo della memoria a lungo termine: i 13 campi canonici della versione Python più due campi di uso/accesso. */
data class MemoryRecord(
    val id: String,
    val timestamp: String,
    val sourceAgent: String,
    val layer: String,
    val content: String,
    var confidence: Double = 1.0,
    val ttl: Long = 86400L * 30,
    var supersededBy: String? = null,
    val validationStatus: String = "VERIFIED",
    val contextHash: String = "",
    val criticality: Double = 1.0,
    val goalId: String = "",
    val taskId: String = "",
    var lastAccessMs: Long = 0L,
    var accessCount: Int = 0,
    var consolidated: Boolean = false
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "id" to id, "timestamp" to timestamp, "source_agent" to sourceAgent, "layer" to layer,
        "content" to content, "confidence" to confidence, "ttl" to ttl, "superseded_by" to supersededBy,
        "validation_status" to validationStatus, "context_hash" to contextHash, "criticality" to criticality,
        "goal_id" to goalId, "task_id" to taskId, "last_access_ms" to lastAccessMs, "access_count" to accessCount,
        "consolidated" to consolidated
    )

    fun createdMs(): Long = try {
        LocalDateTime.parse(timestamp).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    } catch (e: Exception) {
        0L
    }

    companion object {
        /** Accetta sia i nostri record sia quelli del payload Python (campi mancanti → valori predefiniti). */
        fun fromMap(m: Map<String, Any?>): MemoryRecord? {
            val id = m["id"].jStr() ?: return null
            val content = m["content"].jStr() ?: return null
            return MemoryRecord(
                id = id,
                timestamp = m["timestamp"].jStr() ?: Text.isoNow(),
                sourceAgent = m["source_agent"].jStr() ?: "import",
                layer = m["layer"].jStr() ?: "semantic",
                content = content,
                confidence = m["confidence"].jDouble() ?: 1.0,
                ttl = m["ttl"].jLong() ?: (86400L * 30),
                supersededBy = m["superseded_by"].jStr(),
                validationStatus = m["validation_status"].jStr() ?: "VERIFIED",
                contextHash = m["context_hash"].jStr() ?: Text.stableHash(content),
                criticality = m["criticality"].jDouble() ?: 1.0,
                goalId = m["goal_id"].jStr() ?: "",
                taskId = m["task_id"].jStr() ?: "",
                lastAccessMs = m["last_access_ms"].jLong() ?: 0L,
                accessCount = m["access_count"].jInt() ?: 0,
                consolidated = m["consolidated"].jBool() ?: false
            )
        }
    }
}

class StateSnapshot(
    val records: List<MemoryRecord>,
    val vectors: List<FloatArray>,
    val meta: Map<String, Any?>,
    val dim: Int
)

class LoadedState(val snapshot: StateSnapshot?, val source: String, val warnings: List<String>)

/**
 * Archivio dello stato: un unico file binario con payload JSON + matrice float32 + CRC32,
 * sostituito con un'unica rinomina atomica. L'ultima generazione valida resta in <file>.bak.
 *
 * Formato (little endian): "CSN1", versione, dim, righe, lunghezzaJson, json UTF-8, righe*dim float32, CRC32 di tutto il precedente.
 */
class StateStore(val file: File) {
    private val backup = File(file.path + ".bak")
    private val tmp = File(file.path + ".tmp")

    fun save(snapshot: StateSnapshot) {
        val rows = snapshot.records.size
        require(snapshot.vectors.size == rows) { "Righe e record disallineati: ${snapshot.vectors.size} vs $rows" }
        val dim = snapshot.dim
        for (v in snapshot.vectors) require(v.size == dim) { "Vettore di dimensione ${v.size}, attesa $dim" }

        val jsonBytes = Json.stringify(
            linkedMapOf("meta" to snapshot.meta, "records" to snapshot.records.map { it.toMap() })
        ).toByteArray(Charsets.UTF_8)

        val total = 20 + jsonBytes.size + rows * dim * 4 + 4
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(MAGIC)
        buf.putInt(1)
        buf.putInt(dim)
        buf.putInt(rows)
        buf.putInt(jsonBytes.size)
        buf.put(jsonBytes)
        for (v in snapshot.vectors) for (x in v) buf.putFloat(x)
        val crc = crc32(buf.array(), 0, total - 4)
        buf.putInt(crc.toInt())

        file.parentFile?.mkdirs()
        FileOutputStream(tmp).use { out ->
            out.write(buf.array(), 0, total)
            out.flush()
            out.fd.sync()
        }
        if (file.exists()) {
            Files.copy(file.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun load(): LoadedState {
        val warnings = ArrayList<String>()
        if (!file.exists() && !backup.exists()) return LoadedState(null, "none", warnings)
        if (file.exists()) {
            val r = tryRead(file)
            if (r.first != null) return LoadedState(r.first, "main", warnings)
            warnings.add("File di stato principale non valido (${r.second}).")
        }
        if (backup.exists()) {
            val r = tryRead(backup)
            if (r.first != null) {
                warnings.add("Ripristinata l'ultima generazione valida dal backup.")
                return LoadedState(r.first, "backup", warnings)
            }
            warnings.add("Anche il backup non è valido (${r.second}).")
        }
        return LoadedState(null, "corrupt", warnings)
    }

    private fun tryRead(f: File): Pair<StateSnapshot?, String> {
        return try {
            val bytes = f.readBytes()
            if (bytes.size < 24) return Pair(null, "file troppo corto")
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4)
            buf.get(magic)
            if (!magic.contentEquals(MAGIC)) return Pair(null, "intestazione errata")
            val version = buf.int
            if (version != 1) return Pair(null, "versione $version non supportata")
            val dim = buf.int
            val rows = buf.int
            val jsonLen = buf.int
            if (dim <= 0 || rows < 0 || jsonLen < 0) return Pair(null, "intestazione incoerente")
            val expected = 20L + jsonLen + rows.toLong() * dim * 4 + 4
            if (expected != bytes.size.toLong()) return Pair(null, "lunghezza attesa $expected, trovata ${bytes.size}")
            val storedCrc = ByteBuffer.wrap(bytes, bytes.size - 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
            val actualCrc = crc32(bytes, 0, bytes.size - 4)
            if (storedCrc != actualCrc) return Pair(null, "CRC non corrispondente")
            val json = String(bytes, 20, jsonLen, Charsets.UTF_8)
            val root = Json.parse(json).jMap() ?: return Pair(null, "JSON non valido")
            val records = root["records"].jList()?.mapNotNull { it.jMap()?.let { m -> MemoryRecord.fromMap(m) } }
                ?: return Pair(null, "record mancanti")
            if (records.size != rows) return Pair(null, "record ${records.size} ≠ righe $rows")
            buf.position(20 + jsonLen)
            val vectors = ArrayList<FloatArray>(rows)
            for (r in 0 until rows) {
                val v = FloatArray(dim)
                for (i in 0 until dim) v[i] = buf.float
                vectors.add(v)
            }
            Pair(StateSnapshot(records, vectors, root["meta"].jMap() ?: emptyMap(), dim), "")
        } catch (e: Exception) {
            Pair(null, e.message ?: e.javaClass.simpleName)
        }
    }

    companion object {
        private val MAGIC = byteArrayOf('C'.code.toByte(), 'S'.code.toByte(), 'N'.code.toByte(), '1'.code.toByte())
    }
}
