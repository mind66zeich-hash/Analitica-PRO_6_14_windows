package it.coscienza.desktop

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.datatransfer.StringSelection
import java.awt.event.ActionEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextPane
import javax.swing.Scrollable
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.event.HyperlinkEvent
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants
import javax.swing.text.View
import javax.swing.text.html.HTMLEditorKit

// ════════════════════════════════════════════════════════════════════
//  Chat a fumetti: messaggi in riquadri, Markdown, blocchi di codice,
//  scheda delle modifiche proposte, indicatore «sta scrivendo».
// ════════════════════════════════════════════════════════════════════

private const val MARGIN = 28
private const val AVATAR = 30
private const val PAD_X = 16
private const val PAD_Y = 12
private const val GAP = 10

fun rounded(g: Graphics, r: Rectangle, arc: Int, fill: Color?, border: Color?) {
    val g2 = g.create() as Graphics2D
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    if (fill != null) { g2.color = fill; g2.fillRoundRect(r.x, r.y, r.width, r.height, arc, arc) }
    if (border != null) { g2.color = border; g2.stroke = BasicStroke(1f); g2.drawRoundRect(r.x, r.y, r.width - 1, r.height - 1, arc, arc) }
    g2.dispose()
}

/** Pulsante piatto con icona (stile FlatLaf «borderless» o «toolbar»). */
fun flatButton(text: String?, icon: javax.swing.Icon?, tip: String? = null, action: (ActionEvent) -> Unit): JButton = JButton(text, icon).apply {
    putClientProperty("JButton.buttonType", "borderless")
    toolTipText = tip
    if (text == null && tip != null) accessibleContext.accessibleName = tip
    isFocusable = true
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    addActionListener(action)
}

/** Pulsante pieno con il colore d'accento. */
fun primaryButton(text: String, icon: javax.swing.Icon? = null, action: (ActionEvent) -> Unit): JButton = JButton(text, icon).apply {
    putClientProperty("FlatLaf.style", "background: \$Component.accentColor; foreground: #ffffff; borderWidth: 0; focusWidth: 0; font: bold")
    horizontalTextPosition = SwingConstants.LEFT
    iconTextGap = 8
    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    addActionListener(action)
}

/** Un pezzo del contenuto di un fumetto: sa la sua larghezza naturale e l'altezza a una larghezza data. */
private interface Part {
    val comp: JComponent
    fun natural(): Int
    fun heightAt(w: Int): Int
}

private fun htmlPane(bodyHtml: String, fg: Color, linkColor: Color, small: Boolean = false, italic: Boolean = false): JEditorPane {
    val p = Theme.p
    val pane = JEditorPane()
    val kit = HTMLEditorKit()
    pane.editorKit = kit
    val fs = Theme.fontSize - if (small) 1 else 0
    val hex = { c: Color -> "#%06X".format(c.rgb and 0xFFFFFF) }
    kit.styleSheet.addRule("body { color: ${hex(fg)}; margin: 0; ${if (italic) "font-style: italic;" else ""} }")
    kit.styleSheet.addRule("p { margin-top: 0; margin-bottom: 0; }")
    kit.styleSheet.addRule("p.h1 { font-size: ${fs + 5}pt; font-weight: bold; }")
    kit.styleSheet.addRule("p.h2 { font-size: ${fs + 3}pt; font-weight: bold; }")
    kit.styleSheet.addRule("p.h3 { font-size: ${fs + 1}pt; font-weight: bold; }")
    kit.styleSheet.addRule("code { font-family: '${Theme.mono}'; font-size: ${fs - 1}pt; background-color: ${hex(if (fg == p.userInk) p.accentText else p.codeInline)}; }")
    kit.styleSheet.addRule("a { color: ${hex(linkColor)}; }")
    kit.styleSheet.addRule("ul, ol { margin-top: 0; margin-bottom: 0; margin-left: 18px; }")
    kit.styleSheet.addRule("li { margin-bottom: 3px; }")
    kit.styleSheet.addRule("div.quote { color: ${hex(p.muted)}; margin-left: 4px; padding-left: 10px; border-left: 3px solid ${hex(p.line)}; }")
    kit.styleSheet.addRule("table { border-collapse: collapse; } th { font-weight: bold; text-align: left; border-bottom: 1px solid ${hex(p.line)}; } td { border-bottom: 1px solid ${hex(p.line)}; }")
    pane.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
    pane.font = Theme.font(Font.PLAIN, fs.toFloat())
    pane.foreground = fg
    pane.isEditable = false
    pane.isOpaque = false
    pane.border = null
    pane.background = Color(0, 0, 0, 0)
    pane.text = "<html><body>$bodyHtml</body></html>"
    pane.addHyperlinkListener { e ->
        if (e.eventType == HyperlinkEvent.EventType.ACTIVATED) try { java.awt.Desktop.getDesktop().browse(e.url.toURI()) } catch (_: Exception) {}
    }
    return pane
}

