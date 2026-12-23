package it.coscienza.desktop

import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JLabel
import javax.swing.JTextPane
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants
import java.awt.Color
import java.awt.Font

class StatsPanel(private val c: DesktopContainer, private val ctl: Controller) : JPanel(BorderLayout(0, 6)) {
    private val report = monoArea(14, 80)
    private val log = JTextPane().also { it.isEditable = false; it.font = Theme.monoFont(Theme.fontSize - 2f) }

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        val split = JSplitPane(JSplitPane.VERTICAL_SPLIT, JScrollPane(report), JScrollPane(log))
        split.resizeWeight = 0.55
        add(split, BorderLayout.CENTER)
        val buttons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4))
        for (k in listOf(LogKind.WEB, LogKind.MODEL, LogKind.MEMORY, LogKind.SLEEP, LogKind.COMMIT, LogKind.ROLLBACK, LogKind.WARN, LogKind.ERROR))
            buttons.add(JLabel("■ ${k.label}").also { it.foreground = if (Theme.p.dark) k.fg.brighter().brighter() else k.fg; it.font = Theme.font(Font.BOLD, Theme.fontSize - 3f) })
        buttons.add(JButton("Aggiorna").also { it.addActionListener { ctl.refreshStats() } })
        add(buttons, BorderLayout.SOUTH)
        ctl.stats.onEdt(c) { render(it) }
        ctl.logLines.onEdt(c) { lines -> renderLog(lines) }
    }

    private fun renderLog(lines: List<String>) {
        val doc = log.styledDocument
        doc.remove(0, doc.length)
        for (raw in lines) {
            val l = LogStyle.parse(raw)
            val a = SimpleAttributeSet()
            val dark = Theme.p.dark
            StyleConstants.setForeground(a, if (l.kind == LogKind.PLAIN) Theme.p.ink else if (dark) l.kind.fg.brighter().brighter() else l.kind.fg)
            StyleConstants.setBold(a, l.bold)
            l.background?.let { StyleConstants.setBackground(a, if (!dark) it else if (l.level == 'E') Theme.p.errBg else Theme.p.warnBg) }
            doc.insertString(doc.length, raw + "\n", a)
        }
        log.caretPosition = doc.length
    }

    private fun render(s: StatsSnapshot) {
        val sb = StringBuilder()
        sb.append("MODELLI (uso nell'ultimo minuto / giorno)\n")
        for (m in s.models) {
            val u = m.usage; val l = u.limits
            fun lim(v: Int) = if (v > 0) v.toString() else "∞"
            sb.append("• ${m.id}${if (m.hasKey) "" else "  [chiave mancante]"}\n")
            sb.append("    RPM ${u.rpmUsed}/${lim(l.rpm)}  TPM ${u.tpmUsed}/${lim(l.tpm)}  RPD ${u.rpdUsed}/${lim(l.rpd)}  TPD ${u.tpdUsed}/${lim(l.tpd)}")
            if (u.cooldownMs > 0) sb.append("  attesa ${u.cooldownMs / 1000}s")
            sb.append("\n    chiamate ${m.stats.calls}, ok ${m.stats.ok}, 429 ${m.stats.rateLimited}, errori ${m.stats.errors}, token ${m.stats.tokens}, latenza media ${m.stats.avgLatencyMs} ms")
            if (m.stats.lastError.isNotBlank()) sb.append("\n    ultimo errore: ${m.stats.lastError}")
            sb.append("\n")
        }
        sb.append("\nCATENE\n")
        for ((k, v) in s.chains) sb.append("• $k: ${v.joinToString(" → ")}\n")
        sb.append("\nTRANSAZIONI  commit ${s.commits} · abort ${s.aborts} · rollback ${s.rollbacks}\n")
        sb.append("REGISTRO EVENTI  ${s.chainEntries} voci, catena di hash ${if (s.chainValid) "valida" else "NON VALIDA"}\n")
        sb.append("VALIDATORE  esecuzioni ${s.validatorExecutions} · contraddizioni ${s.contradictions} · instabilità ${"%.2f".format(s.instability)}\n")
        report.text = sb.toString(); report.caretPosition = 0
    }

    fun onShown() = ctl.refreshStats()
}
