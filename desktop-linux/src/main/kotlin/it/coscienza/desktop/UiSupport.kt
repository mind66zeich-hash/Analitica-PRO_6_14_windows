package it.coscienza.desktop

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import java.awt.Color
import java.awt.Font
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import javax.swing.UIManager

/** Raccoglie un flusso e aggiorna l'interfaccia sul thread grafico. */
fun <T> Flow<T>.onEdt(c: DesktopContainer, block: (T) -> Unit) {
    c.scope.launch { collect { v -> SwingUtilities.invokeLater { block(v) } } }
}

fun monoArea(rows: Int = 10, cols: Int = 40): JTextArea = JTextArea(rows, cols).apply {
    isEditable = false
    lineWrap = true
    wrapStyleWord = true
    font = Font(Font.MONOSPACED, Font.PLAIN, 13)
}

fun mutedColor(): Color = UIManager.getColor("Label.disabledForeground") ?: Color.GRAY

fun fmtTokens(n: Long): String = if (n >= 1000) "%.1fk".format(n / 1000.0) else n.toString()