private class HtmlPart(val pane: JEditorPane) : Part {
    override val comp: JComponent get() = pane
    private var nat = -1
    override fun natural(): Int {
        if (nat < 0) {
            pane.setSize(20000, 1)
            val v = pane.ui.getRootView(pane)
            nat = Math.ceil(v.getPreferredSpan(View.X_AXIS).toDouble()).toInt() + 2
        }
        return nat
    }
    override fun heightAt(w: Int): Int { pane.setSize(w, 1); return pane.preferredSize.height }
}

/** Testo del codice senza a capo automatico (si scorre in orizzontale). */
private class NoWrapPane : JTextPane() {
    override fun getScrollableTracksViewportWidth(): Boolean = parent == null || parent.width >= ui.getPreferredSize(this).width
}

private class CodePart(seg: Markdown.Seg.Code) : Part {
    private val text = seg.code
    private val lines = text.split('\n')
    private val pane = NoWrapPane()
    private val scroll = JScrollPane(pane)
    private val panel = object : JPanel(null) {
        override fun paintComponent(g: Graphics) = rounded(g, Rectangle(0, 0, width, height), 12, Theme.p.codeBg, null)
        override fun doLayout() {
            header.setBounds(12, 4, width - 24, HEADER - 4)
            scroll.setBounds(0, HEADER, width, height - HEADER - 4)
        }
    }
    private val header = JPanel(java.awt.BorderLayout())
    private val font = Theme.monoFont()
    private val lineH = pane.getFontMetrics(font).height
    private val charW = pane.getFontMetrics(font).charWidth('m')

    init {
        pane.font = font
        pane.isEditable = false
        pane.background = Theme.p.codeBg
        pane.foreground = Theme.p.codeInk
        pane.caretColor = Theme.p.codeInk
        pane.border = BorderFactory.createEmptyBorder(2, 14, 8, 14)
        val doc = pane.styledDocument
        val base = SimpleAttributeSet().also { StyleConstants.setForeground(it, Theme.p.codeInk); StyleConstants.setFontFamily(it, Theme.mono) }
        val colors = mapOf('c' to Color(0x8B949E), 's' to Color(0xA5D6FF), 'n' to Color(0x79C0FF), 'k' to Color(0xFF7B72))
        for ((li, line) in lines.withIndex()) {
            val color = when {
                seg.label.isNotEmpty() && line.trimStart().startsWith("<<<<<<<") -> Color(0xFFA198)
                seg.label.isNotEmpty() && (line.trimStart().startsWith(">>>>>>>") || line.trim().matches(Regex("={5,9}"))) -> Color(0x7EE787)
                seg.lang.lowercase() == "diff" && line.startsWith("+") -> Color(0x7EE787)
                seg.lang.lowercase() == "diff" && line.startsWith("-") -> Color(0xFFA198)
                else -> null
            }
            if (color != null) {
                doc.insertString(doc.length, line, SimpleAttributeSet(base).also { StyleConstants.setForeground(it, color) })
            } else {
                var pos = 0
                for ((a, b, kind) in Markdown.tokens(line, seg.lang)) {
                    if (a > pos) doc.insertString(doc.length, line.substring(pos, a), base)
                    doc.insertString(doc.length, line.substring(a, b), SimpleAttributeSet(base).also { StyleConstants.setForeground(it, colors[kind]); if (kind == 'k') StyleConstants.setBold(it, false) })
                    pos = b
                }
                if (pos < line.length) doc.insertString(doc.length, line.substring(pos), base)
            }
            if (li < lines.size - 1) doc.insertString(doc.length, "\n", base)
        }
        pane.caretPosition = 0
        scroll.border = null
        scroll.isOpaque = false
        scroll.viewport.isOpaque = false
        scroll.verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_NEVER
        scroll.horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED
        scroll.horizontalScrollBar.unitIncrement = 24
        header.isOpaque = false
        val label = JLabel(seg.label.ifEmpty { seg.lang.ifEmpty { "codice" } })
        label.foreground = Color(0x8B949E); label.font = Theme.font(Font.PLAIN, Theme.fontSize - 2f)
        header.add(label, java.awt.BorderLayout.WEST)
        val copy = flatButton("Copia", Icons.copy.sized(14).colored { Color(0xB8C2CF) }, "Copia il codice") {
            java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
            (it.source as JButton).text = "Copiato"
            Timer(1500) { _ -> (it.source as JButton).text = "Copia" }.apply { isRepeats = false; start() }
        }
        copy.foreground = Color(0xB8C2CF); copy.font = Theme.font(Font.PLAIN, Theme.fontSize - 2f)
        header.add(copy, java.awt.BorderLayout.EAST)
        panel.isOpaque = false
        panel.add(header); panel.add(scroll)
    }

