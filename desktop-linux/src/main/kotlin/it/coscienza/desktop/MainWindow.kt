package it.coscienza.desktop

import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.Timer

/** Finestra principale: barra laterale (sezioni e contesto) e pagina della sezione scelta. */
class MainWindow(private val c: DesktopContainer, private val ctl: Controller) : JFrame("Coscienza Analitica") {
    private val toast = JLabel(" ")
    private var toastTimer: Timer? = null
    private var current = "Chat"
    lateinit var chat: ChatPanel
        private set

    init {
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        iconImages = listOf(16, 32, 48, 64, 128).map { appIcon(it) }
        minimumSize = Dimension(980, 640)
        setSize(1280, 820)
        setLocationRelativeTo(null)
        build()
        ctl.onThemeChanged = {
            SwingUtilities.invokeLater {
                Theme.apply(c.config.str("APPEARANCE.theme", "chiaro"))
                c.resetUiScope()
                build()
            }
        }
        addWindowListener(object : WindowAdapter() {
            override fun windowActivated(e: WindowEvent) { c.foreground = true }
            override fun windowDeactivated(e: WindowEvent) { c.foreground = false }
            override fun windowClosing(e: WindowEvent) { c.shutdown(); dispose(); System.exit(0) }
        })
        ctl.refreshSidebar()
    }

    /** Crea (o ricrea, al cambio di tema) tutti i pannelli. */
    private fun build() {
        contentPane.removeAll()
        contentPane.background = Theme.p.bg
        chat = ChatPanel(c, ctl)
        val memory = MemoryPanel(c, ctl)
        val scripts = ScriptsPanel(ctl)
        val stats = StatsPanel(c, ctl)
        val settings = SettingsPanel(ctl)
        val cards = CardLayout()
        val pages = JPanel(cards)
        pages.add(chat, "Chat")
        pages.add(page("Memoria", "Ricordi semantici, episodici ed eventi. Seleziona un ricordo per leggerlo intero.", memory), "Memoria")
        pages.add(page("Copioni", "Il testo integrale di ogni risposta, un file per ciascuna.", scripts), "Copioni")
        pages.add(page("Stato e registro", "Quote dei modelli, transazioni e registro: qui vedi quale modello ha risposto e perché.", stats), "Stato")
        pages.add(settings, "Impostazioni")
        val side = Sidebar(c, ctl) { name ->
            current = name
            cards.show(pages, name)
            when (name) { "Memoria" -> memory.onShown(); "Copioni" -> scripts.reload(); "Stato" -> stats.onShown() }
        }
        val body = JPanel(BorderLayout())
        body.add(side, BorderLayout.WEST)
        body.add(pages, BorderLayout.CENTER)
        toast.border = BorderFactory.createEmptyBorder(4, 16, 6, 16)
        toast.foreground = Theme.p.muted
        toast.font = Theme.font(Font.PLAIN, Theme.fontSize - 2f)
        val bar = object : JPanel(BorderLayout()) {
            override fun paintComponent(g: Graphics) { g.color = Theme.p.side; g.fillRect(0, 0, width, height); g.color = Theme.p.line; g.fillRect(0, 0, width, 1) }
        }
        bar.add(toast, BorderLayout.CENTER)
        contentPane.layout = BorderLayout()
        contentPane.add(body, BorderLayout.CENTER)
        contentPane.add(bar, BorderLayout.SOUTH)
        ctl.toast.onEdt(c) { msg ->
            toast.text = if (msg.isBlank()) " " else msg
            toastTimer?.stop()
            toastTimer = Timer(8000) { toast.text = " " }.also { it.isRepeats = false; it.start() }
        }
        side.select(current)
        cards.show(pages, current)
        contentPane.revalidate(); contentPane.repaint()
    }

