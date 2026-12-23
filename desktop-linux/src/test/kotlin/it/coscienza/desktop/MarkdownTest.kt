package it.coscienza.desktop

import org.junit.Assert.*
import org.junit.Test

class MarkdownTest {
    @Test fun splitsTextCodeAndEditBlocks() {
        val md = "Ciao **mondo**\n\n```kotlin\nval x = 1\n```\nMODIFICA: a.kt\n<<<<<<< CERCA\nx\n=======\ny\n>>>>>>> FINE\nfine"
        val s = Markdown.segments(md)
        assertEquals(5, s.size)
        assertEquals(Markdown.Seg.Code("kotlin", "val x = 1"), s[1])
        assertEquals("modifica proposta", (s[3] as Markdown.Seg.Code).label)
        assertTrue((s[3] as Markdown.Seg.Code).code.startsWith("<<<<<<< CERCA") && s[3].toString().contains(">>>>>>> FINE"))
        assertEquals(Markdown.Seg.Text("fine"), s[4])
    }

    @Test fun inlineFormattingIsEscapedAndSafe() {
        assertEquals("<b>forte</b> e <i>corsivo</i> e <code>a&lt;b</code>", Markdown.inline("**forte** e *corsivo* e `a<b`"))
        assertEquals("&lt;script&gt;", Markdown.inline("<script>"))
        assertTrue(Markdown.inline("vedi https://esempio.it/x.").contains("<a href=\"https://esempio.it/x\">"))
        assertEquals("nome_file_lungo", Markdown.inline("nome_file_lungo"))
        assertTrue(Markdown.inline("[doc](https://a.it)").contains(">doc</a>"))
    }

    @Test fun blocksBecomeHtml() {
        val h = Markdown.html("## Titolo\n- uno\n- due\n\n1. primo\n\n> nota\n\n| A | B |\n|---|---|\n| 1 | 2 |")
        assertTrue(h, h.startsWith("<p class=\"h2\">Titolo</p>"))
        assertTrue(h.contains("<ul style=\"margin-top: 8px\"><li>uno</li><li>due</li></ul>"))
        assertTrue(h.contains("<ol") && h.contains("<li>primo</li>"))
        assertTrue(h.contains("class=\"quote\""))
        assertTrue(h.contains("<th>A</th>") && h.contains("<td>2</td>"))
    }

    @Test fun codeTokens() {
        val t = Markdown.tokens("val s = \"x\" // nota", "kotlin")
        assertEquals(listOf('k', 's', 'c'), t.map { it.third })
        assertTrue(Markdown.tokens("x = 1  # commento", "python").any { it.third == 'c' })
        assertTrue(Markdown.tokens("#include <x>", "c").none { it.third == 'c' })
    }
}
