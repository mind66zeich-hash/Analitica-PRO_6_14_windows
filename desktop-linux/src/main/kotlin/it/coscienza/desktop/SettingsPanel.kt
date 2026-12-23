package it.coscienza.desktop

import it.coscienza.core.ConfigField
import it.coscienza.core.ConfigSchema
import it.coscienza.core.FieldType
import it.coscienza.core.Json
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/** Impostazioni generate dallo schema del nucleo (le stesse dell'app Android), più le chiavi API. */
class SettingsPanel(private val ctl: Controller) : JPanel(BorderLayout()) {
    private val cards = CardLayout()
    private val cardPanel = JPanel(cards)
    private val groupList = JList<String>().apply { selectionMode = ListSelectionModel.SINGLE_SELECTION }
    private val keysTitle = "Chiavi API"
    private val dirtyLabel = JLabel(" ")
    private val dirtyTimer = javax.swing.Timer(600) { updateDirty() }

    init {
        val p = Theme.p
        background = p.bg
        // colonna delle sezioni
        val nav = object : JPanel(BorderLayout()) {
            override fun paintComponent(g: java.awt.Graphics) { g.color = p.side; g.fillRect(0, 0, width, height); g.color = p.line; g.fillRect(width - 1, 0, 1, height) }
        }
        nav.preferredSize = Dimension(230, 10)
        nav.border = BorderFactory.createEmptyBorder(20, 12, 12, 12)
        nav.add(JLabel("Impostazioni").apply { font = Theme.font(Font.BOLD, Theme.fontSize + 2f); foreground = p.ink; border = BorderFactory.createEmptyBorder(0, 8, 12, 0) }, BorderLayout.NORTH)
        groupList.isOpaque = false
        groupList.fixedCellHeight = (Theme.fontSize * 2.6).toInt()
        groupList.cellRenderer = javax.swing.ListCellRenderer<String> { _, value, _, sel, _ ->
            object : JLabel(value) {
                override fun paintComponent(g: java.awt.Graphics) { if (sel) rounded(g, java.awt.Rectangle(0, 2, width, height - 4), 10, p.navOn, null); super.paintComponent(g) }
            }.apply {
                font = Theme.font(if (sel) Font.BOLD else Font.PLAIN, Theme.fontSize - 1f)
                foreground = if (sel) p.accentText else p.ink2
                border = BorderFactory.createEmptyBorder(0, 10, 0, 10)
            }
        }
        nav.add(JScrollPane(groupList).apply { border = null; isOpaque = false; viewport.isOpaque = false }, BorderLayout.CENTER)
        add(nav, BorderLayout.WEST)
        cardPanel.isOpaque = false
        add(cardPanel, BorderLayout.CENTER)

        // barra in basso: modifiche non salvate e pulsanti
        val bottom = object : JPanel(BorderLayout()) {
            override fun paintComponent(g: java.awt.Graphics) { g.color = p.side; g.fillRect(0, 0, width, height); g.color = p.line; g.fillRect(0, 0, width, 1) }
        }
        bottom.border = BorderFactory.createEmptyBorder(12, 24, 12, 24)
        dirtyLabel.font = Theme.font(Font.PLAIN, Theme.fontSize - 2f); dirtyLabel.foreground = p.warnText
        bottom.add(dirtyLabel, BorderLayout.WEST)
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)); buttons.isOpaque = false
        fun btn(t: String, a: () -> Unit) = JButton(t).also { it.addActionListener { a() }; buttons.add(it) }
        btn("Svuota chat") {
            if (JOptionPane.showConfirmDialog(this, "Cancella solo la cronologia mostrata, non la memoria a lungo termine.", "Svuota chat", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) ctl.clearChat()
        }
        btn("Ripristina predefiniti") {
            if (JOptionPane.showConfirmDialog(this, "Obiettivo, soglie, catene di modelli e feed tornano ai valori iniziali. La memoria non viene toccata.", "Ripristina", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) { ctl.restoreDefaults(); rebuild() }
        }
        btn("Annulla modifiche") { ctl.resetEdit(); rebuild() }
        buttons.add(primaryButton("Salva") { ctl.saveSettings(); updateDirty() })
        bottom.add(buttons, BorderLayout.EAST)
        add(bottom, BorderLayout.SOUTH)
        groupList.addListSelectionListener { if (!it.valueIsAdjusting) groupList.selectedValue?.let { g -> cards.show(cardPanel, g) } }
        rebuild()
        dirtyTimer.start()
    }

    private fun updateDirty() {
        if (!isShowing) return
        dirtyLabel.text = if (ctl.isDirty()) "●  Modifiche non salvate" else " "
    }

    private fun rebuild() {
        val keep = groupList.selectedValue
        cardPanel.removeAll()
        val groups = ConfigSchema.fields.groupBy { it.group }
        val first = listOf("Modello locale", "Embedding", "Ricerca web", "File e progetto", "Casi", "Aspetto", "Obiettivo e vincoli", "Memoria")
        val names = listOf(keysTitle) + first.filter { it in groups } + groups.keys.filter { it !in first }
        cardPanel.add(scroll(page(keysTitle, keysForm())), keysTitle)
        for ((name, fields) in groups) cardPanel.add(scroll(page(name, form(fields))), name)
        groupList.setListData(names.toTypedArray())
        groupList.selectedIndex = maxOf(0, names.indexOf(keep))
        cardPanel.revalidate(); cardPanel.repaint()
    }

    private fun scroll(c: JComponent): JScrollPane {
        // il contenuto segue la larghezza della finestra: niente scorrimento orizzontale
        val holder = object : JPanel(BorderLayout()), javax.swing.Scrollable {
            override fun getPreferredScrollableViewportSize() = preferredSize
            override fun getScrollableUnitIncrement(r: java.awt.Rectangle, o: Int, d: Int) = 16
            override fun getScrollableBlockIncrement(r: java.awt.Rectangle, o: Int, d: Int) = r.height - 40
            override fun getScrollableTracksViewportWidth() = true
            override fun getScrollableTracksViewportHeight() = false
        }
        holder.isOpaque = false; holder.add(c)
        return JScrollPane(holder).also { it.border = BorderFactory.createEmptyBorder(); it.isOpaque = false; it.viewport.isOpaque = false; it.horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER }
    }

    /** Pagina di una sezione: titolo, descrizione, campi in un riquadro arrotondato. */
    private fun page(name: String, body: JComponent): JComponent {
        val p = Theme.p
        val col = JPanel(); col.layout = BoxLayout(col, BoxLayout.Y_AXIS); col.isOpaque = false
        col.border = BorderFactory.createEmptyBorder(26, 36, 26, 36)
        col.add(JLabel(name).apply { font = Theme.font(Font.BOLD, Theme.fontSize + 7f); foreground = p.ink; alignmentX = 0f })
        GROUP_HELP[name]?.let { col.add(javax.swing.Box.createVerticalStrut(4)); col.add(JLabel("<html><div style='width:520px'>$it</div></html>").apply { font = Theme.font(Font.PLAIN, Theme.fontSize - 1f); foreground = p.muted; alignmentX = 0f }) }
        col.add(javax.swing.Box.createVerticalStrut(16))
        val card = object : JPanel(BorderLayout()) {
            override fun paintComponent(g: java.awt.Graphics) = rounded(g, java.awt.Rectangle(0, 0, width, height), 14, p.card, p.line)
        }
        card.isOpaque = false; card.alignmentX = 0f
        card.border = BorderFactory.createEmptyBorder(6, 22, 18, 22)
        body.isOpaque = false
        card.add(body, BorderLayout.CENTER)
        card.maximumSize = Dimension(820, Int.MAX_VALUE)
        col.add(card)
        val wrap = JPanel(BorderLayout()); wrap.isOpaque = false; wrap.add(col, BorderLayout.NORTH)
        return wrap
    }

    private fun keysForm(): JComponent {
        val p = JPanel(); p.layout = BoxLayout(p, BoxLayout.Y_AXIS); p.border = BorderFactory.createEmptyBorder(12, 0, 0, 0); p.isOpaque = false
        p.add(note("Le chiavi sono salvate in un file accessibile solo al tuo utente, nella cartella dei dati (non cifrate). In alternativa puoi usare le variabili d'ambiente GEMINI_API_KEY e GROQ_API_KEY. Il modello locale (Ollama o llama.cpp) non richiede chiavi: si imposta nella scheda «Modello locale»; gli embedding locali nella scheda «Embedding»."))
        for ((prov, label) in listOf("gemini" to "Chiave Gemini (Google AI Studio)", "groq" to "Chiave Groq (console.groq.com)")) {
            val state = JLabel(); fun refresh() {
                state.text = when {
                    ctl.container.keys.fromEnvironment(prov) -> "(da variabile d'ambiente)"
                    ctl.container.keys.has(prov) -> "(salvata)"
                    else -> "(mancante)"
                }
            }
            refresh()
            val field = JPasswordField(26)
            val row = JPanel(FlowLayout(FlowLayout.LEFT, 0, 2)); row.isOpaque = false
            row.add(JLabel(label).apply { font = Theme.font(Font.BOLD, Theme.fontSize - 1f) }); row.add(Box.createHorizontalStrut(8)); row.add(state.apply { foreground = Theme.p.muted })
            val row2 = JPanel(FlowLayout(FlowLayout.LEFT, 0, 2)); row2.isOpaque = false
            field.putClientProperty("JTextField.placeholderText", "Incolla qui la chiave")
            row2.add(field); row2.add(Box.createHorizontalStrut(8))
            row2.add(JButton("Salva chiave").also { b -> b.addActionListener { val t = String(field.password); if (t.isNotBlank()) { ctl.saveKey(prov, t); field.text = ""; refresh() } } })
            row2.add(JButton("Rimuovi").also { b -> b.addActionListener { ctl.saveKey(prov, ""); refresh() } })
            row.alignmentX = 0f; row2.alignmentX = 0f
            p.add(Box.createVerticalStrut(10)); p.add(row); p.add(row2)
        }
        p.add(Box.createVerticalGlue())
        return top(p)
    }

    private fun note(t: String): JComponent = JLabel("<html><body style='width:460px'>$t</body></html>").also { it.foreground = Theme.p.muted; it.font = Theme.font(Font.PLAIN, Theme.fontSize - 2f); it.alignmentX = 0f }

    private fun top(p: JComponent): JComponent { val w = JPanel(BorderLayout()); w.isOpaque = false; w.add(p, BorderLayout.NORTH); return w }

    private fun form(fields: List<ConfigField>): JComponent {
        val p = JPanel(); p.layout = BoxLayout(p, BoxLayout.Y_AXIS); p.isOpaque = false
        for ((k, f) in fields.withIndex()) {
            if (k > 0) p.add(object : JComponent() {
                override fun paintComponent(g: java.awt.Graphics) { g.color = Theme.p.line; g.fillRect(0, 0, width, 1) }
            }.apply { preferredSize = Dimension(10, 1); maximumSize = Dimension(Int.MAX_VALUE, 1); alignmentX = 0f })
            val title = JLabel(f.label).also { it.font = Theme.font(Font.BOLD, Theme.fontSize - 1f); it.foreground = Theme.p.ink }
            val block = JPanel(BorderLayout(16, 6)); block.isOpaque = false
            block.border = BorderFactory.createEmptyBorder(14, 0, 14, 0)
            if (f.type == FieldType.BOOL) {
                val texts = JPanel(); texts.layout = BoxLayout(texts, BoxLayout.Y_AXIS); texts.isOpaque = false
                title.alignmentX = 0f; texts.add(title)
                if (f.help.isNotEmpty()) { texts.add(Box.createVerticalStrut(4)); texts.add(note(f.help)) }
                block.add(texts, BorderLayout.CENTER)
                block.add(JPanel(BorderLayout()).apply { isOpaque = false; add(editor(f), BorderLayout.NORTH) }, BorderLayout.EAST)
            } else {
                block.add(title, BorderLayout.NORTH)
                block.add(editor(f), BorderLayout.CENTER)
                if (f.help.isNotEmpty()) block.add(note(f.help), BorderLayout.SOUTH)
            }
            block.alignmentX = 0f
            block.maximumSize = Dimension(Int.MAX_VALUE, block.preferredSize.height)
            p.add(block)
        }
        return p
    }

    private fun onChange(c: javax.swing.text.JTextComponent, f: (String) -> Unit) {
        c.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = f(c.text)
            override fun removeUpdate(e: DocumentEvent) = f(c.text)
            override fun changedUpdate(e: DocumentEvent) = f(c.text)
        })
    }

    private fun area(text: String, rows: Int, onText: (String) -> Unit): JComponent {
        val a = JTextArea(text, rows, 30).apply { lineWrap = true; wrapStyleWord = true }
        onChange(a, onText)
        return JScrollPane(a).also { it.preferredSize = Dimension(420, rows * 22 + 12) }
    }

    private fun editor(f: ConfigField): JComponent {
        val cfg = ctl.edit
        val path = f.path
        return when (f.type) {
            FieldType.BOOL -> ToggleSwitch(cfg.bool(path, false), f.label) { ctl.setField(path, it) }
            FieldType.INT -> JTextField(cfg.int(path, 0).toString(), 12).also { t ->
                onChange(t) { s -> val n = s.trim().toIntOrNull(); t.foreground = if (n == null) Color.RED else UIManagerFg(); if (n != null) ctl.setField(path, n) }
            }
            FieldType.DOUBLE -> JTextField(cfg.dbl(path, 0.0).toString(), 12).also { t ->
                onChange(t) { s -> val n = s.trim().replace(',', '.').toDoubleOrNull(); t.foreground = if (n == null) Color.RED else UIManagerFg(); if (n != null) ctl.setField(path, n) }
            }
            FieldType.TEXT, FieldType.SECRET -> {
                val t = JTextField(cfg.str(path, ""), 28).also { t -> onChange(t) { s -> ctl.setField(path, s) } }
                if (f.action.startsWith("discover_models:")) withDiscover(t, f.action.substringAfter(':')) else t
            }
            FieldType.LONG_TEXT -> area(cfg.str(path, ""), 4) { ctl.setField(path, it) }
            FieldType.STRING_LIST -> area(cfg.strList(path).joinToString("\n"), 4) { s -> ctl.setField(path, s.lines().map { it.trim() }.filter { it.isNotEmpty() }) }
            FieldType.ENUM -> JComboBox(f.options.toTypedArray()).also { cb ->
                cb.selectedItem = cfg.str(path, f.options.firstOrNull() ?: "")
                cb.addActionListener { ctl.setField(path, cb.selectedItem as String) }
            }
            FieldType.JSON -> area(Json.stringify(cfg.get(path), true), 10) { s -> Json.parseOrNull(s)?.let { ctl.setField(path, it) } }
        }
    }

    /** Campo di testo con il pulsante «Trova modelli»: elenco dal server locale, scelta in una finestra, valore nel campo. */
    private fun withDiscover(field: JTextField, kind: String): JComponent {
        val row = JPanel(BorderLayout(8, 0)); row.isOpaque = false
        row.add(field, BorderLayout.CENTER)
        val button = JButton("Trova modelli", Icons.search.sized(15))
        button.toolTipText = "Chiede l'elenco al server con tipo e indirizzo scritti in questa scheda (anche non ancora salvati)."
        button.addActionListener {
            button.isEnabled = false; button.text = "Cerco…"
            ctl.discoverModels(kind) { result ->
                button.isEnabled = true; button.text = "Trova modelli"
                result.onFailure { e ->
                    JOptionPane.showMessageDialog(this, e.message ?: e.javaClass.simpleName, "Trova modelli", JOptionPane.WARNING_MESSAGE)
                }.onSuccess { names ->
                    if (names.isEmpty()) {
                        JOptionPane.showMessageDialog(this, "Il server risponde ma non elenca modelli.", "Trova modelli", JOptionPane.INFORMATION_MESSAGE)
                    } else {
                        val current = field.text.trim()
                        val choice = JOptionPane.showInputDialog(
                            this, "Server raggiungibile: ${names.size} modell${if (names.size == 1) "o" else "i"}. Scegli quello da usare:", "Trova modelli",
                            JOptionPane.QUESTION_MESSAGE, null, names.toTypedArray(), names.firstOrNull { it == current } ?: names.first()
                        ) as String?
                        if (choice != null) field.text = choice
                    }
                }
            }
        }
        row.add(button, BorderLayout.EAST)
        return row
    }

    companion object {
        val GROUP_HELP = mapOf(
            "Chiavi API" to "Chiavi dei servizi in cloud. Non servono se usi solo il modello locale.",
            "Modello locale" to "Il modello che gira sul tuo PC con llama.cpp o Ollama. Se non risponde, si passa a Gemini o Groq.",
            "Embedding" to "I vettori che servono a ritrovare i ricordi. Dopo un cambio, riavvia l'app: la memoria si ricalcola da sola.",
            "File e progetto" to "Allegati in chat, cartella di progetto, modifiche con anteprima e copia di sicurezza, immagini.",
            "Casi" to "Problemi seguiti dall'apertura alla soluzione verificata, e la memoria di sé che ne impara.",
            "Aspetto" to "Tema e dimensione del testo della versione desktop."
        )
    }

    @Suppress("FunctionName")
    private fun UIManagerFg(): Color = javax.swing.UIManager.getColor("TextField.foreground") ?: Color.BLACK
}

