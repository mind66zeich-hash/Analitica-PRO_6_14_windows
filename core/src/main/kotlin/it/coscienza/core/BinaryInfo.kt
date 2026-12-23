package it.coscienza.core

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Primo sguardo ai programmi compilati, senza librerie esterne: ELF (Linux, Android, ESP32), PE (Windows .exe/.dll,
 * anche .NET), Mach-O (macOS), WebAssembly e .pyc di Python. Non è una decompilazione: si ricavano architettura,
 * librerie usate, funzioni importate ed esportate, sezioni, nomi dei simboli e testi contenuti.
 */
object BinaryInfo {
    val EXT = setOf("exe", "dll", "so", "o", "ko", "elf", "axf", "dylib", "sys", "ocx", "cpl", "scr", "efi", "wasm", "pyc", "bin", "out", "node", "mui")
    const val MAX_BYTES: Long = 256L * 1024 * 1024

    enum class Kind { ELF, PE, MACHO, FAT, WASM, PYC }

    fun kind(head: ByteArray): Kind? {
        if (head.size < 8) return null
        fun u8(i: Int) = head[i].toInt() and 0xFF
        return when {
            u8(0) == 0x7F && u8(1) == 'E'.code && u8(2) == 'L'.code && u8(3) == 'F'.code -> Kind.ELF
            u8(0) == 'M'.code && u8(1) == 'Z'.code -> Kind.PE
            u8(0) == 0 && u8(1) == 'a'.code && u8(2) == 's'.code && u8(3) == 'm'.code -> Kind.WASM
            beInt(head, 0) in setOf(0xFEEDFACE.toInt(), 0xFEEDFACF.toInt()) || leInt(head, 0) in setOf(0xFEEDFACE.toInt(), 0xFEEDFACF.toInt()) -> Kind.MACHO
            beInt(head, 0) == 0xCAFEBABE.toInt() && beInt(head, 4) in 1..20 -> Kind.FAT   // con più di 20 sarebbe un .class Java
            u8(2) == 0x0D && u8(3) == 0x0A && (u8(1) == 0x0D || u8(1) == 0x0C || u8(1) == 0x0E) -> Kind.PYC
            else -> null
        }
    }

    fun kind(file: File): Kind? = try {
        file.inputStream().use { val h = ByteArray(16); val n = it.read(h); if (n < 8) null else kind(h) }
    } catch (_: Exception) { null }

