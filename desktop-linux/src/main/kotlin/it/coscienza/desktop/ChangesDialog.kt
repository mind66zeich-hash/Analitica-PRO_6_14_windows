package it.coscienza.desktop

import it.coscienza.core.LineDiff
import it.coscienza.core.PendingChange
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.Window
import java.awt.datatransfer.DataFlavor
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import java.net.URI
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JToggleButton
import javax.swing.ButtonGroup
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.TransferHandler

/**
 * Anteprima delle modifiche proposte: a sinistra i file con la casella «Applica», a destra il confronto
 * prima/dopo (affiancato o in una colonna). Niente viene scritto finché non si preme «Applica selezionate».
 */
class ChangesDialog(owner: Window?, private val ctl: Controller) : JDialog(owner, "Modifiche proposte", ModalityType.MODELESS) {
    private var changes: List<PendingChange> = emptyList()
    private val selected = HashSet<Int>()
    private val model = DefaultListModel<PendingChange>()
    private val files = JList(model)
    private val diff = DiffView()
    private val path = JLabel()
    private val info = JLabel()
    private val applyBtn = primaryButton("Applica selezionate", Icons.check.sized(16).colored { Color.WHITE }) { apply() }
    private val side = JToggleButton("Affiancata", true)
    private val unified = JToggleButton("Unica")

