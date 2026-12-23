package it.coscienza.desktop

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.Arc2D
import java.awt.geom.Ellipse2D
import java.awt.geom.Line2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import javax.swing.Icon
import javax.swing.UIManager

/**
 * Icone a tratto disegnate con Java2D su una griglia 24×24 (stile «outline»), senza file né librerie:
 * prendono il colore del componente (o quello dato) e si adattano al tema.
 */
class StrokeIcon(private val shapes: List<Shape>, private val size: Int = 18, private val color: (() -> Color)? = null, private val fill: Boolean = false) : Icon {
    override fun getIconWidth() = size
    override fun getIconHeight() = size
    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        g2.translate(x, y)
        val s = size / 24.0
        g2.scale(s, s)
        val col = color?.invoke() ?: (if (c != null && c.isEnabled) c.foreground else UIManager.getColor("Label.disabledForeground")) ?: Color.GRAY
        g2.color = col
        g2.stroke = BasicStroke(1.9f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        for (sh in shapes) if (fill) g2.fill(sh) else g2.draw(sh)
        g2.dispose()
    }

    fun sized(n: Int) = StrokeIcon(shapes, n, color, fill)
    fun colored(f: () -> Color) = StrokeIcon(shapes, size, f, fill)
}

object Icons {
    private fun path(block: Path2D.Double.() -> Unit): Path2D.Double = Path2D.Double().apply(block)
    private fun line(x1: Double, y1: Double, x2: Double, y2: Double) = Line2D.Double(x1, y1, x2, y2)
    private fun i(vararg s: Shape) = StrokeIcon(s.toList())