    private fun beInt(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
    private fun leInt(b: ByteArray, o: Int): Int = ((b[o + 3].toInt() and 0xFF) shl 24) or ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 1].toInt() and 0xFF) shl 8) or (b[o].toInt() and 0xFF)

    /** Descrizione testuale per il modello (entro [maxChars]). Null se il file non è un formato riconosciuto. */
    fun describe(file: File, maxChars: Int = 24000): String? {
        val k = kind(file) ?: return null
        if (file.length() > MAX_BYTES) return "File troppo grande per l'analisi (${file.length() / 1024 / 1024} MB, massimo ${MAX_BYTES / 1024 / 1024} MB)."
        val bytes = file.readBytes()
        val bb = ByteBuffer.wrap(bytes)
        val body = try {
            when (k) {
                Kind.ELF -> elf(bb)
                Kind.PE -> pe(bb)
                Kind.MACHO -> macho(bb, 0)
                Kind.FAT -> fat(bb)
                Kind.WASM -> wasm(bb)
                Kind.PYC -> Pyc.describe(bytes)
            }
        } catch (e: Exception) {
            "Struttura non leggibile fino in fondo (${e.javaClass.simpleName}): forse il file è danneggiato o compresso."
        }
        val sb = StringBuilder(body.trimEnd()).append("\n")
        if (k != Kind.PYC) {
            val budget = maxChars - sb.length - 200
            if (budget > 1000) sb.append("\n").append(strings(bytes, budget, utf16 = k == Kind.PE))
        }
        if (k != Kind.PYC) sb.append("\n[Nota: è un'analisi della struttura, non il codice sorgente. Per il codice macchina servirebbe un disassemblatore/decompilatore nativo come Ghidra.]")
        return sb.toString()
    }

    // ─── testi contenuti ───

    /** Sequenze di caratteri leggibili (ASCII e, per Windows, UTF-16): prima indirizzi, percorsi e messaggi. */
    fun strings(bytes: ByteArray, maxChars: Int, minLen: Int = 5, utf16: Boolean = false): String {
        val found = LinkedHashSet<String>()
        fun scanAscii() {
            var start = -1
            for (i in 0..bytes.size) {
                val b = if (i < bytes.size) bytes[i].toInt() and 0xFF else 0
                val printable = b in 0x20..0x7E || b == 0x09
                if (printable) { if (start < 0) start = i }
                else {
                    if (start >= 0 && i - start >= minLen) found.add(String(bytes, start, minOf(i - start, 300), Charsets.ISO_8859_1))
                    start = -1
                }
                if (found.size > 20000) return
            }
        }
        fun scanUtf16() {
            var i = 0
            val sb = StringBuilder()
            while (i + 1 < bytes.size) {
                val lo = bytes[i].toInt() and 0xFF
                val hi = bytes[i + 1].toInt() and 0xFF
                if (hi == 0 && (lo in 0x20..0x7E)) sb.append(lo.toChar())
                else { if (sb.length >= minLen) found.add(sb.take(300).toString()); sb.setLength(0) }
                i += 2
                if (found.size > 25000) return
            }
        }
        scanAscii()
        if (utf16) scanUtf16()
        val junk = Regex("^[^A-Za-z]*$|^(.)\\1{3,}|^[A-Z0-9]{5,8}$|^[\\x20-\\x2D\\x3A-\\x40\\x5B\\x5D-\\x60\\x7B-\\x7E]")
        val section = Regex("^\\.[a-z_.]+$")      // nomi di sezioni (.text, .rodata…): già elencati sopra
        val clean = found.map { it.trim() }.filter { it.length >= minLen && !junk.containsMatchIn(it) && !section.matches(it) && it.count { c -> c.isLetter() } * 2 >= it.length }
        fun score(s: String): Int = when {
            s.contains("://") -> 0
            Regex("^(/|[A-Za-z]:\\\\|\\./)[\\w./\\\\-]+").containsMatchIn(s) || Regex("\\.(so|dll|json|xml|cfg|ini|txt|log|db|png|py|js)\\b").containsMatchIn(s) -> 1
            s.contains(' ') && s.count { it.isLetter() } > 8 -> 2
            s.contains('%') || s.contains("{}") -> 3
            else -> 4
        }
        val sorted = clean.distinct().sortedBy { score(it) }
        val sb = StringBuilder("Testi contenuti nel file (${clean.size}, prima indirizzi, percorsi e messaggi):\n")
        var shown = 0
        for (s in sorted) {
            if (sb.length + s.length + 3 > maxChars) break
            sb.append("  ").append(s).append('\n'); shown++
        }
        if (shown < sorted.size) sb.append("  … altri ${sorted.size - shown} non mostrati\n")
        return sb.toString()
    }

    // ─── ELF ───

    private fun elfMachine(m: Int): String = when (m) {
        3 -> "x86 (32 bit)"; 62 -> "x86-64"; 40 -> "ARM (32 bit)"; 183 -> "ARM64 (AArch64)"; 8 -> "MIPS"; 20 -> "PowerPC"; 21 -> "PowerPC64"
        243 -> "RISC-V"; 94 -> "Xtensa (ESP32/ESP8266)"; 83 -> "AVR (Arduino)"; 2 -> "SPARC"; 22 -> "IBM S/390"; 258 -> "LoongArch"; 105 -> "MSP430"
        else -> "codice macchina $m"
    }

    private fun elf(bb: ByteBuffer): String {
        val is64 = bb.get(4).toInt() == 2
        bb.order(if (bb.get(5).toInt() == 2) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
        val type = bb.getShort(16).toInt() and 0xFFFF
        val machine = bb.getShort(18).toInt() and 0xFFFF
        val entry = if (is64) bb.getLong(24) else bb.getInt(24).toLong() and 0xFFFFFFFFL
        val shoff = if (is64) bb.getLong(40) else bb.getInt(32).toLong() and 0xFFFFFFFFL
        val shentsize = bb.getShort(if (is64) 58 else 46).toInt() and 0xFFFF
        val shnum = bb.getShort(if (is64) 60 else 48).toInt() and 0xFFFF
        val shstrndx = bb.getShort(if (is64) 62 else 50).toInt() and 0xFFFF
        val sb = StringBuilder()
        val typeName = when (type) { 1 -> "file oggetto (.o)"; 2 -> "eseguibile"; 3 -> "libreria condivisa o eseguibile PIE"; 4 -> "core dump"; else -> "tipo $type" }
        sb.append("ELF ${if (is64) "64" else "32"} bit, ${elfMachine(machine)}, $typeName, punto di ingresso 0x${entry.toString(16)}\n")

        data class Sec(val name: String, val type: Int, val off: Long, val size: Long, val addr: Long, val link: Int, val entsize: Long)
        val secs = ArrayList<Sec>()
        if (shoff > 0 && shnum in 1..5000 && shoff + shnum.toLong() * shentsize <= bb.capacity()) {
            val raw = (0 until shnum).map { i ->
                val o = (shoff + i.toLong() * shentsize).toInt()
                if (is64) arrayOf(bb.getInt(o).toLong(), bb.getInt(o + 4).toLong(), bb.getLong(o + 16), bb.getLong(o + 24), bb.getLong(o + 32), bb.getInt(o + 40).toLong(), bb.getLong(o + 56))
                else arrayOf(bb.getInt(o).toLong(), bb.getInt(o + 4).toLong(), bb.getInt(o + 12).toLong() and 0xFFFFFFFFL, bb.getInt(o + 16).toLong() and 0xFFFFFFFFL,
                    bb.getInt(o + 20).toLong() and 0xFFFFFFFFL, bb.getInt(o + 24).toLong(), bb.getInt(o + 36).toLong() and 0xFFFFFFFFL)
            }
            val strOff = raw.getOrNull(shstrndx)?.get(3) ?: 0L
            for (r in raw) secs.add(Sec(cstr(bb, strOff + r[0]), r[1].toInt(), r[3], r[4], r[2], r[5].toInt(), r[6]))
        }
        if (secs.isNotEmpty()) {
            sb.append("Sezioni (${secs.size}): ").append(secs.filter { it.name.isNotEmpty() }.joinToString(", ") { "${it.name} ${human(it.size)}" }.take(1500)).append('\n')
            secs.firstOrNull { it.name == ".interp" }?.let { sb.append("Caricatore: ${cstr(bb, it.off)}\n") }
            secs.firstOrNull { it.name == ".comment" }?.let { c ->
                val txt = String(ByteArray(minOf(c.size, 400L).toInt()).also { bb.position(c.off.toInt()); bb.get(it) }, Charsets.ISO_8859_1).split('\u0000').filter { it.isNotBlank() }.distinct()
                if (txt.isNotEmpty()) sb.append("Compilatore: ${txt.joinToString("; ")}\n")
            }
            // librerie richieste (DT_NEEDED) e nome della libreria (DT_SONAME)
            secs.firstOrNull { it.type == 6 }?.let { dyn ->
                val strtab = secs.getOrNull(dyn.link)
                val needed = ArrayList<String>()
                var soname: String? = null
                val ent = if (is64) 16 else 8
                var o = dyn.off
                while (o + ent <= dyn.off + dyn.size && strtab != null) {
                    val tag = if (is64) bb.getLong(o.toInt()) else bb.getInt(o.toInt()).toLong()
                    val v = if (is64) bb.getLong(o.toInt() + 8) else bb.getInt(o.toInt() + 4).toLong() and 0xFFFFFFFFL
                    if (tag == 0L) break
                    if (tag == 1L) needed.add(cstr(bb, strtab.off + v))
                    if (tag == 14L) soname = cstr(bb, strtab.off + v)
                    o += ent
                }
                soname?.let { sb.append("Nome della libreria: $it\n") }
                if (needed.isNotEmpty()) sb.append("Librerie usate: ${needed.joinToString(", ")}\n")
            }
            // simboli: .dynsym (sempre presente nelle librerie) e .symtab (se il file non è «strippato»)
            fun symbols(sec: Sec): Pair<List<String>, List<String>> {
                val strtab = secs.getOrNull(sec.link) ?: return emptyList<String>() to emptyList()
                val ent = if (is64) 24 else 16
                val defined = ArrayList<String>()
                val undefined = ArrayList<String>()
                val n = (sec.size / ent).toInt().coerceAtMost(200000)
                for (i in 1 until n) {
                    val o = (sec.off + i.toLong() * ent).toInt()
                    val nameOff = bb.getInt(o).toLong() and 0xFFFFFFFFL
                    val info = (bb.get(o + if (is64) 4 else 12).toInt() and 0xFF)
                    val shndx = bb.getShort(o + if (is64) 6 else 14).toInt() and 0xFFFF
                    val typ = info and 0xF
                    val bind = info shr 4
                    if (typ != 2 && !(typ == 0 && shndx == 0)) continue        // solo funzioni (e simboli esterni non tipizzati)
                    val name = cstr(bb, strtab.off + nameOff)
                    if (name.isEmpty()) continue
                    if (shndx == 0) undefined.add(name) else if (bind == 1 || bind == 2 || sec.type == 2) defined.add(name)
                }
                return defined.distinct() to undefined.distinct()
            }
            val dynsym = secs.firstOrNull { it.type == 11 }
            val symtab = secs.firstOrNull { it.type == 2 }
            dynsym?.let { s ->
                val (def, und) = symbols(s)
                if (und.isNotEmpty()) sb.append("Funzioni importate (${und.size}): ${demangleList(und).joinToString(", ").take(3000)}\n")
                if (def.isNotEmpty()) sb.append("Funzioni esportate (${def.size}): ${demangleList(def).joinToString(", ").take(3000)}\n")
            }
            if (symtab != null) {
                val (def, _) = symbols(symtab)
                sb.append("Simboli di debug presenti (file non «strippato»): ${def.size} funzioni definite: ${demangleList(def).joinToString(", ").take(4000)}\n")
            } else sb.append("Senza tabella dei simboli (file «strippato»): i nomi delle funzioni interne non ci sono.\n")
            if (secs.any { it.name.startsWith(".debug_") }) sb.append("Contiene informazioni di debug DWARF (righe e nomi delle variabili).\n")
            if (secs.any { it.name == ".gopclntab" || it.name == ".go.buildinfo" }) sb.append("Linguaggio: Go.\n")
            if (secs.any { it.name.contains("rust", true) }) sb.append("Probabile linguaggio: Rust.\n")
        }
        return sb.toString()
    }

    /** I nomi C++ «mangled» (_Z…) restano come sono, ma si segnalano; quelli Rust (_R / _ZN…E) idem. */
    private fun demangleList(names: List<String>): List<String> = names.take(400)

    private fun cstr(bb: ByteBuffer, off: Long, max: Int = 512): String {
        if (off < 0 || off >= bb.capacity()) return ""
        val o = off.toInt()
        var e = o
        while (e < bb.capacity() && e - o < max && bb.get(e).toInt() != 0) e++
        val arr = ByteArray(e - o)
        for (i in arr.indices) arr[i] = bb.get(o + i)
        return String(arr, Charsets.UTF_8)
    }

    private fun human(n: Long): String = when {
        n >= 1024 * 1024 -> "${n / 1024 / 1024} MB"
        n >= 1024 -> "${n / 1024} KB"
        else -> "$n B"
    }

    // ─── PE (Windows) ───

    private fun pe(bb: ByteBuffer): String {
        bb.order(ByteOrder.LITTLE_ENDIAN)
        val peOff = bb.getInt(0x3C)
        if (peOff <= 0 || peOff + 24 > bb.capacity() || bb.getInt(peOff) != 0x00004550) return "File MZ (DOS) senza intestazione PE: vecchio programma DOS.\n"
        val machine = bb.getShort(peOff + 4).toInt() and 0xFFFF
        val nsec = bb.getShort(peOff + 6).toInt() and 0xFFFF
        val stamp = bb.getInt(peOff + 8).toLong() and 0xFFFFFFFFL
        val optSize = bb.getShort(peOff + 20).toInt() and 0xFFFF
        val chars = bb.getShort(peOff + 22).toInt() and 0xFFFF
        val opt = peOff + 24
        val magic = bb.getShort(opt).toInt() and 0xFFFF
        val pe32plus = magic == 0x20B
        val subsystem = bb.getShort(opt + 68).toInt() and 0xFFFF
        val ddOff = opt + if (pe32plus) 112 else 96
        val ndd = bb.getInt(opt + if (pe32plus) 108 else 92).coerceIn(0, 16)
        fun dd(i: Int): Pair<Long, Long> = if (i < ndd) (bb.getInt(ddOff + i * 8).toLong() and 0xFFFFFFFFL) to (bb.getInt(ddOff + i * 8 + 4).toLong() and 0xFFFFFFFFL) else 0L to 0L

        data class Sec(val name: String, val va: Long, val vsize: Long, val raw: Long, val rsize: Long)
        val secOff = opt + optSize
        val secs = (0 until minOf(nsec, 96)).map { i ->
            val o = secOff + i * 40
            val nb = ByteArray(8); for (k in 0 until 8) nb[k] = bb.get(o + k)
            Sec(String(nb, Charsets.ISO_8859_1).trimEnd('\u0000'), bb.getInt(o + 12).toLong() and 0xFFFFFFFFL, bb.getInt(o + 8).toLong() and 0xFFFFFFFFL,
                bb.getInt(o + 20).toLong() and 0xFFFFFFFFL, bb.getInt(o + 16).toLong() and 0xFFFFFFFFL)
        }
        fun rva(r: Long): Long {
            val s = secs.firstOrNull { r >= it.va && r < it.va + maxOf(it.vsize, it.rsize) } ?: return if (r < bb.capacity()) r else -1
            return r - s.va + s.raw
        }
        val mach = when (machine) { 0x14C -> "x86 (32 bit)"; 0x8664 -> "x86-64"; 0xAA64 -> "ARM64"; 0x1C4 -> "ARM (32 bit)"; 0x200 -> "Itanium"; else -> "macchina 0x${machine.toString(16)}" }
        val kind = if (chars and 0x2000 != 0) "libreria DLL" else "programma"
        val sub = when (subsystem) { 2 -> "con finestre (GUI)"; 3 -> "a console"; 1 -> "driver"; 10, 11, 12 -> "EFI"; else -> "sottosistema $subsystem" }
        val date = if (stamp in 631152000L..4102444800L) java.time.Instant.ofEpochSecond(stamp).toString().take(10) else "non indicata"
        val sb = StringBuilder("Windows PE ${if (pe32plus) "64" else "32"} bit, $mach, $kind $sub, data di compilazione $date\n")
        sb.append("Sezioni: ${secs.joinToString(", ") { "${it.name} ${human(it.rsize)}" }}\n")
        if (secs.any { it.name.startsWith("UPX") }) sb.append("Compresso con UPX: il contenuto vero è compresso (decomprimilo con «upx -d» per un'analisi completa).\n")

        // importazioni
        val (impRva, _) = dd(1)
        if (impRva != 0L) {
            val lines = ArrayList<String>()
            var d = rva(impRva)
            var count = 0
            while (d > 0 && d + 20 <= bb.capacity() && count < 300) {
                val ilt = bb.getInt(d.toInt()).toLong() and 0xFFFFFFFFL
                val nameRva = bb.getInt(d.toInt() + 12).toLong() and 0xFFFFFFFFL
                val iat = bb.getInt(d.toInt() + 16).toLong() and 0xFFFFFFFFL
                if (nameRva == 0L) break
                val dll = cstr(bb, rva(nameRva))
                val funcs = ArrayList<String>()
                var t = rva(if (ilt != 0L) ilt else iat)
                val step = if (pe32plus) 8 else 4
                while (t > 0 && t + step <= bb.capacity() && funcs.size < 400) {
                    val v = if (pe32plus) bb.getLong(t.toInt()) else bb.getInt(t.toInt()).toLong() and 0xFFFFFFFFL
                    if (v == 0L) break
                    val byOrdinal = if (pe32plus) v < 0 else (v and 0x80000000L) != 0L
                    funcs.add(if (byOrdinal) "#${v and 0xFFFF}" else cstr(bb, rva(v and 0x7FFFFFFFL) + 2))
                    t += step
                }
                lines.add("$dll (${funcs.size}): ${funcs.joinToString(", ").take(700)}")
                d += 20; count++
            }
            if (lines.isNotEmpty()) sb.append("Funzioni importate, per libreria:\n").append(lines.joinToString("\n") { "  $it" }).append('\n')
        }
        // esportazioni
        val (expRva, _) = dd(0)
        if (expRva != 0L) {
            val e = rva(expRva).toInt()
            if (e > 0 && e + 40 <= bb.capacity()) {
                val dllName = cstr(bb, rva(bb.getInt(e + 12).toLong() and 0xFFFFFFFFL))
                val nNames = bb.getInt(e + 24).coerceIn(0, 20000)
                val namesRva = rva(bb.getInt(e + 32).toLong() and 0xFFFFFFFFL)
                val names = (0 until nNames).mapNotNull { i ->
                    val p = namesRva + i * 4L
                    if (p + 4 > bb.capacity()) null else cstr(bb, rva(bb.getInt(p.toInt()).toLong() and 0xFFFFFFFFL))
                }
                sb.append("Funzioni esportate da «$dllName» (${names.size}): ${names.take(500).joinToString(", ").take(4000)}\n")
            }
        }
        // risorse: solo la presenza (icone, finestre, versione)
        if (dd(2).first != 0L) sb.append("Contiene risorse (icone, finestre, informazioni di versione).\n")
        // .NET
        val (clrRva, _) = dd(14)
        if (clrRva != 0L) sb.append(dotNet(bb, rva(clrRva)) { rva(it) })
        return sb.toString()
    }

    /** Assembly .NET: versione del runtime e nomi di tipi e metodi (heap #Strings dei metadati). */
    private fun dotNet(bb: ByteBuffer, cli: Long, rva: (Long) -> Long): String {
        val sb = StringBuilder("Assembly .NET (C#, VB.NET o F#): il codice è in IL, non in codice macchina.\n")
        try {
            val mdRva = bb.getInt(cli.toInt() + 8).toLong() and 0xFFFFFFFFL
            val md = rva(mdRva).toInt()
            if (bb.getInt(md) != 0x424A5342) return sb.toString()
            val verLen = bb.getInt(md + 12)
            val ver = cstr(bb, md + 16L, verLen)
            sb.append("Runtime: $ver\n")
            var p = md + 16 + verLen + 2
            val nStreams = bb.getShort(p).toInt() and 0xFFFF
            p += 2
            for (s in 0 until minOf(nStreams, 10)) {
                val off = bb.getInt(p); val size = bb.getInt(p + 4)
                val name = cstr(bb, p + 8L, 32)
                p += 8 + ((name.length + 4) and 3.inv())
                if (name == "#Strings") {
                    val names = LinkedHashSet<String>()
                    var q = md + off
                    val end = md + off + size
                    while (q < end && names.size < 6000) {
                        var e = q
                        while (e < end && bb.get(e).toInt() != 0) e++
                        if (e > q) {
                            val arr = ByteArray(e - q); for (i in arr.indices) arr[i] = bb.get(q + i)
                            val n = String(arr, Charsets.UTF_8)
                            if (n.length > 1 && !n.startsWith("<") && !n.contains("__")) names.add(n)
                        }
                        q = e + 1
                    }
                    val sys = setOf("System", "mscorlib", "Object", "String", "Int32", "Void", "Boolean", "Console", "Exception", "Attribute")
                    sb.append("Nomi di tipi, metodi e campi (${names.size}): ${names.filter { it !in sys }.joinToString(", ").take(6000)}\n")
                }
            }
        } catch (_: Exception) {}
        sb.append("Per il codice C# completo serve un decompilatore .NET (ILSpy, dnSpy): qui ci sono i nomi, non il codice.\n")
        return sb.toString()
    }

    // ─── Mach-O (macOS, iOS) ───

    private fun fat(bb: ByteBuffer): String {
        bb.order(ByteOrder.BIG_ENDIAN)
        val n = bb.getInt(4)
        val sb = StringBuilder("Mach-O universale (più architetture): $n\n")
        val first = bb.getInt(8 + 8)
        if (first in 1 until bb.capacity()) sb.append(macho(bb, first))
        return sb.toString()
    }

    private fun macho(bb: ByteBuffer, base: Int): String {
        val m = bb.order(ByteOrder.BIG_ENDIAN).getInt(base)
        if (m == 0xCFFAEDFE.toInt() || m == 0xCEFAEDFE.toInt()) bb.order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.getInt(base)
        val is64 = magic == 0xFEEDFACF.toInt()
        val cpu = bb.getInt(base + 4)
        val ftype = bb.getInt(base + 12)
        val ncmds = bb.getInt(base + 16)
        val cpuName = when (cpu) { 7 -> "x86"; 0x01000007 -> "x86-64"; 12 -> "ARM"; 0x0100000C -> "ARM64 (Apple Silicon/iOS)"; else -> "cpu $cpu" }
        val typeName = when (ftype) { 1 -> "file oggetto"; 2 -> "eseguibile"; 6 -> "libreria dinamica (.dylib)"; 8 -> "bundle"; else -> "tipo $ftype" }
        val sb = StringBuilder("Mach-O ${if (is64) "64" else "32"} bit, $cpuName, $typeName\n")
        var p = base + if (is64) 32 else 28
        val libs = ArrayList<String>()
        val segs = ArrayList<String>()
        var symInfo: IntArray? = null
        for (i in 0 until minOf(ncmds, 2000)) {
            if (p + 8 > bb.capacity()) break
            val cmd = bb.getInt(p)
            val size = bb.getInt(p + 4)
            when (cmd) {
                0xC, 0x80000018.toInt(), 0x8000001F.toInt(), 0xD -> libs.add(cstr(bb, (p + bb.getInt(p + 8)).toLong()))
                0x1, 0x19 -> segs.add(cstr(bb, (p + 8).toLong(), 16))
                0x2 -> symInfo = intArrayOf(bb.getInt(p + 8), bb.getInt(p + 12), bb.getInt(p + 16), bb.getInt(p + 20))
            }
            if (size <= 0) break
            p += size
        }
        if (segs.isNotEmpty()) sb.append("Segmenti: ${segs.joinToString(", ")}\n")
        if (libs.isNotEmpty()) sb.append("Librerie usate: ${libs.joinToString(", ")}\n")
        symInfo?.let { (symoff, nsyms, stroff, _) ->
            val ent = if (is64) 16 else 12
            val def = ArrayList<String>(); val und = ArrayList<String>()
            for (i in 0 until minOf(nsyms, 100000)) {
                val o = base + symoff + i * ent
                if (o + ent > bb.capacity()) break
                val strx = bb.getInt(o)
                val type = bb.get(o + 4).toInt() and 0xFF
                if (type and 0xE0 != 0) continue          // simboli di debug (stab)
                val name = cstr(bb, (base + stroff + strx).toLong())
                if (name.isEmpty()) continue
                if (type and 0x0E == 0) und.add(name) else if (type and 0x01 != 0) def.add(name)
            }
            if (und.isNotEmpty()) sb.append("Funzioni importate (${und.size}): ${und.take(400).joinToString(", ").take(3000)}\n")
            if (def.isNotEmpty()) sb.append("Simboli definiti (${def.size}): ${def.take(400).joinToString(", ").take(3000)}\n")
        }
        return sb.toString()
    }

    // ─── WebAssembly ───

    private fun wasm(bb: ByteBuffer): String {
        bb.order(ByteOrder.LITTLE_ENDIAN)
        var p = 8
        fun leb(): Long { var r = 0L; var s = 0; while (true) { val b = bb.get(p++).toInt() and 0xFF; r = r or ((b and 0x7F).toLong() shl s); if (b and 0x80 == 0) return r; s += 7 } }
        fun name(): String { val n = leb().toInt(); val a = ByteArray(n); for (i in 0 until n) a[i] = bb.get(p + i); p += n; return String(a, Charsets.UTF_8) }
        val kinds = arrayOf("funzione", "tabella", "memoria", "globale", "tag")
        val imports = ArrayList<String>(); val exports = ArrayList<String>()
        var funcs = 0; var custom = ArrayList<String>(); val fnNames = ArrayList<String>()
        while (p < bb.capacity()) {
            val id = bb.get(p++).toInt() and 0xFF
            val size = leb().toInt()
            val end = p + size
            when (id) {
                0 -> { val n = name(); custom.add(n)
                    if (n == "name") {          // nomi delle funzioni (se il modulo non li ha tolti)
                        while (p < end) { val sub = bb.get(p++).toInt(); val sz = leb().toInt(); val subEnd = p + sz
                            if (sub == 1) { val cnt = leb().toInt(); repeat(minOf(cnt, 3000)) { leb(); fnNames.add(name()) } }
                            p = subEnd }
                    } }
                2 -> { val n = leb().toInt(); repeat(minOf(n, 5000)) { val mod = name(); val f = name(); val k = bb.get(p++).toInt()
                    when (k) { 0 -> leb(); 1 -> { p++; val fl = leb(); leb(); if (fl and 1L != 0L) leb() }; 2 -> { val fl = leb(); leb(); if (fl and 1L != 0L) leb() }; 3 -> { p += 2 }; 4 -> { p++; leb() } }
                    imports.add("$mod.$f (${kinds.getOrElse(k) { "?" }})") } }
                3 -> funcs = leb().toInt()
                7 -> { val n = leb().toInt(); repeat(minOf(n, 5000)) { val f = name(); val k = bb.get(p++).toInt(); leb(); exports.add("$f (${kinds.getOrElse(k) { "?" }})") } }
            }
            p = end
        }
        val sb = StringBuilder("WebAssembly (versione ${bb.getInt(4)}): $funcs funzioni proprie\n")
        if (imports.isNotEmpty()) sb.append("Importa (${imports.size}): ${imports.joinToString(", ").take(4000)}\n")
        if (exports.isNotEmpty()) sb.append("Esporta (${exports.size}): ${exports.joinToString(", ").take(4000)}\n")
        if (fnNames.isNotEmpty()) sb.append("Nomi delle funzioni (${fnNames.size}): ${fnNames.joinToString(", ").take(5000)}\n")
        if (custom.isNotEmpty()) sb.append("Sezioni personalizzate: ${custom.distinct().joinToString(", ")}\n")
        return sb.toString()
    }
}

