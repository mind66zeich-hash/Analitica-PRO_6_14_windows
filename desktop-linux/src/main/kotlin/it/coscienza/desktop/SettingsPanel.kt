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
class SettingsPanel(private val ctl: Controller) : JPanel(BorderLayout(0, 6)) {
    private val cards = CardLayout()
    private val cardPanel = JPanel(cards)
    private val groupList = JList<String>().apply { selectionMode = ListSelectionModel.SINGLE_SELECTION }
    private val keysTitle = "Chiavi API"

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, JScrollPane(groupList), cardPanel)
        split.dividerLocation = 200
        add(split, BorderLayout.CENTER)
        val buttons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4))
        fun btn(t: String, a: () -> Unit) = JButton(t).also { it.addActionListener { a() }; buttons.add(it) }
        btn("Salva") { ctl.saveSettings() }
        btn("Annulla modifiche") { ctl.resetEdit(); rebuild() }
        btn("Ripristina predefiniti") {
            if (JOptionPane.showConfirmDialog(this, "Obiettivo, soglie, catene di modelli e feed tornano ai valori iniziali. La memoria non viene toccata.", "Ripristina", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) { ctl.restoreDefaults(); rebuild() }
        }
        btn("Svuota chat") {
            if (JOptionPane.showConfirmDialog(this, "Cancella solo la cronologia mostrata, non la memoria a lungo termine.", "Svuota chat", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) ctl.clearChat()
        }
        add(buttons, BorderLayout.SOUTH)
        groupList.addListSelectionListener { if (!it.valueIsAdjusting) groupList.selectedValue?.let { g -> cards.show(cardPanel, g) } }
        rebuild()
    }

    private fun rebuild() {
        cardPanel.removeAll()
        val groups = ConfigSchema.fields.groupBy { it.group }
        val names = listOf(keysTitle) + groups.keys
        cardPanel.add(scroll(keysForm()), keysTitle)
        for ((name, fields) in groups) cardPanel.add(scroll(form(fields)), name)
        groupList.setListData(names.toTypedArray())
        groupList.selectedIndex = 0
        cardPanel.revalidate(); cardPanel.repaint()
    }

    private fun scroll(c: JComponent): JScrollPane = JScrollPane(c).also { it.border = null; it.verticalScrollBar.unitIncrement = 16 }

    private fun keysForm(): JComponent {
        val p = JPanel(); p.layout = BoxLayout(p, BoxLayout.Y_AXIS); p.border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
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
            val field = JPasswordField(36)
            val row = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
            row.add(JLabel(label)); row.add(state)
            val row2 = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2))
            row2.add(field)
            row2.add(JButton("Salva chiave").also { b -> b.addActionListener { val t = String(field.password); if (t.isNotBlank()) { ctl.saveKey(prov, t); field.text = ""; refresh() } } })
            row2.add(JButton("Rimuovi").also { b -> b.addActionListener { ctl.saveKey(prov, ""); refresh() } })
            row.alignmentX = 0f; row2.alignmentX = 0f
            p.add(Box.createVerticalStrut(10)); p.add(row); p.add(row2)
        }
        p.add(Box.createVerticalGlue())
        return top(p)
    }

    private fun note(t: String): JComponent = JLabel("<html><body style='width:520px'>$t</body></html>").also { it.foreground = mutedColor(); it.alignmentX = 0f }

    private fun top(p: JComponent): JComponent { val w = JPanel(BorderLayout()); w.add(p, BorderLayout.NORTH); return w }

    private fun form(fields: List<ConfigField>): JComponent {
        val p = JPanel(GridBagLayout()); p.border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        var row = 0
        for (f in fields) {
            val gc = GridBagConstraints().apply { gridx = 0; gridy = row++; weightx = 1.0; fill = GridBagConstraints.HORIZONTAL; anchor = GridBagConstraints.NORTHWEST; insets = Insets(8, 0, 0, 0) }
            val title = JLabel(f.label).also { it.font = it.font.deriveFont(Font.BOLD) }
            p.add(title, gc)
            gc.gridy = row++; gc.insets = Insets(2, 0, 0, 0)
            p.add(editor(f), gc)
            if (f.help.isNotEmpty()) { gc.gridy = row++; p.add(note(f.help), gc) }
        }
        return top(p)
    }

    private fun onChange(c: javax.swing.text.JTextComponent, f: (String) -> Unit) {
        c.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = f(c.text)
            override fun removeUpdate(e: DocumentEvent) = f(c.text)
            override fun changedUpdate(e: DocumentEvent) = f(c.text)
        })
    }

    private fun area(text: String, rows: Int, onText: (String) -> Unit): JComponent {
        val a = JTextArea(text, rows, 40).apply { lineWrap = true; wrapStyleWord = true }
        onChange(a, onText)
        return JScrollPane(a).also { it.preferredSize = Dimension(480, rows * 20 + 8) }
    }

    private fun editor(f: ConfigField): JComponent {
        val cfg = ctl.edit
        val path = f.path
        return when (f.type) {
            FieldType.BOOL -> JCheckBox("attivo", cfg.bool(path, false)).also { cb -> cb.addActionListener { ctl.setField(path, cb.isSelected) } }
            FieldType.INT -> JTextField(cfg.int(path, 0).toString(), 12).also { t ->
                onChange(t) { s -> val n = s.trim().toIntOrNull(); t.foreground = if (n == null) Color.RED else UIManagerFg(); if (n != null) ctl.setField(path, n) }
            }
            FieldType.DOUBLE -> JTextField(cfg.dbl(path, 0.0).toString(), 12).also { t ->
                onChange(t) { s -> val n = s.trim().replace(',', '.').toDoubleOrNull(); t.foreground = if (n == null) Color.RED else UIManagerFg(); if (n != null) ctl.setField(path, n) }
            }
            FieldType.TEXT, FieldType.SECRET -> {
                val t = JTextField(cfg.str(path, ""), 40).also { t -> onChange(t) { s -> ctl.setField(path, s) } }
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
        val row = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0))
        row.add(field)
        val button = JButton("Trova modelli")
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
        row.add(button)
        return row
    }

    @Suppress("FunctionName")
    private fun UIManagerFg(): Color = javax.swing.UIManager.getColor("TextField.foreground") ?: Color.BLACK
}
