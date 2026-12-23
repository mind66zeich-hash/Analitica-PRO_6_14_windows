package it.coscienza.core

import java.io.File

/**
 * Mappa del codice di un progetto: classi e funzioni di ogni file con il numero di riga, e per un nome
 * dove è definito e dove viene usato (con la funzione che lo usa: «chi chiama chi»).
 * Riconoscimento con espressioni regolari: veloce e senza librerie, adatto anche a migliaia di file decompilati.
 */
class CodeMap(private val project: Project) {
    data class Decl(val file: String, val line: Int, val kind: String, val name: String, val indent: Int)

    @Volatile private var cache: Pair<List<Project.Entry>, List<Decl>>? = null

    fun decls(): List<Decl> {
        val files = project.files
        cache?.let { if (it.first === files) return it.second }
        val out = ArrayList<Decl>()
        for (e in files) {
            val lang = langOf(e.rel) ?: continue
            if (e.size > 3_000_000) continue
            val text = readText(File(project.root, e.rel)) ?: continue
            out.addAll(scan(e.rel, text, lang))
        }
        cache = files to out
        return out
    }

    private fun readText(f: File): String? = try {
        val b = f.readBytes()
        if (FileReading.looksBinary(b)) null else FileReading.decode(b)
    } catch (_: Exception) { null }

    /** Mappa testuale (eventualmente solo una cartella o un file), entro [maxChars]. */
    fun render(filter: String = "", maxChars: Int = 12000): String {
        val f = filter.trim().trim('/', '"', '«', '»', '`').replace('\\', '/')
        val all = decls().filter { f.isEmpty() || it.file == f || it.file.startsWith("$f/") || it.file.contains(f, ignoreCase = true) }
        if (all.isEmpty()) return if (f.isEmpty()) "Nessuna classe o funzione riconosciuta nel progetto." else "Nessuna classe o funzione in «$f»."
        val byFile = all.groupBy { it.file }
        val sb = StringBuilder("Mappa del codice${if (f.isNotEmpty()) " di «$f»" else ""}: ${byFile.size} file, ${all.size} dichiarazioni (numero di riga tra parentesi)\n")
        var shown = 0
        for ((file, list) in byFile) {
            val line = StringBuilder(file).append(": ")
            line.append(list.joinToString(", ") { (if (it.indent > 0) "·" else "") + "${it.kind} ${it.name}(${it.line})" })
            val l = Text.truncate(line.toString(), 900)
            if (sb.length + l.length > maxChars) {
                sb.append("… altri ${byFile.size - shown} file: chiedi «MAPPA: cartella» per una parte sola\n"); break
            }
            sb.append(l).append('\n'); shown++
        }
        return sb.toString().trimEnd()
    }

    /** Dove è definito [symbol] e dove viene usato, con la funzione che contiene ogni uso. */
    fun where(symbol: String, maxHits: Int = 60): String {
        val name = symbol.trim().trim('"', '«', '»', '`', '(', ')').substringAfterLast('.').substringAfterLast("::")
        if (name.isEmpty() || !name.all { it.isLetterOrDigit() || it == '_' || it == '$' }) return "Nome non valido: «$symbol»."
        val all = decls()
        val defs = all.filter { it.name == name }
        val defKeys = defs.map { it.file to it.line }.toSet()
        val byFile = all.groupBy { it.file }
        val word = Regex("(?<![\\w$])${Regex.escape(name)}(?![\\w$])")
        val uses = ArrayList<String>()
        val callers = LinkedHashMap<String, Int>()
        var total = 0
        for (e in project.files) {
            if (langOf(e.rel) == null && !e.rel.endsWith(".xml") || e.size > 3_000_000) continue
            val text = readText(File(project.root, e.rel)) ?: continue
            if (!text.contains(name)) continue
            val decls = byFile[e.rel].orEmpty()
            for ((i, l) in text.split('\n').withIndex()) {
                if (!word.containsMatchIn(l)) continue
                if ((e.rel to i + 1) in defKeys) continue
                val t = l.trim()
                if (t.startsWith("import ") || t.startsWith("package ") || t.startsWith("from ") && t.contains(" import ")) continue
                total++
                val ind = l.length - l.trimStart().length
                // la funzione che contiene l'uso: l'ultima dichiarata prima, con un rientro minore della riga
                val owner = decls.lastOrNull { it.line < i + 1 && it.indent < ind }
                val ownerName = owner?.let { "${it.kind} ${it.name}" } ?: "livello del file"
                callers.merge("${e.rel} → $ownerName", 1, Int::plus)
                if (uses.size < maxHits) uses.add("${e.rel}:${i + 1} [$ownerName]: ${Text.truncate(t, 160)}")
            }
        }
        val sb = StringBuilder()
        if (defs.isEmpty()) sb.append("«$name»: nessuna definizione trovata nel progetto (forse viene da una libreria).\n")
        else sb.append("«$name» definito in: ").append(defs.joinToString("; ") { "${it.file}:${it.line} (${it.kind})" }).append('\n')
        if (total == 0) sb.append("Nessun uso trovato.")
        else {
            sb.append("Usato $total volte. Chi lo usa: ").append(callers.entries.take(40).joinToString("; ") { "${it.key}" + if (it.value > 1) " ×${it.value}" else "" }).append('\n')
            sb.append(uses.joinToString("\n"))
            if (total > uses.size) sb.append("\n… altri ${total - uses.size} usi non mostrati")
        }
        return sb.toString().trimEnd()
    }