    override val comp: JComponent get() = panel
    override fun natural(): Int = (lines.maxOfOrNull { it.replace("\t", "    ").length } ?: 0) * charW + 32
    override fun heightAt(w: Int): Int = HEADER + lines.size * lineH + 14 + (if (natural() > w) 12 else 0)

    companion object { const val HEADER = 30 }
}

/** Un messaggio della chat (fumetto, avviso, scheda modifiche o «sta scrivendo»). */
class MessageRow(val msg: UiMessage?, private val ctl: Controller, private val typingPhase: () -> String = { "" }) : JPanel(null) {
    private val p = Theme.p
    private val role = msg?.role ?: "typing"
    private val parts = ArrayList<Part>()
    private val meta = JLabel()
    private val chips = ArrayList<JComponent>()
    private val actions = ArrayList<JComponent>()
    private var bubble = Rectangle()
    private var bubbleFill: Color? = null
    private var bubbleLine: Color? = null
    private var avatar: Rectangle? = null
    private var avatarColor = p.accent
    private var cacheW = -1
    private var cacheH = 0
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.ITALY)
    private var dots = 0
    private var timer: Timer? = null

    init {
        isOpaque = false
        meta.font = Theme.font(Font.PLAIN, Theme.fontSize - 3f)
        meta.foreground = p.muted
        build()
    }

    private fun stateLabel(meta: String): String = meta.split(" · ").filter { it.isNotBlank() && !it.contains("LISTENING") && !it.contains("REFLECTION") && !it.contains("TASK-ACTIVE") && !it.startsWith("T ") }.joinToString(" · ")

    private fun build() {
        val time = msg?.let { timeFmt.format(Date(it.ts)) } ?: ""
        when (role) {
            "user" -> {
                var text = msg!!.text
                val att = Regex("\\n(?:Allegati|📎):? (.+)$").find(text)
                if (att != null) {
                    text = text.substring(0, att.range.first)
                    att.groupValues[1].split(", ").forEach { name -> chips.add(chip(name)) }
                }
                for (s in Markdown.segments(text)) addSeg(s, p.userInk, Color.WHITE)
                bubbleFill = p.userBubble
                meta.text = "Tu · $time"
                meta.horizontalAlignment = SwingConstants.RIGHT
            }
            "agent", "flagged", "endogenous" -> {
                for (s in Markdown.segments(msg!!.text)) addSeg(s, p.ink, p.accentText)
                bubbleFill = p.card; bubbleLine = if (role == "flagged") p.warnText else p.line
                avatar = Rectangle()
                avatarColor = if (role == "endogenous") p.purple else p.accent
                val who = when (role) { "endogenous" -> "Pensiero spontaneo"; "flagged" -> "Coscienza · da verificare"; else -> "Coscienza" }
                val model = stateLabel(msg.meta)
                meta.text = listOf(who, model, time).filter { it.isNotBlank() }.joinToString(" · ")
                val copy = flatButton("Copia", Icons.copy.sized(13), "Copia la risposta") {
                    java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(msg.text), null)
                    ctl.toastMessage("Risposta copiata negli appunti.")
                }
                copy.font = Theme.font(Font.PLAIN, Theme.fontSize - 3f); copy.foreground = p.muted
                actions.add(copy)
            }
            "notice" -> if (msg!!.meta == "changes") buildChangesCard(msg) else {
                parts.add(HtmlPart(htmlPane(Markdown.inline(msg.text).replace("\n", "<br>"), p.muted, p.accentText, small = true, italic = false)))
                bubbleFill = if (p.dark) Color(0x1A, 0x20, 0x28) else Color(0xEC, 0xEF, 0xF3)
                meta.text = ""
            }
            "error" -> {
                parts.add(HtmlPart(htmlPane(Markdown.inline(msg!!.text).replace("\n", "<br>"), p.errText, p.errText)))
                bubbleFill = p.errBg; bubbleLine = p.errText
                meta.text = "Errore · $time"
            }
            else -> { // typing
                avatar = Rectangle()
                bubbleFill = p.card; bubbleLine = p.line
                val lbl = object : JLabel() {
                    override fun getText(): String = "●".repeat(dots + 1).padEnd(3, '○') + "   " + typingPhase().ifBlank { "Sto pensando" } + "…"
                }
                lbl.foreground = p.muted; lbl.font = Theme.font(Font.PLAIN, Theme.fontSize - 1f)
                parts.add(object : Part {
                    override val comp: JComponent = lbl
                    override fun natural(): Int = 240
                    override fun heightAt(w: Int): Int = lbl.preferredSize.height
                })
                timer = Timer(450) { dots = (dots + 1) % 3; lbl.repaint() }.also { it.start() }
            }
        }
        parts.forEach { add(it.comp) }
        add(meta); chips.forEach { add(it) }; actions.forEach { add(it) }
    }

    fun stop() { timer?.stop() }

    private fun addSeg(s: Markdown.Seg, fg: Color, link: Color) {
        when (s) {
            is Markdown.Seg.Text -> parts.add(HtmlPart(htmlPane(Markdown.html(s.md), fg, link)))
            is Markdown.Seg.Code -> parts.add(CodePart(s))
        }
    }

    private fun chip(name: String): JComponent {
        val isImg = Regex("(?i)\\.(png|jpe?g|gif|bmp|webp)$").containsMatchIn(name)
        val l = JLabel(name, (if (isImg) Icons.image else Icons.file).sized(14), SwingConstants.LEFT)
        l.font = Theme.font(Font.PLAIN, Theme.fontSize - 2f); l.foreground = p.ink2
        l.border = BorderFactory.createEmptyBorder(4, 8, 4, 10)
        val wrap = object : JPanel(java.awt.BorderLayout()) {
            override fun paintComponent(g: Graphics) = rounded(g, Rectangle(0, 0, width, height), 10, p.card, p.line)
        }
        wrap.isOpaque = false; wrap.add(l)
        return wrap
    }

    private fun buildChangesCard(m: UiMessage) {
        val count = Regex("\\d+\\)").findAll(m.text).count()
        val files = Regex("\\d+\\) (\\S+) (\\+\\d+ −\\d+)").findAll(m.text).map { "${it.groupValues[1].substringAfterLast('/')} ${it.groupValues[2]}" }.toList()
        val html = "<b>${if (count == 1) "1 modifica proposta" else "$count modifiche proposte"}</b><br><span style=\"color:#%06X\">%s</span>"
            .format(p.muted.rgb and 0xFFFFFF, Markdown.escape(files.joinToString(" · ").ifEmpty { m.text.take(160) }))
        parts.add(HtmlPart(htmlPane(html, p.ink, p.accentText)))
        bubbleFill = p.navOn; bubbleLine = p.accentLine
        avatar = Rectangle(); avatarColor = p.accent
        val pendingNow = ctl.pending.value.isNotEmpty()
        val review = JButton("Rivedi").apply { isEnabled = pendingNow; addActionListener { ctl.reviewChanges() } }
        val apply = primaryButton("Applica") { ctl.fileCommand("applica") }.apply { isEnabled = pendingNow }
        actions.add(review); actions.add(apply)
        meta.text = if (pendingNow) "Non ancora applicate · niente viene scritto senza la tua conferma" else "Già applicate o scartate"
    }

    /** Larghezza massima di un fumetto per una riga larga [w]. */
    private fun maxBubble(w: Int): Int = when (role) {
        "user" -> minOf((w * 0.62).toInt(), 760)
        "notice" -> if (msg?.meta == "changes") minOf(w - 2 * MARGIN - AVATAR - 12, 760) else minOf((w * 0.8).toInt(), 820)
        else -> minOf(w - 2 * MARGIN - AVATAR - 12, maxOf(480, minOf((w * 0.78).toInt(), 900)))
    }

    /** Dispone il contenuto per la larghezza [w]; restituisce l'altezza della riga. */
    fun measure(w: Int, apply: Boolean): Int {
        if (!apply && w == cacheW) return cacheH
        val maxB = maxOf(160, maxBubble(w))
        val natural = (parts.maxOfOrNull { it.natural() } ?: 0) + 2 * PAD_X
        val isCard = role == "notice" && msg?.meta == "changes"
        val bw = if (isCard || role == "agent" && parts.any { it is CodePart }) maxB else natural.coerceIn(60, maxB)
        val iw = bw - 2 * PAD_X
        var y = PAD_Y
        val actionsW = if (isCard) actions.sumOf { it.preferredSize.width + 8 } else 0
        val widths = parts.indices.map { k -> if (isCard && k == 0) maxOf(80, iw - actionsW) else iw }
        val heights = parts.indices.map { k -> parts[k].heightAt(widths[k]) }
        val contentH = maxOf(heights.sum() + GAP * maxOf(0, parts.size - 1), if (isCard) actions.maxOfOrNull { it.preferredSize.height } ?: 0 else 0)
        val bh = contentH + 2 * PAD_Y
        val bx = when (role) {
            "user" -> w - MARGIN - bw
            "notice" -> if (isCard) MARGIN + AVATAR + 12 else (w - bw) / 2
            "error" -> (w - bw) / 2
            else -> MARGIN + AVATAR + 12
        }
        var total = bh
        if (apply) {
            bubble = Rectangle(bx, 0, bw, bh)
            for ((k, part) in parts.withIndex()) {
                part.comp.setBounds(bx + PAD_X, y, widths[k], heights[k]); y += heights[k] + GAP
            }
            avatar?.let { it.setBounds(MARGIN, 0, AVATAR, AVATAR) }
            if (isCard) {
                var ax = bx + bw - PAD_X
                for (a in actions.reversed()) { val d = a.preferredSize; ax -= d.width; a.setBounds(ax, (bh - d.height) / 2, d.width, d.height); ax -= 8 }
            }
        }
        // allegati sotto il fumetto (messaggi dell'utente)
        if (chips.isNotEmpty()) {
            var cx = w - MARGIN
            val ch = chips.maxOf { it.preferredSize.height }
            if (apply) for (c in chips.reversed()) { val d = c.preferredSize; cx -= d.width; c.setBounds(maxOf(MARGIN, cx), total + 6, d.width, d.height); cx -= 6 }
            total += 6 + ch
        }
        if (meta.text.isNotEmpty() || (!isCard && actions.isNotEmpty())) {
            val mh = maxOf(meta.preferredSize.height, if (!isCard) actions.maxOfOrNull { it.preferredSize.height } ?: 0 else 0)
            if (apply) {
                val mw = meta.preferredSize.width
                val mx = if (role == "user") w - MARGIN - mw else bx
                meta.setBounds(mx, total + 4, mw, mh)
                var ax = mx + mw + 8
                if (!isCard) for (a in actions) { val d = a.preferredSize; a.setBounds(ax, total + 4 + (mh - d.height) / 2, d.width, d.height); ax += d.width + 4 }
            }
            total += 4 + mh
        }
        cacheW = w; cacheH = total
        return total
    }

    override fun doLayout() { measure(width, true) }

    override fun paintComponent(g: Graphics) {
        val arc = if (role == "notice" && msg?.meta != "changes") 999 else 18
        rounded(g, bubble, minOf(arc, bubble.height), bubbleFill, bubbleLine)
        avatar?.let { a ->
            val g2 = g.create() as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = avatarColor; g2.fillRoundRect(a.x, a.y, a.width, a.height, 10, 10)
            Icons.sparkle.sized(18).colored { Color.WHITE }.paintIcon(this, g2, a.x + 6, a.y + 6)
            g2.dispose()
        }
    }
}

