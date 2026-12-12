package it.coscienza.core

/**
 * JSON minimale, senza dipendenze, identico su JVM e Android.
 * Tipi prodotti da parse(): null, Boolean, Long, Double, String, List<Any?>, Map<String, Any?> (ordine di inserimento).
 */
object Json {
    class JsonException(message: String) : RuntimeException(message)

    private const val MAX_DEPTH = 200

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.skipWs()
        val v = p.readValue(0)
        p.skipWs()
        if (p.pos != text.length) throw JsonException("Dati dopo la fine del JSON alla posizione ${p.pos}")
        return v
    }

    fun parseOrNull(text: String): Any? = try { parse(text) } catch (e: JsonException) { null }

    fun stringify(value: Any?, pretty: Boolean = false): String {
        val sb = StringBuilder()
        write(sb, value, pretty, 0)
        return sb.toString()
    }

    private fun write(sb: StringBuilder, v: Any?, pretty: Boolean, depth: Int) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (v) "true" else "false")
            is Int, is Long, is Short, is Byte -> sb.append(v.toString())
            is Float -> writeDouble(sb, v.toDouble())
            is Double -> writeDouble(sb, v)
            is Number -> writeDouble(sb, v.toDouble())
            is String -> writeString(sb, v)
            is Map<*, *> -> {
                if (v.isEmpty()) { sb.append("{}"); return }
                sb.append('{')
                var first = true
                for ((k, value) in v) {
                    if (!first) sb.append(',')
                    first = false
                    if (pretty) newline(sb, depth + 1)
                    writeString(sb, k.toString())
                    sb.append(if (pretty) ": " else ":")
                    write(sb, value, pretty, depth + 1)
                }
                if (pretty) newline(sb, depth)
                sb.append('}')
            }
            is Iterable<*> -> {
                val items = v.toList()
                if (items.isEmpty()) { sb.append("[]"); return }
                sb.append('[')
                var first = true
                for (value in items) {
                    if (!first) sb.append(',')
                    first = false
                    if (pretty) newline(sb, depth + 1)
                    write(sb, value, pretty, depth + 1)
                }
                if (pretty) newline(sb, depth)
                sb.append(']')
            }
            else -> writeString(sb, v.toString())
        }
    }

    private fun newline(sb: StringBuilder, depth: Int) {
        sb.append('\n')
        repeat(depth) { sb.append("  ") }
    }

    private fun writeDouble(sb: StringBuilder, d: Double) {
        if (d.isNaN() || d.isInfinite()) sb.append("null") else sb.append(d.toString())
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch < ' ') {
                    sb.append("\\u").append(String.format("%04x", ch.code))
                } else sb.append(ch)
            }
        }
        sb.append('"')
    }

    private class Parser(val s: String) {
        var pos = 0

        fun skipWs() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\n' || s[pos] == '\r' || s[pos] == '\t')) pos++
        }

        fun readValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) throw JsonException("JSON troppo annidato")
            if (pos >= s.length) throw JsonException("JSON incompleto")
            return when (val c = s[pos]) {
                '{' -> readObject(depth)
                '[' -> readArray(depth)
                '"' -> readString()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c in '0'..'9') readNumber() else throw JsonException("Carattere inatteso '$c' alla posizione $pos")
            }
        }

        private fun literal(word: String, value: Any?): Any? {
            if (!s.startsWith(word, pos)) throw JsonException("Valore non valido alla posizione $pos")
            pos += word.length
            return value
        }

        private fun readObject(depth: Int): Map<String, Any?> {
            val map = LinkedHashMap<String, Any?>()
            pos++ // {
            skipWs()
            if (pos < s.length && s[pos] == '}') { pos++; return map }
            while (true) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') throw JsonException("Chiave attesa alla posizione $pos")
                val key = readString()
                skipWs()
                if (pos >= s.length || s[pos] != ':') throw JsonException("':' atteso alla posizione $pos")
                pos++
                skipWs()
                map[key] = readValue(depth + 1)
                skipWs()
                if (pos >= s.length) throw JsonException("Oggetto non chiuso")
                if (s[pos] == ',') { pos++; continue }
                if (s[pos] == '}') { pos++; return map }
                throw JsonException("',' o '}' attesi alla posizione $pos")
            }
        }

        private fun readArray(depth: Int): List<Any?> {
            val list = ArrayList<Any?>()
            pos++ // [
            skipWs()
            if (pos < s.length && s[pos] == ']') { pos++; return list }
            while (true) {
                skipWs()
                list.add(readValue(depth + 1))
                skipWs()
                if (pos >= s.length) throw JsonException("Array non chiuso")
                if (s[pos] == ',') { pos++; continue }
                if (s[pos] == ']') { pos++; return list }
                throw JsonException("',' o ']' attesi alla posizione $pos")
            }
        }

        private fun readString(): String {
            pos++ // "
            val sb = StringBuilder()
            while (true) {
                if (pos >= s.length) throw JsonException("Stringa non chiusa")
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) throw JsonException("Escape incompleto")
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw JsonException("Escape unicode incompleto")
                                val hex = s.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: throw JsonException("Escape unicode non valido: $hex")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw JsonException("Escape sconosciuto \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        private fun readNumber(): Any {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && s[pos] in '0'..'9') pos++
            var isDouble = false
            if (pos < s.length && s[pos] == '.') {
                isDouble = true
                pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isDouble = true
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            val token = s.substring(start, pos)
            if (token == "-" || token.isEmpty()) throw JsonException("Numero non valido alla posizione $start")
            return if (isDouble) {
                token.toDoubleOrNull() ?: throw JsonException("Numero non valido: $token")
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull() ?: throw JsonException("Numero non valido: $token")
            }
        }
    }
}

// ─── Accessori tipizzati ───
@Suppress("UNCHECKED_CAST")
fun Any?.jMap(): Map<String, Any?>? = this as? Map<String, Any?>

@Suppress("UNCHECKED_CAST")
fun Any?.jList(): List<Any?>? = this as? List<Any?>

fun Any?.jStr(): String? = this as? String
fun Any?.jDouble(): Double? = (this as? Number)?.toDouble()
fun Any?.jLong(): Long? = (this as? Number)?.toLong()
fun Any?.jInt(): Int? = (this as? Number)?.toInt()
fun Any?.jBool(): Boolean? = this as? Boolean
