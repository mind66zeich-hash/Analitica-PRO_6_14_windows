package it.coscienza.desktop

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import org.junit.Assert.*
import org.junit.Test

class DesktopTest {
    private fun tmp(): File = Files.createTempDirectory("coscienza-test").toFile()

    @Test fun keyStoreSavesWithOwnerOnlyPermissionsAndEnvWins() {
        val d = tmp(); val f = File(d, "chiavi.json")
        val ks = FileKeyStore(f) { null }
        assertFalse(ks.has("groq"))
        ks.put("groq", "  gsk_abc  ")
        assertEquals("gsk_abc", ks.key("groq"))
        val posix = Files.getFileAttributeView(f.toPath(), java.nio.file.attribute.PosixFileAttributeView::class.java)
        val acl = Files.getFileAttributeView(f.toPath(), java.nio.file.attribute.AclFileAttributeView::class.java)
        if (posix != null) {
            assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), Files.getPosixFilePermissions(f.toPath()))
        } else if (acl != null) {
            // Windows: una sola voce ACL, per il proprietario del file
            assertTrue(acl.acl.isNotEmpty()); assertTrue(acl.acl.all { it.principal() == acl.owner })
        }
        assertEquals("gsk_abc", FileKeyStore(f) { null }.key("groq")) // riletta da file
        assertEquals("da_env", FileKeyStore(f) { if (it == "GROQ_API_KEY") "da_env" else null }.key("groq"))
        ks.put("groq", ""); assertNull(FileKeyStore(f) { null }.key("groq"))
    }

    @Test fun interoceptionReadsLinuxFiles() {
        val sys = tmp(); val proc = tmp()
        File(proc, "meminfo").writeText("MemTotal:       16000000 kB\nMemFree:         1000000 kB\nMemAvailable:    4000000 kB\n")
        File(sys, "class/thermal/thermal_zone0").mkdirs(); File(sys, "class/thermal/thermal_zone0/temp").writeText("52000\n")
        File(sys, "class/thermal/thermal_zone1").mkdirs(); File(sys, "class/thermal/thermal_zone1/temp").writeText("67500\n")
        File(sys, "class/power_supply/BAT0").mkdirs()
        File(sys, "class/power_supply/BAT0/capacity").writeText("81\n"); File(sys, "class/power_supply/BAT0/status").writeText("Charging\n")
        val i = LinuxInteroception(sys, proc)
        val s = i.getHardwareSensation()
        assertEquals(67.5, s.deviceTemperature, 1e-9)
        assertEquals(7.5, s.ramStress, 1e-9) // 1 - 4/16 = 0.75 → 7.5
        assertEquals(81, s.batteryPercent); assertEquals(true, s.charging)
        assertTrue(s.cpuStress in 0.0..10.0)
        // senza sensori: valori neutri
        val empty = LinuxInteroception(tmp(), tmp()).getHardwareSensation()
        assertEquals(40.0, empty.deviceTemperature, 1e-9); assertNull(empty.batteryPercent)
    }

    @Test fun desktopThermalDefaultsOnFreshConfigOnly() {
        val d = tmp()
        val c = DesktopContainer(d)
        assertEquals(85.0, c.config.dbl("THERMAL_HOMEOSTASIS.max_gpu_temperature_limit", 0.0), 1e-9)
        c.config.set("COGNITIVE_SETTINGS.active_goal", "obiettivo di prova")
        c.applyConfig(c.config.copy())
        val again = DesktopContainer(d) // riapertura: la configurazione salvata resta
        assertEquals("obiettivo di prova", again.config.str("COGNITIVE_SETTINGS.active_goal", ""))
        c.resetConfig()
        assertEquals(85.0, c.config.dbl("THERMAL_HOMEOSTASIS.max_gpu_temperature_limit", 0.0), 1e-9)
    }

    @Test fun logStyleColorsByKindAndKeepsEmoji() {
        val w = LogStyle.parse("12:43:38 W ⚠️ [WEB FORAGER] DuckDuckGo senza risultati")
        assertEquals('W', w.level); assertEquals(LogKind.WARN, w.kind); assertTrue(w.bold); assertNotNull(w.background)
        assertTrue(w.text.startsWith("⚠️"))
        assertEquals(LogKind.ERROR, LogStyle.parse("12:00:00 E boom").kind)
        assertEquals(LogKind.WEB, LogStyle.parse("12:00:00 I    [DUCKDUCKGO] Cerco: 'x'").kind)
        assertEquals(LogKind.COMMIT, LogStyle.parse("12:00:00 I ✅ [TX COMMIT] Transazione 'tx' completata").kind)
        assertEquals(LogKind.TX, LogStyle.parse("12:00:00 I [TX BEGIN] Transazione").kind)
        assertEquals(LogKind.MODEL, LogStyle.parse("12:00:00 I 🤖 [Risposta principale] m: 30 token in 5 ms").kind)
        assertEquals(LogKind.MEMORY, LogStyle.parse("12:00:00 I 🔎 [RISONANZA] Recuperati 1 nodi").kind)
        assertEquals(LogKind.PLAIN, LogStyle.parse("riga senza orario").kind)
        assertNull(LogStyle.parse("12:00:00 I ciao").background)
    }
}