    val chat get() = i(path { moveTo(4.0, 5.0); lineTo(20.0, 5.0); quadTo(21.0, 5.0, 21.0, 6.0); lineTo(21.0, 16.0); quadTo(21.0, 17.0, 20.0, 17.0); lineTo(8.0, 17.0); lineTo(4.0, 21.0); lineTo(4.0, 6.0); quadTo(4.0, 5.0, 5.0, 5.0) })
    val memory get() = i(Ellipse2D.Double(4.0, 2.0, 16.0, 6.0), path { moveTo(4.0, 5.0); lineTo(4.0, 19.0); curveTo(4.0, 23.0, 20.0, 23.0, 20.0, 19.0); lineTo(20.0, 5.0) },
        path { moveTo(4.0, 12.0); curveTo(4.0, 16.0, 20.0, 16.0, 20.0, 12.0) })
    val file get() = i(path { moveTo(14.0, 2.0); lineTo(6.0, 2.0); quadTo(4.0, 2.0, 4.0, 4.0); lineTo(4.0, 20.0); quadTo(4.0, 22.0, 6.0, 22.0); lineTo(18.0, 22.0); quadTo(20.0, 22.0, 20.0, 20.0); lineTo(20.0, 8.0); closePath() },
        path { moveTo(14.0, 2.0); lineTo(14.0, 8.0); lineTo(20.0, 8.0) }, line(8.0, 13.0, 16.0, 13.0), line(8.0, 17.0, 13.0, 17.0))
    val chart get() = i(path { moveTo(3.0, 3.0); lineTo(3.0, 21.0); lineTo(21.0, 21.0) }, path { moveTo(7.0, 15.0); lineTo(11.0, 11.0); lineTo(14.0, 14.0); lineTo(19.0, 8.0) })
    val gear get() = i(Ellipse2D.Double(9.0, 9.0, 6.0, 6.0), *(0 until 8).map { k ->
        val a = Math.PI / 4 * k
        line(12 + Math.cos(a) * 6.5, 12 + Math.sin(a) * 6.5, 12 + Math.cos(a) * 9.5, 12 + Math.sin(a) * 9.5)
    }.toTypedArray(), Ellipse2D.Double(5.5, 5.5, 13.0, 13.0))
    val folder get() = i(path { moveTo(3.0, 7.0); quadTo(3.0, 5.0, 5.0, 5.0); lineTo(9.0, 5.0); lineTo(11.0, 7.0); lineTo(19.0, 7.0); quadTo(21.0, 7.0, 21.0, 9.0); lineTo(21.0, 17.0); quadTo(21.0, 19.0, 19.0, 19.0); lineTo(5.0, 19.0); quadTo(3.0, 19.0, 3.0, 17.0); closePath() })
    val clip get() = i(path {
        moveTo(20.5, 11.5); lineTo(12.0, 20.0); curveTo(9.5, 22.5, 5.0, 22.5, 3.5, 19.5); curveTo(2.0, 17.0, 2.5, 14.5, 4.5, 12.5); lineTo(13.0, 4.0)
        curveTo(14.5, 2.5, 17.5, 2.5, 19.0, 4.5); curveTo(20.5, 6.0, 20.0, 8.5, 18.5, 10.0); lineTo(10.0, 18.5); curveTo(9.0, 19.5, 7.0, 19.5, 6.0, 18.0); curveTo(5.0, 17.0, 5.5, 15.5, 6.5, 14.5); lineTo(14.5, 6.5)
    })
    val send get() = i(path { moveTo(22.0, 2.0); lineTo(11.0, 13.0) }, path { moveTo(22.0, 2.0); lineTo(15.0, 22.0); lineTo(11.0, 13.0); lineTo(2.0, 9.0); closePath() })
    val moon get() = i(path { moveTo(21.0, 12.8); curveTo(20.0, 17.5, 15.5, 21.0, 11.0, 21.0); curveTo(6.0, 21.0, 3.0, 17.0, 3.0, 12.0); curveTo(3.0, 7.5, 6.5, 3.5, 11.2, 3.0); curveTo(9.0, 6.5, 9.5, 11.0, 12.5, 13.5); curveTo(15.0, 15.5, 18.5, 15.5, 21.0, 12.8) })
    val close get() = i(line(18.0, 6.0, 6.0, 18.0), line(6.0, 6.0, 18.0, 18.0))
    val check get() = i(path { moveTo(20.0, 6.0); lineTo(9.0, 17.0); lineTo(4.0, 12.0) })
    val pencil get() = i(path { moveTo(16.5, 3.5); quadTo(18.0, 2.0, 19.5, 3.5); quadTo(21.0, 5.0, 19.5, 6.5); lineTo(7.0, 19.0); lineTo(3.0, 20.0); lineTo(4.0, 16.0); closePath() }, line(12.0, 20.0, 21.0, 20.0))
    val search get() = i(Ellipse2D.Double(4.0, 4.0, 14.0, 14.0), line(16.0, 16.0, 21.0, 21.0))
    val undo get() = i(path { moveTo(9.0, 14.0); lineTo(4.0, 9.0); lineTo(9.0, 4.0) }, path { moveTo(4.0, 9.0); lineTo(15.0, 9.0); curveTo(18.5, 9.0, 21.0, 11.5, 21.0, 15.0); curveTo(21.0, 18.5, 18.5, 21.0, 15.0, 21.0); lineTo(11.0, 21.0) })
    val copy get() = i(RoundRectangle2D.Double(9.0, 9.0, 12.0, 12.0, 3.0, 3.0), path { moveTo(5.0, 15.0); lineTo(4.0, 15.0); quadTo(3.0, 15.0, 3.0, 14.0); lineTo(3.0, 4.0); quadTo(3.0, 3.0, 4.0, 3.0); lineTo(14.0, 3.0); quadTo(15.0, 3.0, 15.0, 4.0); lineTo(15.0, 5.0) })
    val image get() = i(RoundRectangle2D.Double(3.0, 3.0, 18.0, 18.0, 4.0, 4.0), Ellipse2D.Double(7.0, 7.0, 3.0, 3.0), path { moveTo(21.0, 15.0); lineTo(16.0, 10.0); lineTo(5.0, 21.0) })
    val sparkle get() = i(Ellipse2D.Double(9.0, 9.0, 6.0, 6.0), line(12.0, 2.0, 12.0, 6.0), line(12.0, 18.0, 12.0, 22.0), line(2.0, 12.0, 6.0, 12.0), line(18.0, 12.0, 22.0, 12.0),
        line(5.0, 5.0, 7.5, 7.5), line(16.5, 16.5, 19.0, 19.0), line(5.0, 19.0, 7.5, 16.5), line(16.5, 7.5, 19.0, 5.0))
    val trash get() = i(line(3.0, 6.0, 21.0, 6.0), path { moveTo(19.0, 6.0); lineTo(18.0, 20.0); quadTo(18.0, 21.0, 17.0, 21.0); lineTo(7.0, 21.0); quadTo(6.0, 21.0, 6.0, 20.0); lineTo(5.0, 6.0) }, path { moveTo(9.0, 6.0); lineTo(9.0, 3.0); lineTo(15.0, 3.0); lineTo(15.0, 6.0) })
    val refresh get() = i(Arc2D.Double(4.0, 4.0, 16.0, 16.0, 30.0, 300.0, Arc2D.OPEN), path { moveTo(20.0, 4.0); lineTo(19.5, 8.5); lineTo(15.0, 8.0) })
    val dot get() = StrokeIcon(listOf(Ellipse2D.Double(8.0, 8.0, 8.0, 8.0)), 10, fill = true)
}
