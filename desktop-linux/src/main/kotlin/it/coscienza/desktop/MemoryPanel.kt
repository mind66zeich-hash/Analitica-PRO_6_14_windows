package it.coscienza.desktop

import it.coscienza.core.MemoryRecord
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JFileChooser
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTable
import javax.swing.ListSelectionModel
import javax.swing.table.DefaultTableModel
import java.io.File

class MemoryPanel(private val c: DesktopContainer, private val ctl: Controller) : JPanel(BorderLayout(0, 6)) {
    private val summary = JLabel(" ")
    private val filter = JComboBox(arrayOf("tutti", "semantic", "episodic", "event"))
    private val model = object : DefaultTableModel(arrayOf("Data", "Livello", "Confidenza", "Stato", "Contenuto"), 0) {
        override fun isCellEditable(row: Int, column: Int) = false
    }
    private val table = JTable(model).apply { selectionModel.selectionMode = ListSelectionModel.SINGLE_SELECTION; autoCreateRowSorter = true }
    private val detail = monoArea(8, 40)
    private var shown: List<MemoryRecord> = emptyList()

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        val top = JPanel(BorderLayout(8, 0))
        top.add(summary, BorderLayout.CENTER)
        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        right.add(JLabel("Livello:")); right.add(filter)
        top.add(right, BorderLayout.EAST)
        add(top, BorderLayout.NORTH)

        table.columnModel.getColumn(0).preferredWidth = 120
        table.columnModel.getColumn(1).preferredWidth = 80
        table.columnModel.getColumn(2).preferredWidth = 80
        table.columnModel.getColumn(3).preferredWidth = 90
        table.columnModel.getColumn(4).preferredWidth = 600
        val split = JSplitPane(JSplitPane.VERTICAL_SPLIT, JScrollPane(table), JScrollPane(detail))
        split.resizeWeight = 0.6
        add(split, BorderLayout.CENTER)

        val buttons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4))
        fun btn(text: String, action: () -> Unit) = JButton(text).also { it.addActionListener { action() }; buttons.add(it) }
        btn("Aggiorna") { ctl.refreshMemory() }
        btn("Elimina nodo") { deleteSelected() }
        btn("Svuota episodica") { confirmClear("episodic", "tutti i nodi episodici") }
        btn("Svuota tutto") { confirmClear(null, "TUTTA la memoria a lungo termine") }
        btn("Vettorizza") { ctl.embedPending() }
        btn("Esporta…") { export() }
        btn("Importa…") { import() }
        add(buttons, BorderLayout.SOUTH)

        filter.addActionListener { fill() }
        table.selectionModel.addListSelectionListener { if (!it.valueIsAdjusting) showDetail() }
        ctl.memory.onEdt(c) { info ->
            summary.text = "<html><b>${info.total}</b> nodi · " + info.byLayer.entries.joinToString(" · ") { "${it.key}: ${it.value}" } +
                " · senza vettore: ${info.pendingEmbedding} · confidenza media ${"%.2f".format(info.averageConfidence)}" +
                (if (info.resonance.isNotBlank()) "<br><small>${info.resonance}</small>" else "") + "</html>"
            fill()
        }
    }

    private fun fill() {
        val f = filter.selectedItem as String
        shown = ctl.memory.value.records.filter { f == "tutti" || it.layer == f }
        model.rowCount = 0
        for (r in shown) {
            model.addRow(arrayOf(r.timestamp.take(16).replace('T', ' '), r.layer + if (r.consolidated) " ✓" else "", "%.2f".format(r.confidence), r.validationStatus, r.content.replace(Regex("\\s+"), " ").take(220)))
        }
        detail.text = ""
    }

    private fun selected(): MemoryRecord? {
        val row = table.selectedRow
        if (row < 0) return null
        return shown.getOrNull(table.convertRowIndexToModel(row))
    }

    private fun showDetail() {
        val r = selected() ?: return
        detail.text = "${r.id}  ·  ${r.layer}${if (r.consolidated) " (consolidato)" else ""}  ·  ${r.timestamp}\n" +
            "confidenza ${"%.2f".format(r.confidence)} · criticità ${"%.1f".format(r.criticality)} · accessi ${r.accessCount} · origine ${r.sourceAgent}\n\n${r.content}"
        detail.caretPosition = 0
    }

    private fun deleteSelected() {
        val r = selected() ?: run { JOptionPane.showMessageDialog(this, "Seleziona prima un nodo."); return }
        if (JOptionPane.showConfirmDialog(this, "Eliminare questo nodo?\n\n" + r.content.take(200), "Elimina", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) ctl.deleteRecord(r.id)
    }

    private fun confirmClear(layer: String?, what: String) {
        if (JOptionPane.showConfirmDialog(this, "Eliminare $what? L'operazione non si annulla.", "Svuota memoria", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.YES_OPTION) ctl.clearMemory(layer)
    }

    private fun export() {
        val ch = JFileChooser().apply { selectedFile = File("memoria.json") }
        if (ch.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) ctl.exportMemory(ch.selectedFile)
    }

    private fun import() {
        val ch = JFileChooser()
        if (ch.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) ctl.importMemory(ch.selectedFile)
    }

    fun onShown() = ctl.refreshMemory()
}