/** Elenco dei messaggi: segue la larghezza della finestra; si aggiorna solo con i messaggi nuovi. */
class ChatList(private val ctl: Controller) : JPanel(null), Scrollable {
    private val rows = ArrayList<MessageRow>()
    private var typing: MessageRow? = null
    private var shownIds: List<Long> = emptyList()
    private val empty = EmptyState(ctl)

    init { isOpaque = false; add(empty) }

    fun setMessages(list: List<UiMessage>) {
        val ids = list.map { it.id }
        if (ids.size >= shownIds.size && ids.take(shownIds.size) == shownIds) {
            for (m in list.drop(shownIds.size)) MessageRow(m, ctl).also { rows.add(it); add(it) }
        } else {
            rows.forEach { it.stop(); remove(it) }; rows.clear()
            for (m in list) MessageRow(m, ctl).also { rows.add(it); add(it) }
        }
        shownIds = ids
        empty.isVisible = rows.isEmpty() && typing == null
        relayout()
    }

    /** Ricrea i messaggi (cambio di tema). */
    fun rebuild(list: List<UiMessage>) { shownIds = emptyList(); setMessages(list) }

    fun setTyping(on: Boolean, phase: () -> String) {
        if (on && typing == null) typing = MessageRow(null, ctl, phase).also { add(it) }
        if (!on) typing?.let { it.stop(); remove(it); typing = null }
        empty.isVisible = rows.isEmpty() && typing == null
        relayout()
    }