    /** Pagina con titolo e sottotitolo, nello stile della chat. */
    private fun page(title: String, subtitle: String, content: JComponent): JComponent {
        val p = JPanel(BorderLayout()); p.background = Theme.p.bg
        val head = JPanel(); head.layout = BoxLayout(head, BoxLayout.Y_AXIS); head.isOpaque = false
        head.border = BorderFactory.createEmptyBorder(22, 28, 10, 28)
        head.add(JLabel(title).apply { font = Theme.font(Font.BOLD, Theme.fontSize + 6f); foreground = Theme.p.ink })
        head.add(Box.createVerticalStrut(4))
        head.add(JLabel(subtitle).apply { font = Theme.font(Font.PLAIN, Theme.fontSize - 1f); foreground = Theme.p.muted })
        p.add(head, BorderLayout.NORTH)
        content.border = BorderFactory.createEmptyBorder(4, 20, 16, 20)
        content.isOpaque = false
        p.add(content, BorderLayout.CENTER)
        return p
    }

    companion object {
        /** Icona dell'app: quadrato arrotondato blu con il simbolo della coscienza. */
        fun appIcon(n: Int): BufferedImage {
            val img = BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = Color(0x3B, 0x6E, 0xA8); g.fillRoundRect(0, 0, n, n, n / 3, n / 3)
            Icons.sparkle.sized((n * 0.64).toInt()).colored { Color.WHITE }.paintIcon(null, g, (n * 0.18).toInt(), (n * 0.18).toInt())
            g.dispose()
            return img
        }
    }
}

/** Barra laterale: marchio, sezioni, riquadri di contesto (progetto, caso, modello), token, Sleep e tema. */
class Sidebar(private val c: DesktopContainer, private val ctl: Controller, private val onNav: (String) -> Unit) : JPanel() {
    private val items = LinkedHashMap<String, NavItem>()
    private val ctxBox = JPanel()
    private val tokenLabel = JLabel()
    private val tokenBar = object : JComponent() {
        var frac = 0.0
        override fun getPreferredSize() = Dimension(200, 6)
        override fun getMaximumSize() = Dimension(Int.MAX_VALUE, 6)
        override fun paintComponent(g: Graphics) {
            rounded(g, Rectangle(0, 0, width, 6), 6, Theme.p.line, null)
            val w = (width * frac.coerceIn(0.0, 1.0)).toInt()
            if (w > 0) rounded(g, Rectangle(0, 0, maxOf(6, w), 6), 6, if (frac > 0.8) Theme.p.warnText else Theme.p.accent, null)
        }
    }

