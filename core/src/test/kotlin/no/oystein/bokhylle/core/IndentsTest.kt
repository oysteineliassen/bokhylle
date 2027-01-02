package no.oystein.bokhylle.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class IndentsTest {
    private fun para(t: String) = LayoutBlock(BlockType.PARAGRAPH, t)
    private val a = "Det regnet hele uken, og veien ned til brygga var nesten ikke til å kjenne igjen lenger for noen av dem."
    private val b = "Ingen hadde sett båten siden mandag morgen, da den la fra kai med to mann og en hund om bord i tåka."
    private val c = "Havnesjefen noterte tidspunktet i boka si og gikk inn igjen for å vente på at telefonen skulle ringe."
    private val d = "Klokka seks slo han på lampen, selv om det ennå var lyst nok til å se helt ut til fyret og skjærene."

    /** Linjer på en side som heller litt: (tekst, venstre kant som andel av tekstbredden, ekstra luft over). */
    private class Page {
        val lines = mutableListOf<OcrLine>()
        var row = 0f
        fun line(text: String, left: Float = 0f, air: Float = 0f, tall: Boolean = false) {
            row += air
            val y = 0.1f + row * 0.025f
            val x0 = 0.1f + y * 0.01f
            val elements = mutableListOf<OcrElement>()
            var x = x0 + left * 0.8f
            text.split(' ').forEach { w ->
                elements += OcrElement(w, x, y, x + w.length * 0.018f, y + if (tall && elements.isEmpty()) 0.06f else 0.015f)
                x += w.length * 0.018f + 0.008f
            }
            lines += OcrLine(text, elements.first().left, y, elements.last().right, y + 0.015f, elements = elements)
            row++
        }
        /** Avsnittet over flere linjer: første linje ved [first], resten ved [rest]. */
        fun para(text: String, first: Float = 0f, rest: Float = 0f, air: Float = 0f) {
            val rows = mutableListOf("")
            text.split(' ').forEach { w -> if (rows.last().length + w.length > 38) rows += w else rows[rows.lastIndex] = (rows.last() + " " + w).trim() }
            rows.forEachIndexed { i, t -> line(t, if (i == 0) first else rest, if (i == 0) air else 0f) }
        }
    }
    private fun measure(vararg texts: String, page: Page.() -> Unit) =
        Indents.measure(listOf(PageLayout(texts.map(::para)) to Page().apply(page).lines)).single().blocks
    private fun List<LayoutBlock>.indents() = map { it.indent }

    @Test
    fun `innrykk på første linje og blank linje`() {
        val out = measure(a, b, "Kort linje her.", c, d) {
            para(a); para(b, 0.035f); para("Kort linje her.", 0.035f); para(c, air = 1f); para(d, 0.035f)
        }
        assertEquals(listOf(null, Indent.FIRST, Indent.FIRST, null, Indent.FIRST), out.indents())
        assertEquals(listOf(false, false, false, true, false), out.map { it.space })
    }

    @Test
    fun `bok med luft mellom avsnittene har verken innrykk eller blanke linjer`() {
        val layout = PageLayout(listOf(a, b, c, d).map(::para))
        val lines = Page().apply { para(a); para(b, air = 1f); para(c, air = 1f); para(d, air = 1f) }.lines
        assertSame(layout, Indents.measure(listOf(layout to lines)).single())
    }

    @Test
    fun `datoer i egen kolonne, også på bare én linje`() {
        val items = listOf("2. mai: Båten ble sett ved fyret av en fisker på vei hjem fra feltet sent på kvelden.", "13. mai: Ingenting nytt.", "14. mai: Letingen ble avsluttet, og mannskapet dro hver til sitt uten å si så mye.")
        val out = measure(a, *items.toTypedArray(), b) {
            para(a)
            // Tekstgjenkjenningen har delt «2. mai:» og teksten i to linjer.
            line("2. mai:", 0.035f); row--; line("Båten ble sett ved fyret av en", 0.24f); line("fisker på vei hjem fra feltet sent", 0.24f); line("på kvelden.", 0.24f)
            line("13. mai:", 0.035f); row--; line("Ingenting nytt.", 0.24f)
            line("14. mai:", 0.035f); row--; line("Letingen ble avsluttet, og", 0.24f); line("mannskapet dro hver til sitt uten", 0.24f); line("å si så mye.", 0.24f)
            para(b, 0.035f)
        }
        assertEquals(List(3) { Indent.HANGING_INSET }, out.subList(1, 4).indents())
        assertEquals(listOf("2. mai:", "13. mai:", "14. mai:"), out.subList(1, 4).map { it.text.take(it.label) })
    }

    @Test
    fun `litteraturliste og sitat`() {
        val out = measure(a, b, c, d) { para(a); para(b, rest = 0.05f); para(c, 0.06f, 0.06f); para(d) }
        assertEquals(listOf(null, Indent.HANGING, Indent.BLOCK, null), out.indents())
        assertEquals(0, out[1].label)
    }

    @Test
    fun `stor forbokstav og midtstilt tekst er ikke innrykk`() {
        val out = measure("D et regnet hele uken, og veien ned til brygga var borte.", b, c, "Til minne om mor") {
            line("D et regnet hele uken, og veien", 0f, tall = true); line("ned til brygga var borte.", 0.09f)
            para(b); para(c); line("Til minne om mor", 0.35f)
        }
        assertEquals(listOf(null, null, null, null), out.indents())
    }

    @Test
    fun `avsnitt som fortsetter fra forrige side, og avsnitt som ikke ble funnet igjen`() {
        fun page(vararg t: String) = PageLayout(t.map(::para))
        val first = page(a, b, c, d) to Page().apply { para(a); para(b, 0.035f); para(c, 0.035f); para(d, 0.035f) }.lines
        // «Feillest» finnes ikke blant linjene; i en bok med innrykk er det et vanlig avsnitt.
        val second = page("og så var det stille en lang stund før noen sa noe som helst til hverandre den kvelden.", b, "Feillest avsnitt som telefonen ikke fikk med seg.", c) to
            Page().apply { para("og så var det stille en lang stund før noen sa noe som helst til hverandre den kvelden."); para(b, 0.035f); para(c, 0.035f) }.lines
        val out = Indents.measure(listOf(first, second))
        assertEquals(listOf(null, Indent.FIRST, Indent.FIRST, Indent.FIRST), out[1].blocks.indents())
        // Uten linjer fra telefonen vet vi ingenting, og siden røres ikke.
        assertSame(first.first, Indents.measure(listOf(first.first to emptyList())).single())
    }

    @Test
    fun `innrykket lagres, og følger avsnittet når teksten rettes`() {
        val layout = PageLayout(listOf(para(a), LayoutBlock(BlockType.PARAGRAPH, "22. juli: $b", indent = Indent.HANGING_INSET, label = 8), LayoutBlock(BlockType.PARAGRAPH, c, indent = Indent.FIRST, space = true)))
        assertEquals(layout, PageLayout.decode(layout.encode()))
        val edited = LayoutMarkup.parse(LayoutMarkup.toMarkup(layout).replace("mandag", "tirsdag") + "\n\nHelt nytt avsnitt til slutt.", layout)
        assertEquals(layout.blocks.indents() + null, edited.blocks.indents())
        assertEquals(listOf(0, 8, 0, 0), edited.blocks.map { it.label })
        assertEquals(listOf(false, false, true, false), edited.blocks.map { it.space })
        val flow = ReadingFlow.build(listOf(layout))
        assertEquals(listOf(null, Indent.HANGING_INSET, Indent.FIRST), flow.map { it.indent })
        assertEquals(listOf(0, 8, 0), flow.map { it.label })
    }

    @Test
    fun `avsnittene i EPUB-en`() {
        assertEquals("<p>x</p>\n", EpubMarkup.paragraph("x", null))
        assertEquals("<p class=\"inn luft\">x</p>\n", EpubMarkup.paragraph("x", Indent.FIRST, space = true))
        assertEquals("<p class=\"heng\">x</p>\n", EpubMarkup.paragraph("x", Indent.HANGING))
        val w = EpubMarkup.column(listOf("2. mai:", "13. mai:"))
        assertEquals(
            "<p class=\"heng inne\" style=\"margin-left: %.1fem; text-indent: -%.1fem\"><span class=\"kolonne\" style=\"min-width: %.1fem\">2. mai: </span>x</p>\n".format(java.util.Locale.ROOT, w + 1.2, w, w),
            EpubMarkup.paragraph("x", Indent.HANGING_INSET, label = "2. mai:", column = w),
        )
    }
}