/**
 * File .pyc di Python: versione, e dalla struttura «marshal» le funzioni e le classi con la riga d'origine,
 * i nomi usati e i testi costanti. Non ricostruisce il codice (serve un decompilatore esterno come pycdc).
 */
object Pyc {
    fun version(magic: Int): String = when (magic) {
        in 3360..3379 -> "3.6"; in 3390..3399 -> "3.7"; in 3400..3419 -> "3.8"; in 3420..3429 -> "3.9"; in 3430..3449 -> "3.10"
        in 3450..3499 -> "3.11"; in 3500..3549 -> "3.12"; in 3550..3599 -> "3.13"; in 3600..3699 -> "3.14"; in 3700..3799 -> "3.15"
        in 20000..62211 -> "2.x"; else -> "sconosciuta ($magic)"
    }

    private class Code(val name: String, val qual: String, val line: Int, val names: List<String>, val consts: List<Any?>, val args: List<String>)

    fun describe(bytes: ByteArray): String {
        val magic = (bytes[0].toInt() and 0xFF) or ((bytes[1].toInt() and 0xFF) shl 8)
        val ver = version(magic)
        val sb = StringBuilder("Python compilato (.pyc), versione $ver\n")
        val minor = ver.substringAfter("3.", "").toIntOrNull()
        if (minor == null || minor < 8) {
            sb.append("Versione non gestita dal lettore della struttura: ecco i testi contenuti.\n")
            sb.append(BinaryInfo.strings(bytes, 12000))
            return sb.toString()
        }
        val m = Marshal(bytes, 16, minor)
        val root = try { m.read() } catch (e: Exception) { null }
        if (root !is Code) {
            sb.append("Struttura non leggibile: ecco i testi contenuti.\n").append(BinaryInfo.strings(bytes, 12000))
            return sb.toString()
        }
        val lines = ArrayList<String>()
        val strings = LinkedHashSet<String>()
        fun walk(c: Code, depth: Int) {
            val subs = c.consts.filterIsInstance<Code>()
            c.consts.filterIsInstance<String>().filter { it.length >= 3 }.forEach { strings.add(it) }
            if (depth > 0) {
                val kind = if (c.names.contains("__module__") && c.names.contains("__qualname__")) "class" else "def"
                if (!c.name.startsWith("<")) lines.add("  ".repeat(depth - 1) + "$kind ${c.name}(${c.args.joinToString(", ")})  [riga ${c.line}]" +
                    (if (c.names.isNotEmpty() && kind == "def") "  usa: ${c.names.filter { it != "__name__" }.take(25).joinToString(", ")}" else ""))
            }
            subs.forEach { walk(it, depth + 1) }
        }
        walk(root, 0)
        sb.append("File d'origine: ${root.qual.ifEmpty { "?" }}\n")
        sb.append("Nomi usati a livello di modulo (import, funzioni, variabili): ${root.names.take(80).joinToString(", ")}\n")
        if (lines.isNotEmpty()) sb.append("Funzioni e classi (${lines.size}):\n").append(lines.joinToString("\n").take(14000)).append('\n')
        if (strings.isNotEmpty()) sb.append("Testi costanti: ${strings.filter { !it.startsWith("<") }.take(200).joinToString(" | ") { Text.truncate(it.replace('\n', ' '), 120) }.take(6000)}\n")
        sb.append("[Questa è la struttura, non il codice: per ricostruire il sorgente serve un decompilatore esterno come pycdc o decompyle3.]\n")
        return sb.toString()
    }

