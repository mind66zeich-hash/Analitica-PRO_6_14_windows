package it.coscienza.desktop

import com.formdev.flatlaf.FlatDarkLaf
import com.formdev.flatlaf.FlatLaf
import com.formdev.flatlaf.FlatLightLaf
import com.formdev.flatlaf.fonts.inter.FlatInterFont
import com.formdev.flatlaf.fonts.jetbrains_mono.FlatJetBrainsMonoFont
import java.awt.Color
import java.awt.Font
import javax.swing.UIManager

/** Colori dell'interfaccia (gli stessi della bozza grafica 6.17), per tema chiaro e scuro. */
data class Palette(
    val dark: Boolean,
    val bg: Color, val side: Color, val card: Color, val line: Color, val inputLine: Color,
    val ink: Color, val ink2: Color, val muted: Color,
    val accent: Color, val accentText: Color, val accentLine: Color, val navOn: Color,
    val userBubble: Color, val userInk: Color,
    val codeBg: Color, val codeInk: Color, val codeInline: Color,
    val warnBg: Color, val warnText: Color, val okText: Color, val errBg: Color, val errText: Color,
    val addBg: Color, val addText: Color, val delBg: Color, val delText: Color, val gapBg: Color,
    val purple: Color
)

object Theme {
    private fun c(hex: String) = Color(hex.removePrefix("#").toInt(16))

    val LIGHT = Palette(
        false, c("F4F6F9"), c("FFFFFF"), c("FFFFFF"), c("E3E7ED"), c("CFD6DF"),
        c("18202B"), c("3D4A5C"), c("5E6B7D"),
        c("3B6EA8"), c("2B5283"), c("C7D7EA"), c("EAF1F9"),
        c("3B6EA8"), c("FFFFFF"),
        c("1B2230"), c("E6EDF3"), c("EEF1F5"),
        c("FFF1D6"), c("8A5A00"), c("1B6B35"), c("FDECEC"), c("A3212C"),
        c("E6FFEC"), c("1B7F3A"), c("FFEBE9"), c("B31D28"), c("F6F8FA"),
        c("6B3FA0")
    )
    val DARK = Palette(
        true, c("12161C"), c("171C23"), c("1E242D"), c("2B333E"), c("3A4452"),
        c("E7EBF0"), c("B8C2CF"), c("8E9AAA"),
        c("4F86C6"), c("9CC1EA"), c("2F4A6B"), c("1D2B3C"),
        c("2F5D93"), c("FFFFFF"),
        c("0D1117"), c("E6EDF3"), c("2A313B"),
        c("3A2E14"), c("F2C46D"), c("7BD88F"), c("3A1D20"), c("FF9A9F"),
        c("12301C"), c("7BD88F"), c("3A1D20"), c("FF9A9F"), c("1A1F27"),
        c("B89AE6")
    )

    @Volatile var p: Palette = LIGHT
        private set

    var fontSize: Int = 14
        private set

    val mono: String get() = FlatJetBrainsMonoFont.FAMILY
    val sans: String get() = FlatInterFont.FAMILY

    fun font(style: Int = Font.PLAIN, size: Float = fontSize.toFloat()): Font = Font(sans, style, 1).deriveFont(style, size)
    fun monoFont(size: Float = fontSize - 1f): Font = Font(mono, Font.PLAIN, 1).deriveFont(size)

    /** «chiaro» | «scuro» | «sistema». Sistema: scuro se il sistema operativo lo dice (dove si può leggere). */
    fun isDark(setting: String): Boolean = when (setting.trim().lowercase()) {
        "scuro", "dark" -> true
        "sistema", "system" -> systemPrefersDark()
        else -> false
    }

    private fun systemPrefersDark(): Boolean = try {
        if (DesktopContainer.IS_WINDOWS) {
            val p = ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize", "/v", "AppsUseLightTheme")
                .redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText(); p.waitFor()
            Regex("AppsUseLightTheme\\s+REG_DWORD\\s+0x0\\b").containsMatchIn(out)
        } else {
            val p = ProcessBuilder("gsettings", "get", "org.gnome.desktop.interface", "color-scheme").redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText(); p.waitFor()
            "dark" in out.lowercase()
        }
    } catch (_: Exception) { false }

    /** Prima installazione (prima di creare finestre): caratteri Inter e JetBrains Mono, FlatLaf con l'accento blu. */
    fun install(themeSetting: String, size: Int) {
        fontSize = size.coerceIn(12, 20)
        try {
            FlatInterFont.install()
            FlatJetBrainsMonoFont.install()
            FlatLaf.setPreferredFontFamily(FlatInterFont.FAMILY)
            FlatLaf.setPreferredLightFontFamily(FlatInterFont.FAMILY_LIGHT)
            FlatLaf.setPreferredSemiboldFontFamily(FlatInterFont.FAMILY_SEMIBOLD)
            FlatLaf.setPreferredMonospacedFontFamily(FlatJetBrainsMonoFont.FAMILY)
        } catch (_: Throwable) {}
        apply(themeSetting, initial = true)
    }

    /** Cambia tema (anche con le finestre aperte). */
    fun apply(themeSetting: String, initial: Boolean = false) {
        val dark = isDark(themeSetting)
        p = if (dark) DARK else LIGHT
        val hex = { col: Color -> "#%06X".format(col.rgb and 0xFFFFFF) }
        FlatLaf.setGlobalExtraDefaults(mapOf("@accentColor" to hex(p.accent)))
        try {
            if (dark) FlatDarkLaf.setup() else FlatLightLaf.setup()
        } catch (_: Throwable) {
            return
        }
        val d = UIManager.getDefaults()
        d["defaultFont"] = font()
        d["Component.arc"] = 10; d["Button.arc"] = 10; d["TextComponent.arc"] = 8; d["CheckBox.arc"] = 6
        d["ScrollBar.width"] = 10; d["ScrollBar.thumbArc"] = 999; d["ScrollBar.thumbInsets"] = java.awt.Insets(2, 2, 2, 2)
        d["ScrollBar.showButtons"] = false
        d["Table.showHorizontalLines"] = true; d["Table.rowHeight"] = (fontSize * 2.1).toInt()
        d["TabbedPane.showTabSeparators"] = false
        d["Panel.background"] = p.bg
        d["SplitPane.background"] = p.bg
        d["Table.background"] = p.card
        d["List.background"] = p.card
        d["Component.focusWidth"] = 1
        d["TitlePane.unifiedBackground"] = true
        if (!initial) FlatLaf.updateUI()
    }
}