    init {
        val p = Theme.p
        val root = JPanel(BorderLayout()); root.background = p.card
        // intestazione
        val head = JPanel(BorderLayout()); head.isOpaque = false
        head.border = BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, p.line), BorderFactory.createEmptyBorder(14, 20, 14, 16))
        val title = JPanel(FlowLayout(FlowLayout.LEFT, 10, 0)); title.isOpaque = false
        title.add(JLabel("Modifiche proposte").apply { font = Theme.font(Font.BOLD, Theme.fontSize + 2f); foreground = p.ink })
        title.add(JLabel(ctl.project.value?.let { "progetto $it" } ?: "file allegati").apply { font = Theme.font(Font.PLAIN, Theme.fontSize - 2f); foreground = p.muted })
        head.add(title, BorderLayout.WEST)
        root.add(head, BorderLayout.NORTH)

        // elenco dei file
        files.selectionMode = ListSelectionModel.SINGLE_SELECTION
        files.cellRenderer = FileCell()
        files.background = if (p.dark) p.side else Color(0xF8, 0xFA, 0xFC)
        files.fixedCellHeight = -1
        files.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val i = files.locationToIndex(e.point); if (i < 0) return
                val cell = files.getCellBounds(i, i)
                if (e.x - cell.x < 40) { val id = model[i].id; if (!selected.remove(id)) selected.add(id); files.repaint(); updateInfo() }
            }
        })
        files.addKeyListener(object : java.awt.event.KeyAdapter() {
            override fun keyPressed(e: java.awt.event.KeyEvent) {
                if (e.keyCode == java.awt.event.KeyEvent.VK_SPACE) files.selectedValue?.let { if (!selected.remove(it.id)) selected.add(it.id); files.repaint(); updateInfo() }
            }
        })
        files.addListSelectionListener { if (!it.valueIsAdjusting) showSelected() }
        val left = JPanel(BorderLayout()); left.background = files.background
        left.preferredSize = Dimension(270, 10)
        left.border = BorderFactory.createMatteBorder(0, 0, 0, 1, p.line)
        left.add(JScrollPane(files).apply { border = BorderFactory.createEmptyBorder(8, 8, 8, 8); viewport.background = files.background; background = files.background }, BorderLayout.CENTER)
        left.add(JLabel("<html><div style='width:195px'>Nulla è stato ancora scritto. Prima di applicare viene fatta una copia di sicurezza: «Annulla modifiche» rimette tutto com'era.</div></html>").apply {
            font = Theme.font(Font.PLAIN, Theme.fontSize - 3f); foreground = p.muted; border = BorderFactory.createEmptyBorder(8, 16, 14, 12)
        }, BorderLayout.SOUTH)

        // confronto
        val right = JPanel(BorderLayout()); right.isOpaque = false
        val bar = JPanel(BorderLayout()); bar.isOpaque = false
        bar.border = BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, p.line), BorderFactory.createEmptyBorder(6, 16, 6, 12))
        path.font = Theme.monoFont(Theme.fontSize - 2f); path.foreground = p.ink
        bar.add(path, BorderLayout.WEST)
        val mode = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0)); mode.isOpaque = false
        val group = ButtonGroup(); group.add(side); group.add(unified)
        for (b in listOf(side, unified)) { b.putClientProperty("JButton.buttonType", "segmented"); b.font = Theme.font(Font.PLAIN, Theme.fontSize - 2f); mode.add(b); b.addActionListener { showSelected() } }
        side.putClientProperty("JButton.segmentPosition", "first"); unified.putClientProperty("JButton.segmentPosition", "last")
        bar.add(mode, BorderLayout.EAST)
        right.add(bar, BorderLayout.NORTH)
        right.add(JScrollPane(diff).apply { border = null; viewport.background = p.card; verticalScrollBar.unitIncrement = 22; horizontalScrollBar.unitIncrement = 22 }, BorderLayout.CENTER)

        val center = JPanel(BorderLayout()); center.isOpaque = false
        center.add(left, BorderLayout.WEST); center.add(right, BorderLayout.CENTER)
        root.add(center, BorderLayout.CENTER)

        // pulsanti
        val foot = JPanel(BorderLayout()); foot.background = if (p.dark) p.side else Color(0xF8, 0xFA, 0xFC)
        foot.border = BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, p.line), BorderFactory.createEmptyBorder(12, 20, 12, 16))
        info.font = Theme.font(Font.PLAIN, Theme.fontSize - 1f); info.foreground = p.ink2
        foot.add(info, BorderLayout.WEST)
        val btns = JPanel(FlowLayout(FlowLayout.RIGHT, 10, 0)); btns.isOpaque = false
        btns.add(JButton("Decidi dopo").apply { addActionListener { this@ChangesDialog.isVisible = false } })
        btns.add(JButton("Scarta tutte").apply { foreground = p.errText; addActionListener { ctl.fileCommand("scarta"); this@ChangesDialog.isVisible = false } })
        btns.add(applyBtn)
        foot.add(btns, BorderLayout.EAST)
        root.add(foot, BorderLayout.SOUTH)
        contentPane = root
        size = Dimension(1120, 680)
        setLocationRelativeTo(owner)
    }

    fun show(list: List<PendingChange>) {
        changes = list
        model.clear(); list.forEach { model.addElement(it) }
        selected.clear(); list.forEach { selected.add(it.id) }
        if (list.isNotEmpty()) files.selectedIndex = 0
        updateInfo()
        isVisible = true
        toFront()
    }

    private fun apply() {
        val ids = changes.map { it.id }.filter { it in selected }
        if (ids.isEmpty()) return
        ctl.fileCommand(if (ids.size == changes.size) "applica" else "applica " + ids.joinToString(","))
        isVisible = false
    }

    private fun updateInfo() {
        val ch = changes.filter { it.id in selected }
        info.text = "${ch.size} file selezionat${if (ch.size == 1) "o" else "i"} · +${ch.sumOf { it.added }} −${ch.sumOf { it.removed }}"
        applyBtn.isEnabled = ch.isNotEmpty()
    }

    private fun showSelected() {
        val c = files.selectedValue ?: return
        path.text = c.rel + if (c.before == null) "   (nuovo file)" else ""
        diff.setRows(LineDiff.rows(c.before, c.after, sideBySide = side.isSelected), side.isSelected)
    }

    private inner class FileCell : ListCellRenderer<PendingChange> {
        override fun getListCellRendererComponent(list: JList<out PendingChange>, v: PendingChange, index: Int, sel: Boolean, focus: Boolean): Component {
            val p = Theme.p
            val panel = object : JPanel(BorderLayout(10, 0)) {
                override fun paintComponent(g: Graphics) {
                    if (sel) rounded(g, Rectangle(0, 2, width, height - 4), 10, p.navOn, p.accentLine)
                }
            }
            panel.isOpaque = false
            panel.border = BorderFactory.createEmptyBorder(10, 10, 10, 10)
            val cb = JCheckBox(); cb.isSelected = v.id in selected; cb.isOpaque = false
            cb.verticalAlignment = SwingConstants.TOP
            panel.add(cb, BorderLayout.WEST)
            val txt = JPanel(); txt.layout = javax.swing.BoxLayout(txt, javax.swing.BoxLayout.Y_AXIS); txt.isOpaque = false
            val name = v.rel.substringAfterLast('/')
            txt.add(JLabel(name + if (v.before == null) "   NUOVO" else "").apply { font = Theme.font(Font.BOLD, Theme.fontSize - 1f); foreground = p.ink })
            val dir = v.rel.substringBeforeLast('/', "")
            if (dir.isNotEmpty()) txt.add(JLabel("$dir/").apply { font = Theme.font(Font.PLAIN, Theme.fontSize - 3f); foreground = p.muted })
            txt.add(JLabel("<html><b><font color='#%06X'>+%d</font>&nbsp;&nbsp;<font color='#%06X'>−%d</font></b></html>".format(p.addText.rgb and 0xFFFFFF, v.added, p.delText.rgb and 0xFFFFFF, v.removed)).apply { font = Theme.font(Font.PLAIN, Theme.fontSize - 2f) })
            panel.add(txt, BorderLayout.CENTER)
            return panel
        }
    }
}

