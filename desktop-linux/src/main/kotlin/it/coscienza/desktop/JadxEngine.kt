package it.coscienza.desktop

import it.coscienza.core.AppConfig
import it.coscienza.core.DecompileResult
import it.coscienza.core.DecompilerEngine
import jadx.api.JadxArgs
import jadx.api.JadxDecompiler
import jadx.api.JavaClass
import jadx.api.ResourceType
import jadx.api.impl.NoOpCodeCache
import java.io.File

/** Decompilatore di APK, DEX, JAR, AAR e .class con jadx (incluso nel programma, licenza Apache 2.0). */
class JadxEngine(private val config: AppConfig) : DecompilerEngine {

    private fun args(file: File, outDir: File?): JadxArgs = JadxArgs().apply {
        setInputFile(file)
        if (outDir != null) setOutDir(outDir)
        setCodeCache(NoOpCodeCache())
        setShowInconsistentCode(true)              // il codice non del tutto decompilato si vede comunque (segnato da commenti)
        setDeobfuscationOn(config.bool("FILES.deobfuscate", false))
        setThreadsCount(maxOf(1, Runtime.getRuntime().availableProcessors() / 2))
    }

    override fun summary(file: File, maxChars: Int): String {
        JadxDecompiler(args(file, null)).use { jadx ->
            jadx.load()
            val classes = jadx.classes
            val sb = StringBuilder()
            val manifest = jadx.resources.firstOrNull { it.type == ResourceType.MANIFEST }
            val manifestText = manifest?.let { r -> try { r.loadContent().text.codeStr } catch (_: Exception) { null } }
            val appPkg = manifestText?.let { Regex("package=\"([\\w.]+)\"").find(it)?.groupValues?.get(1) }
            val own = classes.filter { isOwn(it.fullName, appPkg) }
            val libs = classes.size - own.size
            sb.append("${classes.size} classi")
            if (libs > 0) sb.append(" (${own.size} del programma, $libs di librerie: ${topLibraries(classes, appPkg)})")
            sb.append(".\n")
            if (manifestText != null) sb.append("\n[AndroidManifest.xml]\n").append(manifestText.take(minOf(6000, maxChars / 4)).trimEnd()).append("\n")
            val packages = own.groupBy { it.`package` }.toSortedMap()
            if (packages.isNotEmpty()) {
                sb.append("\n[Pacchetti e classi del programma]\n")
                for ((pkg, list) in packages) {
                    val named = list.filter { !it.name.contains('$') }      // senza le classi sintetiche delle lambda Kotlin
                    val line = "${pkg.ifEmpty { "(senza pacchetto)" }}: ${named.joinToString(", ") { it.name }}" +
                        (if (named.size < list.size) " (+${list.size - named.size} classi interne)" else "")
                    sb.append(if (line.length > 600) line.take(600) + "…" else line).append('\n')
                    if (sb.length > maxChars / 3) { sb.append("… altri pacchetti\n"); break }
                }
            }
            // codice: prima le classi indicate nel manifest (activity, service…), poi le altre dalla più piccola
            val inManifest = own.filter { manifestText?.contains(it.fullName) == true }
            val ordered = (inManifest + own.filter { it !in inManifest }.sortedBy { it.classNode.methods.size }).distinct()
            sb.append("\n[Codice decompilato]\n")
            var shown = 0
            for (c in ordered) {
                val code = try { clean(c.code) } catch (e: Exception) { "// decompilazione non riuscita: ${e.message}" }
                if (sb.length + code.length + 40 > maxChars) {
                    if (shown == 0) { sb.append("// ${c.fullName}\n").append(code.take(maxOf(0, maxChars - sb.length - 200))).append("\n…\n"); shown++ }
                    break
                }
                sb.append("// ===== ${c.fullName} =====\n").append(code.trimEnd()).append("\n\n")
                shown++
            }
            if (shown < own.size) sb.append("[Mostrate $shown classi su ${own.size}. Per avere tutto il codice come progetto da esplorare scrivi «decompila ${file.path}».]\n")
            if (own.isEmpty() && classes.isEmpty()) sb.append("Nessuna classe trovata: il file non contiene bytecode leggibile.\n")
            return sb.toString()
        }
    }

    override fun export(file: File, outDir: File): DecompileResult {
        JadxDecompiler(args(file, outDir)).use { jadx ->
            jadx.load()
            val n = jadx.classes.size
            jadx.save()
            File(outDir, "sources").walkTopDown().filter { it.isFile && it.name.endsWith(".java") }.forEach { f ->
                try { val t = f.readText(); val c = clean(t); if (c != t) f.writeText(c) } catch (_: Exception) {}
            }
            val src = File(outDir, "sources").walkTopDown().count { it.isFile }
            val res = File(outDir, "resources").walkTopDown().count { it.isFile }
            return DecompileResult(n, src, res, jadx.errorsCount)
        }
    }

    companion object {
        /** Toglie le righe che non servono a capire il codice: metadati Kotlin (lunghe stringhe codificate) e da dove è stata caricata la classe. */
        fun clean(code: String): String = code.lineSequence().filterNot { l ->
            val t = l.trimStart()
            t.startsWith("@Metadata(") || t.startsWith("@SourceDebugExtension(") || t.startsWith("/* JADX INFO: loaded from:") || t.startsWith("@DebugMetadata(")
        }.joinToString("\n")

        private val LIB_PREFIXES = listOf(
            "android.", "androidx.", "kotlin.", "kotlinx.", "java.", "javax.", "com.google.", "com.android.", "org.jetbrains.", "org.intellij.",
            "okhttp3.", "okio.", "retrofit2.", "com.squareup.", "dagger.", "io.reactivex.", "org.json.", "org.apache.", "com.fasterxml.",
            "io.ktor.", "org.slf4j.", "ch.qos.", "_COROUTINE.", "com.facebook.", "io.grpc.", "org.bouncycastle.", "coil.", "io.coil_kt.",
            "com.bumptech.", "org.chromium.", "javassist.", "net.bytebuddy.", "org.objectweb.", "com.formdev.", "jadx."
        )

        fun isOwn(name: String, appPkg: String?): Boolean {
            if (appPkg != null && name.startsWith("$appPkg.")) return true
            return LIB_PREFIXES.none { name.startsWith(it) }
        }

        private fun topLibraries(classes: List<JavaClass>, appPkg: String?): String =
            classes.filter { !isOwn(it.fullName, appPkg) }
                .groupingBy { it.fullName.split('.').take(2).joinToString(".") }.eachCount()
                .entries.sortedByDescending { it.value }.take(8).joinToString(", ") { "${it.key} ${it.value}" }
    }
}
