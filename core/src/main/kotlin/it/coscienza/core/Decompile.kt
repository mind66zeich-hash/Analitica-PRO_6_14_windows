package it.coscienza.core

import java.io.File

/**
 * Decompilatore di bytecode Java/Android fornito dalla piattaforma (desktop: jadx, incluso nel programma).
 * Su Android non c'è: lì APK e JAR restano non leggibili, mentre JavaScript, source map ed eseguibili funzionano.
 */
interface DecompilerEngine {
    /** Panoramica per un allegato: manifest, pacchetti, classi e il codice delle classi dell'app, entro [maxChars]. */
    fun summary(file: File, maxChars: Int): String
    /** Decompila tutto in [outDir] (sorgenti Java in «sources», risorse in «resources»). */
    fun export(file: File, outDir: File): DecompileResult
}

data class DecompileResult(val classes: Int, val sourceFiles: Int, val otherFiles: Int, val errors: Int)

object Decompile {
    /** Formati decompilati da [DecompilerEngine]. */
    val JVM_EXT = setOf("apk", "dex", "jar", "aar", "class", "war")
    val JS_EXT = setOf("js", "mjs", "cjs")
    const val MAX_JVM_BYTES: Long = 400L * 1024 * 1024

    fun ext(f: File): String = f.name.substringAfterLast('.', "").lowercase()

    fun isJvm(f: File): Boolean = ext(f) in JVM_EXT

    /** File su cui ha senso «decompila»: bytecode Java/Android, JavaScript, source map, eseguibili e .pyc. */
    fun supported(f: File): Boolean {
        val e = ext(f)
        return e in JVM_EXT || e in JS_EXT || e == "map" || e in BinaryInfo.EXT || BinaryInfo.kind(f) != null
    }

    /** Cartella di destinazione accanto al file («nome_decompilato», poi _2, _3…); se lì non si può scrivere, nei dati del programma. */
    fun outputDir(file: File, dataDir: File): File {
        val base = file.name.replace('.', '_') + "_decompilato"
        val parent = file.absoluteFile.parentFile
        val root = if (parent != null && parent.canWrite()) parent else File(dataDir, "decompilati").apply { mkdirs() }
        var dir = File(root, base)
        var n = 2
        while (dir.exists() && (dir.list()?.isNotEmpty() == true)) { dir = File(root, "${base}_$n"); n++ }
        dir.mkdirs()
        return dir
    }

    /**
     * JavaScript: salva la versione riformattata e, se c'è una source map con il codice originale, i file originali.
     * Restituisce la descrizione di ciò che ha scritto.
     */
    fun exportJs(file: File, outDir: File): String {
        val e = ext(file)
        val sb = StringBuilder()
        var originals = 0
        val sm: Pair<JsTools.SourceMap, String>?
        if (e == "map") {
            sm = JsTools.parseSourceMap(file.readText())?.let { it to "dal file ${file.name}" }
                ?: throw IllegalStateException("non è una source map valida")
        } else {
            val text = FileReading.decode(file.readBytes())
            sm = JsTools.findSourceMap(file, text)
            val pretty = if (JsTools.isMinified(text)) JsTools.beautify(text) else text
            File(outDir, file.nameWithoutExtension + ".leggibile.$e").writeText(pretty)
            sb.append("Codice riformattato: ${file.nameWithoutExtension}.leggibile.$e (${pretty.count { it == '\n' }} righe).\n")
        }
        if (sm != null) {
            val (map, origin) = sm
            if (map.hasContents) {
                val dest = File(outDir, "originali")
                val root = dest.canonicalPath
                for ((i, src) in map.sources.withIndex()) {
                    val c = map.contents.getOrNull(i) ?: continue
                    val f = File(dest, JsTools.safeSourcePath(src, i))
                    if (!f.canonicalPath.startsWith(root + File.separator)) continue
                    f.parentFile.mkdirs()
                    f.writeText(c)
                    originals++
                }
                sb.append("Source map ($origin): $originals file originali ricostruiti nella cartella «originali».\n")
            } else sb.append("Source map ($origin) senza il codice originale: ci sono solo i nomi di ${map.sources.size} file.\n")
        } else if (e != "map") sb.append("Nessuna source map trovata (né incorporata né «${file.name}.map» accanto al file).\n")
        return sb.toString()
    }
}