    companion object {
        private val EXT_LANG = mapOf(
            "kt" to "kotlin", "kts" to "kotlin", "java" to "java", "py" to "python", "pyw" to "python",
            "js" to "js", "mjs" to "js", "cjs" to "js", "jsx" to "js", "ts" to "js", "tsx" to "js", "html" to "js", "htm" to "js", "vue" to "js", "svelte" to "js",
            "c" to "c", "h" to "c", "cpp" to "c", "cc" to "c", "cxx" to "c", "hpp" to "c", "hh" to "c", "ino" to "c",
            "cs" to "java", "go" to "go", "rs" to "rust", "swift" to "swift", "dart" to "java", "gd" to "gdscript", "lua" to "lua", "php" to "php", "rb" to "ruby", "smali" to "smali"
        )

        fun langOf(path: String): String? = EXT_LANG[path.substringAfterLast('.', "").lowercase()]

        private val CONTROL = setOf("if", "for", "while", "switch", "catch", "return", "new", "else", "do", "try", "synchronized", "when", "throw", "elif", "with", "assert", "typeof", "await", "yield", "sizeof", "case", "function")

        private fun r(s: String) = Regex(s)
        private val RULES: Map<String, List<Pair<String, Regex>>> = mapOf(
            "kotlin" to listOf(
                "class" to r("^\\s*(?:(?:public|private|internal|protected|open|abstract|sealed|data|enum|inner|annotation|value|inline|expect|actual)\\s+)*(?:class|interface)\\s+([A-Za-z_][\\w]*)"),
                "object" to r("^\\s*(?:(?:public|private|internal|protected|data|companion)\\s+)*object\\s+([A-Za-z_][\\w]*)"),
                "fun" to r("^\\s*(?:(?:public|private|internal|protected|open|abstract|override|suspend|inline|operator|infix|tailrec|external|final|actual|expect)\\s+)*fun\\s+(?:<[^>]*>\\s*)?(?:[\\w.<>?, ]+\\.)?`?([A-Za-z_][\\w]*)`?\\s*\\(")
            ),
            "java" to listOf(
                "class" to r("^\\s*(?:(?:public|private|protected|static|final|abstract|sealed|non-sealed|strictfp|internal|partial|readonly|unsafe)\\s+)*(?:class|interface|enum|record|struct|@interface)\\s+([A-Za-z_][\\w]*)"),
                "metodo" to r("^\\s*(?:@\\w+(?:\\([^)]*\\))?\\s+)*(?:(?:public|private|protected|static|final|abstract|synchronized|native|default|strictfp|override|virtual|async|internal|sealed|extern|unsafe|new)\\s+)*(?:<[^>]+>\\s+)?[\\w.<>\\[\\],?]+(?:\\s*<[^>]*>)?\\s+([A-Za-z_][\\w]*)\\s*\\([^;]*$")
            ),
            "python" to listOf(
                "class" to r("^\\s*class\\s+([A-Za-z_]\\w*)"),
                "def" to r("^\\s*(?:async\\s+)?def\\s+([A-Za-z_]\\w*)")
            ),
            "js" to listOf(
                "class" to r("^\\s*(?:export\\s+)?(?:default\\s+)?(?:abstract\\s+)?class\\s+([A-Za-z_$][\\w$]*)"),
                "function" to r("(?:^|[\\s;(=,:])(?:async\\s+)?function\\s*\\*?\\s*([A-Za-z_$][\\w$]*)\\s*\\("),
                "function" to r("^\\s*(?:export\\s+)?(?:const|let|var)\\s+([A-Za-z_$][\\w$]*)\\s*=\\s*(?:async\\s*)?(?:function\\b|\\([^)]*\\)\\s*=>|[A-Za-z_$][\\w$]*\\s*=>)"),
                "metodo" to r("^\\s+(?:(?:static|async|get|set|public|private|protected|override)\\s+)*\\*?([A-Za-z_$#][\\w$]*)\\s*\\([^)]*\\)\\s*(?::\\s*[^{]+)?\\{\\s*$"),
                "metodo" to r("^\\s*([A-Za-z_$][\\w$]*)\\s*:\\s*(?:async\\s*)?(?:function\\b|\\([^)]*\\)\\s*=>)")
            ),
            "c" to listOf(
                "class" to r("^\\s*(?:typedef\\s+)?(?:class|struct|union|enum(?:\\s+class)?|namespace)\\s+([A-Za-z_]\\w*)\\s*(?::[^{;]*)?\\{?\\s*$"),
                "funzione" to r("^(?:[A-Za-z_][\\w:<>,*&\\s]*?[\\s*&]+)?((?:[A-Za-z_]\\w*::)*~?[A-Za-z_]\\w*)\\s*\\([^;]*\\)\\s*(?:const)?\\s*(?:noexcept)?\\s*(?:override)?\\s*\\{?\\s*$")
            ),
            "go" to listOf(
                "type" to r("^type\\s+([A-Za-z_]\\w*)\\s+(?:struct|interface)"),
                "func" to r("^func\\s+(?:\\([^)]*\\)\\s*)?([A-Za-z_]\\w*)\\s*[\\[(]")
            ),
            "rust" to listOf(
                "struct" to r("^\\s*(?:pub(?:\\([^)]*\\))?\\s+)?(?:struct|enum|trait|union)\\s+([A-Za-z_]\\w*)"),
                "impl" to r("^\\s*impl(?:<[^>]*>)?\\s+(?:[\\w:<>, ]+\\s+for\\s+)?([A-Za-z_]\\w*)"),
                "fn" to r("^\\s*(?:pub(?:\\([^)]*\\))?\\s+)?(?:const\\s+)?(?:async\\s+)?(?:unsafe\\s+)?(?:extern\\s+\"[^\"]*\"\\s+)?fn\\s+([A-Za-z_]\\w*)")
            ),
            "swift" to listOf(
                "class" to r("^\\s*(?:(?:public|private|internal|open|final|fileprivate)\\s+)*(?:class|struct|enum|protocol|extension|actor)\\s+([A-Za-z_]\\w*)"),
                "func" to r("^\\s*(?:(?:public|private|internal|open|final|static|override|mutating|fileprivate|class)\\s+)*func\\s+([A-Za-z_]\\w*)")
            ),
            "gdscript" to listOf(
                "class" to r("^\\s*(?:class_name|class)\\s+([A-Za-z_]\\w*)"),
                "func" to r("^\\s*(?:static\\s+)?func\\s+([A-Za-z_]\\w*)"),
                "signal" to r("^\\s*signal\\s+([A-Za-z_]\\w*)")
            ),
            "lua" to listOf("function" to r("^\\s*(?:local\\s+)?function\\s+([A-Za-z_][\\w.:]*)"), "function" to r("^\\s*(?:local\\s+)?([A-Za-z_][\\w.]*)\\s*=\\s*function\\b")),
            "php" to listOf("class" to r("^\\s*(?:abstract\\s+|final\\s+)?(?:class|interface|trait)\\s+([A-Za-z_]\\w*)"),
                "function" to r("^\\s*(?:(?:public|private|protected|static|abstract|final)\\s+)*function\\s+&?([A-Za-z_]\\w*)")),
            "ruby" to listOf("class" to r("^\\s*(?:class|module)\\s+([A-Z][\\w:]*)"), "def" to r("^\\s*def\\s+(?:self\\.)?([A-Za-z_]\\w*[?!=]?)")),
            "smali" to listOf("class" to r("^\\.class\\s+.*L([\\w/$]+);"), "metodo" to r("^\\.method\\s+.*?([\\w<>$]+)\\("))
        )

        fun scan(rel: String, text: String, lang: String): List<Decl> {
            val rules = RULES[lang] ?: return emptyList()
            val out = ArrayList<Decl>()
            var inBlockComment = false
            for ((i, raw) in text.split('\n').withIndex()) {
                if (raw.length > 2000) continue                     // righe minificate: si saltano
                val line = raw.trimEnd('\r')
                val t = line.trim()
                if (lang != "python" && lang != "ruby" && lang != "gdscript" && lang != "lua") {
                    if (inBlockComment) { if (t.contains("*/")) inBlockComment = false; continue }
                    if (t.startsWith("/*") && !t.contains("*/")) { inBlockComment = true; continue }
                    if (t.startsWith("//") || t.startsWith("*")) continue
                } else if (t.startsWith("#") || t.startsWith("--")) continue
                for ((kind, re) in rules) {
                    val m = re.find(line) ?: continue
                    val name = m.groupValues[1].substringAfterLast("::")
                    if (name.isEmpty() || name in CONTROL) continue
                    if ((kind == "metodo" || kind == "funzione") && (t.endsWith(";") || t.startsWith("return ") || t.contains(" = new ") || t.startsWith("else"))) continue
                    if (lang == "c" && kind == "funzione" && line.isNotEmpty() && line[0].isWhitespace()) continue   // in C solo a inizio riga
                    val indent = line.length - line.trimStart().length
                    out.add(Decl(rel, i + 1, kind, name, indent))
                    break
                }
            }
            return out
        }
    }
}