/** Interruttore acceso/spento (al posto della casella «attivo»): è un pulsante a due stati, quindi va anche con Spazio e con i lettori di schermo. */
class ToggleSwitch(initial: Boolean, name: String, private val onChange: (Boolean) -> Unit) : javax.swing.JToggleButton() {
    init {
        isSelected = initial
        getAccessibleContext().accessibleName = name
        isContentAreaFilled = false; isBorderPainted = false; isFocusPainted = false
        cursor = java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR)
        toolTipText = if (initial) "Acceso" else "Spento"
        addActionListener { toolTipText = if (isSelected) "Acceso" else "Spento"; onChange(isSelected) }
        addFocusListener(object : java.awt.event.FocusAdapter() {
            override fun focusGained(e: java.awt.event.FocusEvent) = repaint()
            override fun focusLost(e: java.awt.event.FocusEvent) = repaint()
        })
    }
    override fun getPreferredSize() = Dimension(50, 28)
    override fun getMinimumSize() = preferredSize
    override fun paintComponent(g0: java.awt.Graphics) {
        val g = g0.create() as java.awt.Graphics2D
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
        if (isFocusOwner) { g.color = Theme.p.accentLine; g.fillRoundRect(0, 0, 50, 28, 28, 28) }
        g.color = if (isSelected) Theme.p.accent else Theme.p.inputLine
        g.fillRoundRect(2, 2, 46, 24, 24, 24)
        g.color = Color.WHITE
        g.fillOval(if (isSelected) 26 else 5, 5, 18, 18)
        g.dispose()
    }
}
