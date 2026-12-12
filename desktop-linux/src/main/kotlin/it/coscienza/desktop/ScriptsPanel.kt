package it.coscienza.desktop

import java.awt.BorderLayout
import java.awt.FlowLayout
import java.io.File
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.ListSelectionModel

/** Copioni: il testo integrale delle risposte, conservato su file. */
class ScriptsPanel(private val ctl: Controller) : JPanel(BorderLayout(0, 6)) {
    private val listModel = DefaultListModel<File>()
    private val list = JList(listModel).apply { selectionMode = ListSelectionModel.SINGLE_SELECTION }
    private val text = monoArea(20, 60)

    init {
        border = BorderFactory.createEmptyBorder(8, 8, 8, 8)
        list.cellRenderer = object : javax.swing.DefaultListCellRenderer() {
            override fun getListCellRendererComponent(l: JList<*>?, v: Any?, i: Int, s: Boolean, f: Boolean) =
                super.getListCellRendererComponent(l, (v as File).name, i, s, f)
        }
        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, JScrollPane(list), JScrollPane(text))
        split.dividerLocation = 260
        add(split, BorderLayout.CENTER)
        val buttons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 4))
        buttons.add(JButton("Aggiorna").also { it.addActionListener { reload() } })
        buttons.add(JButton("Elimina copione").also { it.addActionListener { delete() } })
        add(buttons, BorderLayout.SOUTH)
        list.addListSelectionListener {
            if (!it.valueIsAdjusting) list.selectedValue?.let { f ->
                text.text = try { f.readText(Charsets.UTF_8) } catch (e: Exception) { "Lettura non riuscita: ${e.message}" }
                text.caretPosition = 0
            }
        }
    }

    fun reload() {
        listModel.clear()
        ctl.scripts().forEach { listModel.addElement(it) }
        text.text = ""
    }

    private fun delete() {
        val f = list.selectedValue ?: return
        if (JOptionPane.showConfirmDialog(this, "Eliminare ${f.name}?", "Elimina", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) { f.delete(); reload() }
    }
}
