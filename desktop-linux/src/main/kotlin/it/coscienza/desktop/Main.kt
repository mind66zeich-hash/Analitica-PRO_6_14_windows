package it.coscienza.desktop

import java.io.File
import javax.swing.SwingUtilities

/** Uso: coscienza-desktop [cartella-dati]. Senza argomento: ~/.local/share/coscienza-analitica su Linux, %APPDATA%\CoscienzaAnalitica su Windows (o COSCIENZA_DIR). */
fun main(args: Array<String>) {
    // PDFBox scrive avvisi (caratteri sostituiti, ecc.) che non servono all'utente
    System.setProperty("org.apache.commons.logging.Log", "org.apache.commons.logging.impl.NoOpLog")
    System.setProperty("slf4j.internal.verbosity", "ERROR")   // jadx usa SLF4J senza un registro: niente avvisi all'avvio
    val dir = args.firstOrNull()?.let { File(it) } ?: DesktopContainer.defaultDir()
    val container = DesktopContainer(dir)
    // aspetto: FlatLaf (tema chiaro o scuro), caratteri Inter e JetBrains Mono inclusi nel programma
    System.setProperty("flatlaf.useWindowDecorations", "false")
    Theme.install(container.config.str("APPEARANCE.theme", "chiaro"), container.config.int("APPEARANCE.font_size", 14))
    val controller = Controller(container)
    SwingUtilities.invokeLater { MainWindow(container, controller).isVisible = true }
}
