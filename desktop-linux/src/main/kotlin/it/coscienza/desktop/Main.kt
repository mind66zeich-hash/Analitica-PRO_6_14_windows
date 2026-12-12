package it.coscienza.desktop

import java.io.File
import javax.swing.SwingUtilities
import javax.swing.UIManager

/** Uso: coscienza-desktop [cartella-dati]. Senza argomento: ~/.local/share/coscienza-analitica su Linux, %APPDATA%\CoscienzaAnalitica su Windows (o COSCIENZA_DIR). */
fun main(args: Array<String>) {
    try {
        val nimbus = UIManager.getInstalledLookAndFeels().firstOrNull { it.name == "Nimbus" }
        UIManager.setLookAndFeel(nimbus?.className ?: UIManager.getSystemLookAndFeelClassName())
    } catch (_: Exception) {}
    val dir = args.firstOrNull()?.let { File(it) } ?: DesktopContainer.defaultDir()
    val container = DesktopContainer(dir)
    val controller = Controller(container)
    SwingUtilities.invokeLater { MainWindow(container, controller).isVisible = true }
}