/** Confronto disegnato riga per riga (veloce anche su file lunghi): affiancato o in una colonna. */
class DiffView : JComponent(), Scrollable {
    private var rows: List<LineDiff.Row> = emptyList()
    private var sideBySide = true
    private val font = Theme.monoFont(Theme.fontSize - 1.5f)
    private val fm = getFontMetrics(font)
    private val lineH = fm.height + 6
    private val numW = fm.stringWidth("00000") + 14

    init { isOpaque = true }

    fun setRows(r: List<LineDiff.Row>, side: Boolean) { rows = r; sideBySide = side; revalidate(); repaint() }

    private fun textWidth(): Int = rows.maxOfOrNull { maxOf(fm.stringWidth(it.left.orEmpty()), fm.stringWidth(it.right.orEmpty())) } ?: 0

    override fun getPreferredSize(): Dimension {
        val w = if (sideBySide) 2 * (numW + textWidth() + 24) else numW * 2 + textWidth() + 40
        return Dimension(w, 28 + rows.size * lineH + 12)
    }

    override fun paintComponent(g0: Graphics) {
        val p = Theme.p
        val g = g0 as Graphics2D
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = p.card; g.fillRect(0, 0, width, height)
        g.font = Theme.font(Font.BOLD, Theme.fontSize - 3f)
        g.color = p.muted
        val half = if (sideBySide) width / 2 else width
        if (sideBySide) { g.drawString("PRIMA", numW + 8, 18); g.drawString("DOPO", half + numW + 8, 18) }
        g.font = font
        val clip = g.clipBounds ?: Rectangle(0, 0, width, height)
        val first = maxOf(0, (clip.y - 28) / lineH)
        val last = minOf(rows.size - 1, (clip.y + clip.height - 28) / lineH + 1)
        for (i in first..last) {
            val r = rows[i]
            val y = 28 + i * lineH
            val base = y + (lineH + fm.ascent - fm.descent) / 2
            if (r.kind == '…') {
                g.color = p.gapBg; g.fillRect(0, y, width, lineH)
                g.color = p.muted; g.drawString("⋯  ${r.left}", numW + 8, base); continue
            }
            if (sideBySide) {
                cell(g, 0, half, y, base, r.leftNo, r.left, when (r.kind) { '-', '~' -> 'd'; '+' -> 'e'; else -> ' ' })
                cell(g, half, width - half, y, base, r.rightNo, r.right, when (r.kind) { '+', '~' -> 'a'; '-' -> 'e'; else -> ' ' })
            } else {
                val kind = when (r.kind) { '-' -> 'd'; '+' -> 'a'; else -> ' ' }
                val bg = when (kind) { 'd' -> p.delBg; 'a' -> p.addBg; else -> null }
                if (bg != null) { g.color = bg; g.fillRect(0, y, width, lineH) }
                g.color = p.muted
                r.leftNo?.let { g.drawString(it.toString().padStart(5), 4, base) }
                r.rightNo?.let { g.drawString(it.toString().padStart(5), numW, base) }
                g.color = when (kind) { 'd' -> p.delText; 'a' -> p.addText; else -> p.ink }
                g.drawString((if (kind == 'd') "- " else if (kind == 'a') "+ " else "  ") + (r.left ?: r.right).orEmpty().replace("\t", "    "), numW * 2 + 6, base)
            }
        }
        if (sideBySide) { g.color = p.line; g.fillRect(half, 0, 1, height) }
    }

