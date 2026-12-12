package it.coscienza.desktop

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Font
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.JTextPane
import javax.swing.SwingUtilities
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants

class ChatPanel(private val c: DesktopContainer, private val ctl: Controller) : JPanel(BorderLayout(0, 6)) {
    private val view = JTextPane().apply { isEditable = false; font = Font(Font.SANS_SERIF, Font.PLAIN, 14) }
    private val scroll = JScrollPane(view)
    private val input = JTextArea(3, 40).apply { lineWrap = true; wrapStyleWord = true; font = Font(Font.SANS_SERIF, Font.PLAIN, 14) }
    private val status = JLabel(" ")
    private val send = JButton("Invia")
    private val sleep = JButton("Sleep")
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.ITALY)

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        add(scroll, BorderLayout.CENTER)
        val bottom = JPanel(BorderLayout(6, 4))
        bottom.add(JScrollPane(input), BorderLayout.CENTER)
        val buttons = JPanel(java.awt.GridLayout(2, 1, 0, 4))
        buttons.add(send); buttons.add(sleep)
        bottom.add(buttons, BorderLayout.EAST)
        status.foreground = mutedColor()
        bottom.add(status, BorderLayout.SOUTH)
        add(bottom, BorderLayout.SOUTH)

        send.addActionListener { submit() }
        sleep.toolTipText = "Consolida la memoria, svuota la chat e azzera la memoria di lavoro"
        sleep.addActionListener { ctl.sleepNow() }
        input.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER && !e.isShiftDown) { e.consume(); submit() }
            }
        })
        ctl.chat.onEdt(c) { render(it) }
        ctl.engineState.onEdt(c) { updateStatus() }
        ctl.sending.onEdt(c) { updateStatus() }
        ctl.bootError.onEdt(c) { updateStatus() }
    }

    private fun submit() {
        val t = input.text.trim()
        if (t.isEmpty()) return
        input.text = ""
        ctl.send(t)
    }

    private fun updateStatus() {
        val s = ctl.engineState.value
        val err = ctl.bootError.value
        status.text = when {
            err != null -> err
            s == null -> "Avvio del nucleo…"
            else -> {
                val busy = if (ctl.sending.value > 0 || s.busy) "● " + (s.phase.ifBlank { "elaborazione…" }) + "   " else ""
                busy + s.stateName + "   ·   token " + fmtTokens(s.tokensConsumed) + "/" + fmtTokens(s.tokenBudget.toLong()) +
                    "   ·   T ${"%.2f".format(s.temperature)}   ·   allineamento ${"%.2f".format(s.alignment)}"
            }
        }
    }

    private fun render(list: List<UiMessage>) {
        val doc = view.styledDocument
        doc.remove(0, doc.length)
        for (m in list) {
            val (label, color) = when (m.role) {
                "user" -> "Tu" to Color(0x1E, 0x6F, 0xD9)
                "agent" -> "Coscienza" to Color(0x2E, 0x8B, 0x57)
                "flagged" -> "Coscienza (da verificare)" to Color(0xD2, 0x7D, 0x00)
                "endogenous" -> "Pensiero spontaneo" to Color(0x8A, 0x4F, 0xC9)
                "error" -> "Errore" to Color(0xC6, 0x28, 0x28)
                else -> "Sistema" to Color.GRAY
            }
            val head = SimpleAttributeSet().also {
                StyleConstants.setBold(it, true); StyleConstants.setForeground(it, color); StyleConstants.setFontSize(it, 12)
            }
            val meta = SimpleAttributeSet().also { StyleConstants.setForeground(it, Color.GRAY); StyleConstants.setFontSize(it, 11) }
            val body = SimpleAttributeSet().also {
                StyleConstants.setFontSize(it, 14)
                if (m.role == "notice") { StyleConstants.setItalic(it, true); StyleConstants.setForeground(it, Color.GRAY) }
                if (m.role == "error") StyleConstants.setForeground(it, color)
            }
            doc.insertString(doc.length, label, head)
            doc.insertString(doc.length, "  " + timeFmt.format(Date(m.ts)) + (if (m.meta.isNotBlank() && m.role != "notice") "  ·  " + m.meta else "") + "\n", meta)
            doc.insertString(doc.length, m.text.trim() + "\n\n", body)
        }
        SwingUtilities.invokeLater { view.caretPosition = view.document.length }
    }
}