    init {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = BorderFactory.createEmptyBorder(18, 14, 16, 14)
        preferredSize = Dimension(252, 10)
        // marchio
        val brand = JPanel(BorderLayout(10, 0)); brand.isOpaque = false; brand.alignmentX = LEFT_ALIGNMENT
        brand.border = BorderFactory.createEmptyBorder(0, 6, 0, 0)
        brand.add(JLabel(javax.swing.ImageIcon(MainWindow.appIcon(34))), BorderLayout.WEST)
        val names = JPanel(); names.layout = BoxLayout(names, BoxLayout.Y_AXIS); names.isOpaque = false
        names.add(JLabel("Coscienza").apply { font = Theme.font(Font.BOLD, Theme.fontSize + 1f); foreground = Theme.p.ink })
        names.add(JLabel("Analitica 6.18").apply { font = Theme.font(Font.PLAIN, Theme.fontSize - 2f); foreground = Theme.p.muted })
        brand.add(names, BorderLayout.CENTER)
        brand.maximumSize = Dimension(Int.MAX_VALUE, 40)
        add(brand); add(Box.createVerticalStrut(18))
        // sezioni
        for ((key, label, icon) in listOf(
            Triple("Chat", "Chat", Icons.chat), Triple("Memoria", "Memoria", Icons.memory), Triple("Copioni", "Copioni", Icons.file),
            Triple("Stato", "Stato e registro", Icons.chart), Triple("Impostazioni", "Impostazioni", Icons.gear)
        )) {
            val it = NavItem(label, icon) { select(key); onNav(key) }
            items[key] = it; add(it); add(Box.createVerticalStrut(2))
        }
        add(Box.createVerticalStrut(18))
        add(caption("CONTESTO"))
        add(Box.createVerticalStrut(8))
        ctxBox.layout = BoxLayout(ctxBox, BoxLayout.Y_AXIS); ctxBox.isOpaque = false; ctxBox.alignmentX = LEFT_ALIGNMENT
        add(ctxBox)
        add(Box.createVerticalGlue())
        // token, Sleep, tema
        val tok = JPanel(BorderLayout()); tok.isOpaque = false; tok.alignmentX = LEFT_ALIGNMENT; tok.maximumSize = Dimension(Int.MAX_VALUE, 20)
        tok.border = BorderFactory.createEmptyBorder(0, 6, 0, 6)
        tok.add(JLabel("Token").apply { font = Theme.font(Font.PLAIN, Theme.fontSize - 2f); foreground = Theme.p.muted }, BorderLayout.WEST)
        tokenLabel.font = Theme.font(Font.PLAIN, Theme.fontSize - 2f); tokenLabel.foreground = Theme.p.muted
        tok.add(tokenLabel, BorderLayout.EAST)
        add(tok); add(Box.createVerticalStrut(6))
        val barWrap = JPanel(BorderLayout()); barWrap.isOpaque = false; barWrap.alignmentX = LEFT_ALIGNMENT
        barWrap.border = BorderFactory.createEmptyBorder(0, 6, 0, 6); barWrap.add(tokenBar); barWrap.maximumSize = Dimension(Int.MAX_VALUE, 6)
        add(barWrap); add(Box.createVerticalStrut(12))
        val btns = JPanel(java.awt.GridLayout(1, 2, 6, 0)); btns.isOpaque = false; btns.alignmentX = LEFT_ALIGNMENT; btns.maximumSize = Dimension(Int.MAX_VALUE, 38)
        btns.add(JButton("Sleep", Icons.moon.sized(16)).apply { toolTipText = "Consolida la memoria, svuota la chat e azzera la memoria di lavoro"; addActionListener { ctl.sleepNow() } })
        btns.add(JButton(if (Theme.p.dark) "Chiaro" else "Scuro", Icons.sparkle.sized(16)).apply { toolTipText = "Passa al tema ${if (Theme.p.dark) "chiaro" else "scuro"}"; addActionListener { ctl.toggleTheme() } })
        add(btns)

        ctl.sidebar.onEdt(c) { renderContext(it) }
        ctl.engineState.onEdt(c) { s ->
            if (s != null) {
                tokenLabel.text = fmtTokens(s.tokensConsumed) + " / " + fmtTokens(s.tokenBudget.toLong())
                tokenBar.frac = if (s.tokenBudget > 0) s.tokensConsumed.toDouble() / s.tokenBudget else 0.0
                tokenBar.repaint()
            }
        }
    }

    override fun paintComponent(g: Graphics) {
        g.color = Theme.p.side; g.fillRect(0, 0, width, height)
        g.color = Theme.p.line; g.fillRect(width - 1, 0, 1, height)
    }

    fun select(key: String) { items.forEach { (k, v) -> v.active = k == key; v.repaint() } }

    private fun caption(t: String) = JLabel(t).apply {
        font = Theme.font(Font.BOLD, Theme.fontSize - 3f); foreground = Theme.p.muted; alignmentX = LEFT_ALIGNMENT
        border = BorderFactory.createEmptyBorder(0, 6, 0, 0)
    }

    private fun renderContext(s: SidebarInfo) {
        ctxBox.removeAll()
        ctxBox.add(card(Icons.folder, s.project ?: "Nessun progetto", if (s.project != null) "Progetto · ${s.projectFiles} file di testo" else "Apri una cartella dalla chat", null) { ctl.requestProject() })
        ctxBox.add(Box.createVerticalStrut(8))
        if (s.caseId != null) ctxBox.add(card(null, s.caseId, listOf(s.caseTitle, s.caseDetail).filter { it.isNotBlank() }.joinToString(" · "), s.caseState) { ctl.send("casi") })
        else ctxBox.add(card(null, "Nessun caso aperto", "Scrivi «analizza:» e il problema", null) { ctl.send("casi") })
        ctxBox.add(Box.createVerticalStrut(8))
        ctxBox.add(card(Icons.dot.colored { if (s.local) Color(0x2E, 0x9D, 0x5B) else Theme.p.accent }, s.model.ifBlank { "Modello" }, s.modelDetail, null, null))
        ctxBox.add(Box.createVerticalStrut(8))
        ctxBox.add(card(Icons.memory.sized(15), "${s.memoryNodes} ricordi", "Memoria a lungo termine", null) { onNav("Memoria"); select("Memoria") })
        ctxBox.revalidate(); ctxBox.repaint()
    }