    private fun cell(g: Graphics2D, x: Int, w: Int, y: Int, base: Int, no: Int?, text: String?, kind: Char) {
        val p = Theme.p
        val bg = when (kind) { 'd' -> p.delBg; 'a' -> p.addBg; 'e' -> p.gapBg; else -> null }
        if (bg != null) { g.color = bg; g.fillRect(x, y, w, lineH) }
        if (no != null) { g.color = p.muted; g.drawString(no.toString().padStart(5), x + 4, base) }
        if (text != null) {
            g.color = when (kind) { 'd' -> p.delText; 'a' -> p.addText; else -> p.ink }
            val old = g.clip; g.clipRect(x, y, w - 4, lineH)
            g.drawString(text.replace("\t", "    "), x + numW + 8, base)
            g.clip = old
        }
    }

    override fun getPreferredScrollableViewportSize(): Dimension = Dimension(700, 400)
    override fun getScrollableUnitIncrement(r: Rectangle, o: Int, d: Int) = lineH
    override fun getScrollableBlockIncrement(r: Rectangle, o: Int, d: Int) = r.height - lineH
    override fun getScrollableTracksViewportWidth() = sideBySide || (parent != null && parent.width > preferredSize.width)
    override fun getScrollableTracksViewportHeight() = parent != null && parent.height > preferredSize.height
}

/**
 * Accetta file trascinati (dal file manager) su un componente e, per tutto il resto (testo, copia/incolla),
 * usa il gestore originale del componente.
 */
class FileDropHandler(
    private val delegate: TransferHandler?,
    private val onImage: ((java.awt.Image) -> Unit)? = null,
    private val onFiles: (List<File>) -> Unit
) : TransferHandler() {
    private val uriList = DataFlavor("text/uri-list;class=java.lang.String")

    private fun hasFiles(s: TransferSupport) = s.isDataFlavorSupported(DataFlavor.javaFileListFlavor) || s.isDataFlavorSupported(uriList)

    /** Immagine negli appunti o trascinata (es. una schermata), senza testo: si allega come immagine. */
    private fun hasImage(s: TransferSupport) = onImage != null && s.isDataFlavorSupported(DataFlavor.imageFlavor) && !s.isDataFlavorSupported(DataFlavor.stringFlavor)

    override fun canImport(s: TransferSupport): Boolean = hasFiles(s) || hasImage(s) || delegate?.canImport(s) == true

    override fun importData(s: TransferSupport): Boolean {
        if (hasFiles(s)) {
            val files: List<File> = try {
                if (s.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    (s.transferable.getTransferData(DataFlavor.javaFileListFlavor) as List<*>).filterIsInstance<File>()
                } else {
                    (s.transferable.getTransferData(uriList) as String).lineSequence().map { it.trim() }
                        .filter { it.startsWith("file:") }.mapNotNull { runCatching { File(URI(it)) }.getOrNull() }.toList()
                }
            } catch (e: Exception) { emptyList() }
            if (files.isNotEmpty()) { onFiles(files); return true }
            return false
        }
        if (hasImage(s)) {
            val img = try { s.transferable.getTransferData(DataFlavor.imageFlavor) as? java.awt.Image } catch (e: Exception) { null }
            if (img != null) { onImage?.invoke(img); return true }
        }
        return delegate?.importData(s) ?: false
    }

    override fun getSourceActions(c: JComponent): Int = delegate?.getSourceActions(c) ?: NONE
    override fun exportAsDrag(comp: JComponent, e: java.awt.event.InputEvent, action: Int) { delegate?.exportAsDrag(comp, e, action) }
    override fun exportToClipboard(comp: JComponent, clip: java.awt.datatransfer.Clipboard, action: Int) { delegate?.exportToClipboard(comp, clip, action) }
}
