package it.coscienza.desktop

import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.BorderFactory
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTabbedPane
import javax.swing.Timer

class MainWindow(private val c: DesktopContainer, private val ctl: Controller) : JFrame("Coscienza Analitica") {
    val tabs = JTabbedPane()
    val chat = ChatPanel(c, ctl)
    val memory = MemoryPanel(c, ctl)
    val scripts = ScriptsPanel(ctl)
    val stats = StatsPanel(c, ctl)
    val settings = SettingsPanel(ctl)
    private val toast = JLabel(" ")
    private var toastTimer: Timer? = null

    init {
        defaultCloseOperation = DO_NOTHING_ON_CLOSE
        tabs.addTab("Chat", chat)
        tabs.addTab("Memoria", memory)
        tabs.addTab("Copioni", scripts)
        tabs.addTab("Stato", stats)
        tabs.addTab("Impostazioni", settings)
        tabs.addChangeListener {
            when (tabs.selectedComponent) {
                memory -> memory.onShown()
                scripts -> scripts.reload()
                stats -> stats.onShown()
            }
        }
        toast.border = BorderFactory.createEmptyBorder(2, 10, 4, 10)
        toast.foreground = mutedColor()
        val bar = JPanel(BorderLayout()); bar.add(toast, BorderLayout.CENTER)
        contentPane.add(tabs, BorderLayout.CENTER)
        contentPane.add(bar, BorderLayout.SOUTH)
        minimumSize = Dimension(720, 520)
        setSize(1000, 720)
        setLocationRelativeTo(null)

        ctl.toast.onEdt(c) { msg ->
            toast.text = if (msg.isBlank()) " " else msg
            toastTimer?.stop()
            toastTimer = Timer(8000) { toast.text = " " }.also { it.isRepeats = false; it.start() }
        }
        addWindowListener(object : WindowAdapter() {
            override fun windowActivated(e: WindowEvent) { c.foreground = true }
            override fun windowDeactivated(e: WindowEvent) { c.foreground = false }
            override fun windowClosing(e: WindowEvent) { c.shutdown(); dispose(); System.exit(0) }
        })
    }
}
