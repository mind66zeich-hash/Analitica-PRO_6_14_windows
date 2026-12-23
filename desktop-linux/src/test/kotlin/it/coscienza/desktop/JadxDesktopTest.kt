package it.coscienza.desktop

import it.coscienza.core.AppConfig
import it.coscienza.core.FileFlow
import it.coscienza.core.FileReading
import it.coscienza.core.ReadOptions
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Decompilazione vera con jadx: APK e DEX di prova (dai test di jadx, Apache 2.0), JAR creato al momento. */
class JadxDesktopTest {
    private fun tmp(): File = Files.createTempDirectory("coscienza-jadx").toFile()
    private fun res(name: String): File = File(javaClass.classLoader.getResource(name)!!.toURI()).copyTo(File(tmp(), name))
    private val engine = JadxEngine(AppConfig.defaults())

    @Test fun apkSummaryHasManifestAndCode() {
        val t = engine.summary(res("small.apk"), 20000)
        assertTrue(t, t.contains("[AndroidManifest.xml]"))
        assertTrue(t.contains("package=\"io.github.skylot.android.smallapp\""))
        assertTrue(t.contains("io.github.skylot.android.smallapp: "))
        assertTrue(t.contains("public class MainActivity extends Activity"))
        assertTrue(t.contains("setContentView"))
        val a = FileReading.read(res("small.apk"), 20000, opts = ReadOptions(decompiler = engine))
        assertEquals("app Android decompilata", a.kind)
        assertTrue(a.converted)
    }

    @Test fun dexSummary() {
        val t = engine.summary(res("hello.dex"), 20000)
        assertTrue(t, t.contains("[Codice decompilato]"))
        assertTrue(t.contains("class "))
    }

    @Test fun jarFromKotlinClassesIsDecompiled() {
        // un JAR con una classe di questo programma (bytecode Kotlin)
        val cls = File(JadxEngine::class.java.protectionDomain.codeSource.location.toURI())
        val jar = File(tmp(), "prova.jar")
        java.util.zip.ZipOutputStream(jar.outputStream()).use { z ->
            val path = "it/coscienza/desktop/JadxEngine.class"
            val bytes = if (cls.isDirectory) File(cls, path).readBytes() else java.util.zip.ZipFile(cls).use { it.getInputStream(it.getEntry(path)).readBytes() }
            z.putNextEntry(java.util.zip.ZipEntry(path)); z.write(bytes); z.closeEntry()
        }
        val t = engine.summary(jar, 30000)
        assertTrue(t, t.contains("public final class JadxEngine implements DecompilerEngine"))
        assertTrue(t.contains("summary("))
    }

    @Test fun decompileCommandExportsAndOpensProject() {
        val apk = res("small.apk")
        val ff = FileFlow(AppConfig.defaults(), tmp())
        ff.decompilerEngine = engine
        val out = ff.decompile(apk.path)
        assertTrue(out, out.contains("Decompilato «small.apk»"))
        val root = ff.project!!.root
        assertEquals("small_apk_decompilato", root.name)
        assertTrue(File(root, "sources/io/github/skylot/android/smallapp/MainActivity.java").isFile)
        assertTrue(File(root, "resources/AndroidManifest.xml").isFile)
        val map = ff.execute(ff.parseCommand("mappa")!!)
        assertTrue(map, map.contains("class MainActivity"))
        assertTrue(map.contains("metodo onCreate"))
    }
}