    /** Lettore del formato marshal (solo ciò che serve per gli oggetti codice). */
    private class Marshal(val b: ByteArray, var p: Int, val minor: Int) {
        val refs = ArrayList<Any?>()
        fun u8(): Int = b[p++].toInt() and 0xFF
        fun i32(): Int { val v = (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or ((b[p + 2].toInt() and 0xFF) shl 16) or ((b[p + 3].toInt() and 0xFF) shl 24); p += 4; return v }
        fun bytes(n: Int): ByteArray { val a = b.copyOfRange(p, p + n); p += n; return a }

        fun read(): Any? {
            val code = u8()
            val flag = code and 0x80 != 0
            val type = (code and 0x7F).toChar()
            var idx = -1
            if (flag && type !in "0NFTS.") { idx = refs.size; refs.add(null) }
            val v: Any? = when (type) {
                '0' -> null; 'N' -> null; 'F' -> false; 'T' -> true; 'S' -> "StopIteration"; '.' -> "..."
                'i' -> i32()
                'l' -> { val n = i32(); p += Math.abs(n) * 2; "<int lungo>" }
                'g' -> { p += 8; "<float>" }
                'y' -> { p += 16; "<complex>" }
                'f' -> { val n = u8(); p += n; "<float>" }
                'x' -> { val n = u8(); p += n * 2; "<complex>" }
                's' -> { val n = i32(); bytes(n); "<bytes>" }
                't', 'u', 'a', 'A' -> { val n = i32(); String(bytes(n), Charsets.UTF_8) }
                'z', 'Z' -> { val n = u8(); String(bytes(n), Charsets.ISO_8859_1) }
                'r' -> refs.getOrNull(i32())
                '(', '[', '<', '>' -> { val n = i32(); (0 until n).map { read() } }
                ')' -> { val n = u8(); (0 until n).map { read() } }
                '{' -> { val out = ArrayList<Any?>(); while (true) { if (b[p].toInt().toChar() == '0') { p++; break }; read(); read() }; out }
                'c' -> code()
                else -> throw IllegalStateException("tipo marshal '$type'")
            }
            if (idx >= 0) refs[idx] = v
            return v
        }

        @Suppress("UNCHECKED_CAST")
        private fun code(): Code {
            val argc = i32(); i32(); val kwonly = i32()
            if (minor < 11) i32()        // nlocals
            i32(); i32()                 // stacksize, flags
            read()                       // bytecode
            val consts = (read() as? List<Any?>) ?: emptyList()
            val names = (read() as? List<Any?>)?.filterIsInstance<String>() ?: emptyList()
            val vars: List<String>
            if (minor < 11) {
                vars = (read() as? List<Any?>)?.filterIsInstance<String>() ?: emptyList()
                read(); read()           // freevars, cellvars
            } else {
                vars = (read() as? List<Any?>)?.filterIsInstance<String>() ?: emptyList()
                read()                   // localspluskinds
            }
            val filename = read() as? String ?: ""
            val name = read() as? String ?: ""
            val qual = if (minor >= 11) read() as? String ?: name else name
            val line = i32()
            read()                       // lnotab / linetable
            if (minor >= 11) read()      // exceptiontable
            val args = vars.take(argc + kwonly)
            return Code(name, if (filename.isNotEmpty()) filename else qual, line, names, consts, args)
        }
    }
}