    private fun relayout() { revalidate(); repaint() }

    private fun all(): List<MessageRow> = rows + listOfNotNull(typing)

    override fun doLayout() {
        val w = width
        if (empty.isVisible) { empty.setBounds(0, 0, w, maxOf(height, 400)) }
        var y = 24
        for (r in all()) { val h = r.measure(w, false); r.setBounds(0, y, w, h); r.doLayout(); y += h + 18 }
    }

    override fun getPreferredSize(): Dimension {
        val w = (parent?.width ?: 800).coerceAtLeast(300)
        if (all().isEmpty()) return Dimension(w, 400)
        return Dimension(w, 24 + all().sumOf { it.measure(w, false) + 18 } + 8)
    }

    override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
    override fun getScrollableUnitIncrement(r: Rectangle, o: Int, d: Int) = 24
    override fun getScrollableBlockIncrement(r: Rectangle, o: Int, d: Int) = r.height - 40
    override fun getScrollableTracksViewportWidth() = true
    override fun getScrollableTracksViewportHeight() = parent != null && parent.height > preferredSize.height
}

/** Chat vuota: benvenuto e qualche suggerimento cliccabile. */
private class EmptyState(private val ctl: Controller) : JPanel(java.awt.GridBagLayout()) {
    init {
        isOpaque = false
        val box = JPanel(); box.layout = javax.swing.BoxLayout(box, javax.swing.BoxLayout.Y_AXIS); box.isOpaque = false
        val logo = object : JComponent() {
            override fun getPreferredSize() = Dimension(56, 56)
            override fun getMaximumSize() = preferredSize
            override fun paintComponent(g: Graphics) {
                rounded(g, Rectangle(0, 0, 56, 56), 18, Theme.p.accent, null)
                Icons.sparkle.sized(30).colored { Color.WHITE }.paintIcon(this, g, 13, 13)
            }
        }
        logo.alignmentX = Component.CENTER_ALIGNMENT
        val title = JLabel("Come posso aiutarti?").apply { font = Theme.font(Font.BOLD, Theme.fontSize + 8f); foreground = Theme.p.ink; alignmentX = Component.CENTER_ALIGNMENT }
        val sub = JLabel("<html><div style='text-align:center'>Fai una domanda, allega file o immagini (anche Ctrl+V di una schermata),<br>apri un progetto, oppure scrivi «analizza:» seguito da un problema.</div></html>").apply {
            font = Theme.font(Font.PLAIN, Theme.fontSize.toFloat()); foreground = Theme.p.muted; alignmentX = Component.CENTER_ALIGNMENT; horizontalAlignment = SwingConstants.CENTER
        }
        box.add(logo); box.add(javax.swing.Box.createVerticalStrut(16)); box.add(title); box.add(javax.swing.Box.createVerticalStrut(8)); box.add(sub)
        box.add(javax.swing.Box.createVerticalStrut(18))
        val row = JPanel(java.awt.FlowLayout(java.awt.FlowLayout.CENTER, 8, 0)); row.isOpaque = false
        row.add(JButton("Allega un file", Icons.clip.sized(16)).apply { addActionListener { ctl.requestAttach() } })
        row.add(JButton("Apri un progetto", Icons.folder.sized(16)).apply { addActionListener { ctl.requestProject() } })
        row.add(JButton("Casi e memoria di sé", Icons.chart.sized(16)).apply { addActionListener { ctl.send("casi") } })
        row.alignmentX = Component.CENTER_ALIGNMENT
        box.add(row)
        add(box)
    }
}