    private fun card(icon: javax.swing.Icon?, title: String, detail: String, badge: String?, click: (() -> Unit)?): JComponent {
        val p = object : JPanel(BorderLayout(0, 3)) {
            var hover = false
            override fun paintComponent(g: Graphics) = rounded(g, Rectangle(0, 0, width, height), 12, if (hover && click != null) Theme.p.navOn else Theme.p.card, Theme.p.line)
        }
        p.isOpaque = false; p.alignmentX = LEFT_ALIGNMENT
        p.border = BorderFactory.createEmptyBorder(9, 11, 9, 11)
        val top = JPanel(BorderLayout(6, 0)); top.isOpaque = false
        top.add(JLabel(UiText.ellipsize(title, 24), icon, SwingConstants.LEFT).apply { font = Theme.font(Font.BOLD, Theme.fontSize - 1f); foreground = Theme.p.ink; iconTextGap = 7 }, BorderLayout.CENTER)
        if (!badge.isNullOrBlank()) top.add(object : JLabel(badge) {
            override fun paintComponent(g: Graphics) { rounded(g, Rectangle(0, 0, width, height), 999, Theme.p.warnBg, null); super.paintComponent(g) }
        }.apply { font = Theme.font(Font.BOLD, Theme.fontSize - 4f); foreground = Theme.p.warnText; border = BorderFactory.createEmptyBorder(2, 7, 2, 7) }, BorderLayout.EAST)
        p.add(top, BorderLayout.NORTH)
        p.add(JLabel("<html><body style='width:165px'>${Markdown.escape(detail)}</body></html>").apply { font = Theme.font(Font.PLAIN, Theme.fontSize - 3f); foreground = Theme.p.muted }, BorderLayout.CENTER)
        p.maximumSize = Dimension(Int.MAX_VALUE, p.preferredSize.height)
        if (click != null) {
            p.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            p.addMouseListener(object : MouseAdapter() {
                override fun mouseEntered(e: MouseEvent) { p.hover = true; p.repaint() }
                override fun mouseExited(e: MouseEvent) { p.hover = false; p.repaint() }
                override fun mouseClicked(e: MouseEvent) { click() }
            })
        }
        return p
    }

    private class NavItem(label: String, icon: StrokeIcon, private val action: () -> Unit) : JButton(label) {
        var active = false
            set(v) { field = v; foreground = if (v) Theme.p.accentText else Theme.p.ink2; font = Theme.font(if (v) Font.BOLD else Font.PLAIN) }
        private var hover = false
        init {
            this.icon = icon.sized(18).colored { if (active) Theme.p.accentText else Theme.p.ink2 }
            horizontalAlignment = SwingConstants.LEFT
            iconTextGap = 10
            isContentAreaFilled = false; isBorderPainted = false; isFocusPainted = true
            border = BorderFactory.createEmptyBorder(9, 10, 9, 10)
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 40)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addActionListener { action() }
            active = false
            addMouseListener(object : MouseAdapter() {
                override fun mouseEntered(e: MouseEvent) { hover = true; repaint() }
                override fun mouseExited(e: MouseEvent) { hover = false; repaint() }
            })
        }
        override fun paintComponent(g: Graphics) {
            val fill = when { active -> Theme.p.navOn; hover -> if (Theme.p.dark) Color(0x22, 0x29, 0x33) else Color(0xF1, 0xF4, 0xF8); else -> null }
            if (fill != null) rounded(g, Rectangle(0, 0, width, height), 10, fill, null)
            super.paintComponent(g)
        }
    }
}

object UiText {
    fun ellipsize(s: String, n: Int) = if (s.length <= n) s else s.take(n - 1) + "…"
}
