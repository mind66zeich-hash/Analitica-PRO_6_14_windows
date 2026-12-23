package it.coscienza.desktop

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.io.File
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.SwingUtilities

/** Scheda Chat: intestazione con lo stato, messaggi a fumetti, casella di scrittura con allegati. */
class ChatPanel(private val c: DesktopContainer, private val ctl: Controller) : JPanel(BorderLayout()) {
    private val list = ChatList(ctl)
    private val scroll = JScrollPane(list)
    private val input = object : JTextArea(1, 40) {
        override fun paintComponent(g: Graphics) {
            super.paintComponent(g)
            if (text.isEmpty()) {
                val g2 = g as Graphics2D
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                g2.color = Theme.p.muted; g2.font = font
                g2.drawString("Scrivi un messaggio…  (Invio invia, Maiusc+Invio va a capo, Ctrl+V incolla una schermata)", insets.left, insets.top + g2.fontMetrics.ascent)
            }
        }
    }
    private val stateLabel = JLabel()
    private val chips = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
    private val send = primaryButton("Invia", Icons.send.sized(16).colored { Color.WHITE }) { submit() }
    private var dialog: ChangesDialog? = null
    private var lastDir: File? = null

    init {
        background = Theme.p.bg
        // intestazione
        val header = object : JPanel(BorderLayout()) {
            override fun paintComponent(g: Graphics) {
                g.color = Theme.p.side; g.fillRect(0, 0, width, height)
                g.color = Theme.p.line; g.fillRect(0, height - 1, width, 1)
            }
        }
        header.border = BorderFactory.createEmptyBorder(0, 24, 0, 16)
        header.preferredSize = Dimension(10, 56)
        header.add(JLabel("Chat").apply { font = Theme.font(Font.BOLD, Theme.fontSize + 1f); foreground = Theme.p.ink }, BorderLayout.WEST)
        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 12)); right.isOpaque = false
        stateLabel.font = Theme.font(Font.PLAIN, Theme.fontSize - 2f); stateLabel.foreground = Theme.p.muted
        right.add(stateLabel)
        right.add(flatButton("Annulla modifiche", Icons.undo.sized(15), "Ripristina i file com'erano prima dell'ultima applicazione (dalla copia di sicurezza)") {
            val ok = JOptionPane.showConfirmDialog(this, "Ripristinare i file modificati dall'ultima applicazione?", "Annulla modifiche", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION
            if (ok) ctl.fileCommand("annulla")
        }.apply { font = Theme.font(Font.PLAIN, Theme.fontSize - 2f) })
        header.add(right, BorderLayout.EAST)
        add(header, BorderLayout.NORTH)

        // messaggi
        scroll.border = null
        scroll.viewport.background = Theme.p.bg
        scroll.verticalScrollBar.unitIncrement = 24
        scroll.horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        add(scroll, BorderLayout.CENTER)

        // casella di scrittura
        val footer = JPanel(BorderLayout(0, 8)); footer.isOpaque = false
        footer.border = BorderFactory.createEmptyBorder(8, 28, 18, 28)
        chips.isOpaque = false
        footer.add(chips, BorderLayout.NORTH)
        val box = object : JPanel(BorderLayout(6, 0)) {
            override fun paintComponent(g: Graphics) = rounded(g, Rectangle(0, 0, width, height), 16, Theme.p.card,
                if (input.isFocusOwner) Theme.p.accent else Theme.p.inputLine)
        }
        box.isOpaque = false
        box.border = BorderFactory.createEmptyBorder(6, 6, 6, 6)
        val leftTools = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)); leftTools.isOpaque = false
        leftTools.add(flatButton(null, Icons.clip.sized(18), "Allega file o immagini (anche trascinandoli o con Ctrl+V)") { chooseFiles() })
        val projectBtn = flatButton(null, Icons.folder.sized(18), "Apri una cartella di progetto") { chooseProject() }
        leftTools.add(projectBtn)
        input.lineWrap = true; input.wrapStyleWord = true
        input.font = Theme.font(); input.isOpaque = false
        input.border = BorderFactory.createEmptyBorder(9, 4, 9, 4)
        input.background = Color(0, 0, 0, 0)
        input.accessibleContext.accessibleName = "Messaggio"
        val inputScroll = JScrollPane(input).apply { border = null; isOpaque = false; viewport.isOpaque = false; horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER }
        box.add(JPanel(BorderLayout()).apply { isOpaque = false; add(leftTools, BorderLayout.SOUTH) }, BorderLayout.WEST)
        box.add(inputScroll, BorderLayout.CENTER)
        box.add(JPanel(BorderLayout()).apply { isOpaque = false; add(send, BorderLayout.SOUTH) }, BorderLayout.EAST)
        send.preferredSize = Dimension(send.preferredSize.width + 12, 40)
        footer.add(box, BorderLayout.CENTER)
        add(footer, BorderLayout.SOUTH)

        fun growInput() {
            val lines = (input.lineCount).coerceIn(1, 8)
            val h = lines * input.getFontMetrics(input.font).height + 18
            inputScroll.preferredSize = Dimension(10, h)
            footer.revalidate()
        }
        input.document.addDocumentListener(object : javax.swing.event.DocumentListener {
            override fun insertUpdate(e: javax.swing.event.DocumentEvent) = SwingUtilities.invokeLater { growInput() }
            override fun removeUpdate(e: javax.swing.event.DocumentEvent) = SwingUtilities.invokeLater { growInput() }
            override fun changedUpdate(e: javax.swing.event.DocumentEvent) {}
        })
        input.addFocusListener(object : java.awt.event.FocusAdapter() {
            override fun focusGained(e: java.awt.event.FocusEvent) = box.repaint()
            override fun focusLost(e: java.awt.event.FocusEvent) = box.repaint()
        })
        growInput()
        input.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                if (e.keyCode == KeyEvent.VK_ENTER && !e.isShiftDown) { e.consume(); submit() }
            }
        })

        // trascinamento di file e cartelle, incolla immagini
        val drop = { files: List<File> -> ctl.addAttachments(files) }
        val pasted = { img: java.awt.Image -> AwtImages.savePasted(img, File(c.dataDir, "allegati"))?.let { ctl.addAttachments(listOf(it)) } ?: Unit }
        list.transferHandler = FileDropHandler(null, pasted, drop)
        input.transferHandler = FileDropHandler(input.transferHandler, pasted, drop)
        transferHandler = FileDropHandler(null, pasted, drop)

        ctl.onAttachRequest = { chooseFiles() }
        ctl.onProjectRequest = { chooseProject() }
        ctl.onReviewRequest = { ctl.pending.value.takeIf { it.isNotEmpty() }?.let { openChanges(it) } }

        ctl.chat.onEdt(c) { msgs ->
            val bar = scroll.verticalScrollBar
            val atBottom = bar.value + bar.visibleAmount >= bar.maximum - 80
            list.setMessages(msgs)
            if (atBottom || msgs.lastOrNull()?.role == "user") scrollToBottom()
        }
        ctl.engineState.onEdt(c) { updateState() }
        ctl.sending.onEdt(c) { n ->
            list.setTyping(n > 0) { ctl.engineState.value?.phase ?: "" }
            send.isEnabled = true
            updateState(); if (n > 0) scrollToBottom()
        }
        ctl.bootError.onEdt(c) { updateState() }
        ctl.attachments.onEdt(c) { renderChips(it) }
        ctl.project.onEdt(c) { name -> projectBtn.toolTipText = if (name == null) "Apri una cartella di progetto" else "Progetto aperto: $name (clic per chiuderlo)" }
        ctl.pending.onEdt(c) { pend ->
            list.rebuild(ctl.chat.value)
            if (pend.isEmpty()) dialog?.isVisible = false
        }
    }

    private fun scrollToBottom() = SwingUtilities.invokeLater {
        list.revalidate()
        SwingUtilities.invokeLater { val b = scroll.verticalScrollBar; b.value = b.maximum }
    }

    /** Ricrea i messaggi con i colori del tema attuale. */
    fun refreshTheme() {
        background = Theme.p.bg; scroll.viewport.background = Theme.p.bg
        list.rebuild(ctl.chat.value); renderChips(ctl.attachments.value)
    }

    private fun submit() {
        val t = input.text.trim()
        if (t.isEmpty() && ctl.attachments.value.isEmpty()) return
        input.text = ""
        ctl.send(t)
    }

    private fun updateState() {
        val s = ctl.engineState.value
        val err = ctl.bootError.value
        stateLabel.text = when {
            err != null -> err
            s == null -> "Avvio del nucleo…"
            else -> listOf(stateName(s.stateName), "T " + "%.2f".format(s.temperature), "allineamento " + "%.2f".format(s.alignment)).joinToString("   ·   ")
        }
        stateLabel.icon = Icons.dot.colored { if (err != null) Theme.p.errText else if (s?.busy == true || ctl.sending.value > 0) Theme.p.warnText else Theme.p.accent }
    }

    private fun chooseFiles() {
        val ch = JFileChooser(lastDir).apply { isMultiSelectionEnabled = true; dialogTitle = "Allega file o immagini" }
        if (ch.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            lastDir = ch.currentDirectory
            ctl.addAttachments(ch.selectedFiles.toList())
        }
    }

    private fun chooseProject() {
        if (ctl.project.value != null) {
            val ok = JOptionPane.showConfirmDialog(this, "Chiudere il progetto «${ctl.project.value}»?", "Progetto", JOptionPane.OK_CANCEL_OPTION) == JOptionPane.OK_OPTION
            if (ok) ctl.send("chiudi progetto")
            return
        }
        val ch = JFileChooser(lastDir).apply { fileSelectionMode = JFileChooser.DIRECTORIES_ONLY; dialogTitle = "Apri cartella di progetto" }
        if (ch.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            lastDir = ch.selectedFile.parentFile
            ctl.openProject(ch.selectedFile)
        }
    }

    private fun renderChips(files: List<File>) {
        chips.removeAll()
        for (f in files) {
            val isImg = Regex("(?i)\\.(png|jpe?g|gif|bmp|webp)$").containsMatchIn(f.name)
            val chip = object : JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)) {
                override fun paintComponent(g: Graphics) = rounded(g, Rectangle(0, 0, width, height), 999, Theme.p.card, Theme.p.line)
            }
            chip.isOpaque = false
            chip.border = BorderFactory.createEmptyBorder(3, 8, 3, 2)
            chip.add(JLabel(f.name, (if (isImg) Icons.image else Icons.file).sized(14), JLabel.LEFT).apply { font = Theme.font(Font.PLAIN, Theme.fontSize - 2f); foreground = Theme.p.ink2; toolTipText = f.absolutePath })
            chip.add(flatButton(null, Icons.close.sized(12), "Togli ${f.name}") { ctl.removeAttachment(f) }.apply { margin = java.awt.Insets(0, 2, 0, 2) })
            chips.add(chip)
        }
        chips.isVisible = files.isNotEmpty()
        chips.revalidate(); chips.repaint()
    }

    private fun openChanges(list: List<it.coscienza.core.PendingChange>) {
        val d = dialog ?: ChangesDialog(SwingUtilities.getWindowAncestor(this), ctl).also { dialog = it }
        d.show(list)
    }

    companion object {
        /** Nome dello stato senza emoji (Windows non le disegna sempre). */
        fun stateName(raw: String): String = when {
            "LISTENING" in raw -> "Ascolto"
            "REFLECTION" in raw -> "Riflessione lineare"
            "TASK" in raw -> "Attività intensa"
            else -> raw.filter { it.code < 0x2000 }.trim()
        }
    }
}
