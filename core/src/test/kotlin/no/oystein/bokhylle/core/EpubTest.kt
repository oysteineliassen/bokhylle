package no.oystein.bokhylle.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EpubTest {
    private fun p(vararg blocks: LayoutBlock) = PageLayout(blocks.toList())
    private fun para(t: String) = LayoutBlock(BlockType.PARAGRAPH, t)
    private fun head(t: String) = LayoutBlock(BlockType.HEADING, t)
    private fun titles(vararg pages: PageLayout) = BookOutline.entries(pages.toList()).map { it.title }

    /** Treet som tekst: underpunkter i parentes. */
    private fun tree(vararg t: String): String {
        fun show(l: List<BookOutline.Node<Int>>): String = l.joinToString(" | ") { it.title + if (it.children.isEmpty()) "" else " (${show(it.children)})" }
        return show(BookOutline.tree(t.mapIndexed { i, s -> s to i }))
    }

    @Test
    fun `linjeskift blir br`() {
        assertEquals("Bær &amp; blad<br/>i vind<br/><br/>Nytt vers", EpubMarkup.lines("Bær & blad \n  i vind\r\n\nNytt vers\n"))
        assertEquals("Én linje", EpubMarkup.lines(" Én linje "))
    }

    @Test
    fun `linjeskift på rettede sider beholdes når det bes om det`() {
        val text = "Første linje\n  andre linje\n\n[boks: Liste]\nen\nto\n\ntre\n[/boks]"
        assertEquals(listOf("Første linje\nandre linje", "en\nto\n\ntre"), LayoutMarkup.parse(text, null, keepLines = true).blocks.map { it.text })
        assertEquals(listOf("Første linje andre linje", "en to\n\ntre"), LayoutMarkup.parse(text, null).blocks.map { it.text })
    }

    @Test
    fun `kjenner igjen deler`() {
        for (t in listOf("DEL 1", "Del 2: Huden", "DEL 3 – Maten", "DEL II", "DEL IV SØVN", "Del to", "Del tre: Mat", "DEL 1\nSOLEN")) assertTrue(BookOutline.isPart(t), t)
        for (t in listOf("Del i et fellesskap", "Del to ganger daglig", "Delvis sant", "Deler av solen", "En del 1", "Kapittel 1")) assertFalse(BookOutline.isPart(t), t)
    }

    @Test
    fun `kapitlene ligger under delene`() {
        assertEquals(
            "Forord | DEL 1: Solen (1 Lys | UV-stråling | 2 Varme) | DEL 2: Huden (3 Hud) | Etterord | Takk til",
            tree("Forord", "DEL 1: Solen", "1 Lys", "UV-stråling", "2 Varme", "DEL 2: Huden", "3 Hud", "Etterord", "Takk til"),
        )
        assertEquals("Forord | 1 Lys | Noter", tree("Forord", "1 Lys", "Noter"))
    }

    @Test
    fun `referanser i kapitlene hører til kapitlene`() {
        assertEquals("DEL 1 (A | Referanser | B | Referanser)", tree("DEL 1", "A", "Referanser", "B", "Referanser"))
        assertEquals("DEL 1 (1 A | Noter | 2 B)", tree("DEL 1", "1 A", "Noter", "2 B"))
        // Noter bakerst med kapitlene som mellomtitler.
        assertEquals("DEL 1 (1 A | 2 B) | Noter | 1 A her | 2 B her", tree("DEL 1", "1 A", "2 B", "Noter", "1 A her", "2 B her"))
    }

    @Test
    fun `overskrifter fra innholdssidene er ikke med`() {
        val toc1 = p(head("Innhold"), head("DEL 1 SOLEN 9"), para("1 Lys 11\n2 Varme 23"), head("DEL 2 HUDEN 40"), para("3 Hud 41\n4 Sol 55"))
        val toc2 = p(head("Etterord 90"), para("Noter 95"), head("Register 99"))
        val book = arrayOf(
            p(head("Sol og hud")), toc1, toc2,
            // Skillesiden rett etter innholdet ser ut som en oppføring («DEL» på side 1), men er en del av boka.
            p(head("DEL 1"), head("SOLEN")),
            p(head("1 Lys"), para("Tekst."), head("Mer lys"), para("Tekst.")),
            p(head("DEL 2"), head("3 Hud"), para("Tekst.")),
        )
        assertEquals(setOf(1, 2), BookOutline.tocPages(book.toList()))
        assertEquals(listOf("Sol og hud", "DEL 1: SOLEN", "1 Lys", "Mer lys", "DEL 2", "3 Hud"), titles(*book))
    }

    @Test
    fun `innhold uten sidetall, og skilleside med egen kapittelliste`() {
        assertEquals(listOf("Forord"), titles(p(head("INNHOLD"), head("Del 1 Solen"), head("Del 2 Huden")), p(head("Forord[^1]"), para("Tekst."))))
        val divider = p(head("DEL 2 HUDEN"), head("3 Hud 41"), head("4 Sol 55"), head("5 Salt 60"), head("6 Vann 70"))
        assertEquals(listOf("1 Lys", "DEL 2 HUDEN", "3 Hud"), titles(p(head("1 Lys"), para("Tekst.")), divider, p(head("3 Hud"), para("Tekst."))))
    }

    @Test
    fun `nav og ncx er velformede og nøstet`() {
        val nodes = BookOutline.tree(listOf("Forord" to "a.xhtml", "DEL 1: Sol & hud" to "b.xhtml", "1 Lys" to "c.xhtml", "DEL 2" to "d.xhtml"))
        fun parse(s: String) = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(s.byteInputStream()).documentElement
        val nav = parse(EpubMarkup.navList(nodes))
        val nested = nav.getElementsByTagName("ol").item(0) as org.w3c.dom.Element
        assertEquals("c.xhtml", (nested.getElementsByTagName("a").item(0) as org.w3c.dom.Element).getAttribute("href"))
        assertEquals("DEL 1: Sol & hud", (nested.parentNode as org.w3c.dom.Element).getElementsByTagName("a").item(0).textContent)
        val points = parse("<navMap>${EpubMarkup.ncxPoints(nodes)}</navMap>").getElementsByTagName("navPoint")
        assertEquals(listOf("1", "2", "3", "4"), (0 until points.length).map { (points.item(it) as org.w3c.dom.Element).getAttribute("playOrder") })
        assertEquals("p2", (points.item(2).parentNode as org.w3c.dom.Element).getAttribute("id"))
    }

    @Test
    fun `fotnoten hører til filen der tallet står`() {
        val n = EpubNotes(4, listOf("1", "2", "*"))
        assertEquals("a<sup><a epub:type=\"noteref\" id=\"r4-0\" href=\"#n4-0\">1</a></sup>", n.link("a[^1]", "a.xhtml"))
        // Samme note brukt igjen etter en ny overskrift: lenke til den andre filen, og ingen id to ganger.
        assertEquals("<sup><a epub:type=\"noteref\" href=\"a.xhtml#n4-0\">1</a></sup>", n.link("[^1]", "b.xhtml"))
        assertEquals("<sup><a epub:type=\"noteref\" id=\"r4-2\" href=\"#n4-2\">*</a></sup>", n.link("[^*]", "b.xhtml"))
        assertEquals(listOf("a.xhtml", "b.xhtml", "b.xhtml"), (0..2).map { n.fileOf(it, "b.xhtml") })
        assertEquals(listOf("r4-0", null, "r4-2"), (0..2).map(n::backLink))
        // Tallet hører til kildelisten bakerst: ingen lenke.
        assertEquals("<sup>32</sup>", n.link("[^32]", "a.xhtml"))
    }

    @Test
    fun `flere tall i samme henvisning får hver sin lenke`() {
        val n = EpubNotes(0, listOf("6", "7", "8", "9"))
        assertEquals(
            "<sup><a epub:type=\"noteref\" id=\"r0-0\" href=\"#n0-0\">6</a>–<a epub:type=\"noteref\" id=\"r0-2\" href=\"#n0-2\">8</a>,99</sup>",
            n.link("[^6–8,99]", "a.xhtml"),
        )
        // 7 er med i «6–8» og lenker tilbake dit.
        assertEquals(listOf("r0-0", "r0-0", "r0-2", null), (0..3).map(n::backLink))
    }

    private fun image(w: Int, h: Int, color: (Int, Int) -> Int) = IntArray(w * h) { color(it % w, it / w) }
    private val white = 0xFFFFFFFF.toInt()
    private val blue = 0xFF204080.toInt()

    @Test
    fun `hvite marger rundt omslaget fjernes`() {
        // 1200 x 630 med omslaget (420 x 630) i midten, og litt komprimeringsstøy i margen.
        val wide = image(1200, 630) { x, y -> if (x in 390 until 810) blue else if ((x * 7 + y * 13) % 900 == 0) 0xFFEEEEEE.toInt() else 0xFFFDFDFD.toInt() }
        assertContentEquals(intArrayOf(390, 0, 810, 630), CoverTrim.bounds(wide, 1200, 630))
        // Hvitt omslag på hvit bunn i et bredt bilde: ned til det som er trykt på omslaget.
        val pale = image(1200, 630) { x, y -> if (x in 420 until 780 && y in 30 until 600 && (y < 130 || y > 500)) blue else white }
        assertContentEquals(intArrayOf(420, 30, 780, 600), CoverTrim.bounds(pale, 1200, 630))
        // Marg på alle kanter i et stående bilde.
        val framed = image(600, 900) { x, y -> if (x in 50 until 550 && y in 60 until 840) blue else white }
        assertContentEquals(intArrayOf(50, 60, 550, 840), CoverTrim.bounds(framed, 600, 900))
    }

    @Test
    fun `omslag uten marger røres ikke`() {
        val full = intArrayOf(0, 0, 600, 900)
        assertContentEquals(full, CoverTrim.bounds(image(600, 900) { _, _ -> blue }, 600, 900))
        assertContentEquals(full, CoverTrim.bounds(image(600, 900) { _, _ -> white }, 600, 900))
        // Hvitt omslag med trykte linjer: det hvite er en del av omslaget.
        val printed = image(600, 900) { x, y -> if (x in 100 until 500 && y in 100 until 800 && (x / 9 + y / 60) % 4 == 0) blue else white }
        assertContentEquals(full, CoverTrim.bounds(printed, 600, 900))
        // Grå fotobakgrunn er ikke en hvit marg.
        assertContentEquals(intArrayOf(0, 0, 1200, 630), CoverTrim.bounds(image(1200, 630) { x, _ -> if (x in 390 until 810) blue else 0xFFB0B0B0.toInt() }, 1200, 630))
    }
}
