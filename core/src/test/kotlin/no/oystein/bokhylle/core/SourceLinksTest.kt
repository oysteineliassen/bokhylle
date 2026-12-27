package no.oystein.bokhylle.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SourceLinksTest {
    private fun p(vararg blocks: LayoutBlock) = PageLayout(blocks.toList())
    private fun para(t: String) = LayoutBlock(BlockType.PARAGRAPH, t)
    private fun head(t: String) = LayoutBlock(BlockType.HEADING, t)
    private fun list(range: IntRange) = range.map { para("$it. Kilde nummer $it") }.toTypedArray()
    private val text = p(para("Tekst."))

    /** (bokside, tall) for oppføringen, eller null. */
    private fun SourceLinks.at(page: Int, n: Int, block: Int = 0) = find(page, block, "$n")?.let { it.page to it.number }

    @Test
    fun `én liste bakerst, også over flere sider`() {
        // Siste side har få oppføringer og begynner med slutten av den forrige.
        val s = SourceLinks(listOf(text, p(para("Slutt."), head("Kilder og noter"), *list(1..2)), p(*list(3..12)), p(para("og resten av kilde 12."), *list(13..14)), text))
        assertEquals(listOf(1 to 2, 2 to 3, 3 to 14), listOf(2, 3, 14).map { s.at(0, it) })
        assertNull(s.at(0, 15))
        assertNull(s.find(0, 0, "a"))
        assertEquals("k3-1-0", s.entryAt(3, 1, 0)?.id)
        assertNull(s.entryAt(3, 0, 0))
    }

    @Test
    fun `flere oppføringer i samme avsnitt`() {
        val s = SourceLinks(listOf(text, p(head("KILDER"), para("1. En\n2. To\n3. Tre"))))
        assertEquals("k1-1-2", s.find(0, 0, "3")?.id)
    }

    @Test
    fun `overskriften på siden før listen`() {
        assertEquals(2 to 4, SourceLinks(listOf(text, p(head("Referanser")), p(*list(1..6)))).at(0, 4))
    }

    @Test
    fun `nummererte råd er ikke en kildeliste`() {
        assertNull(SourceLinks(listOf(text, p(head("Ti råd for bedre søvn"), *list(1..10)), text)).at(0, 3))
        assertNull(SourceLinks(listOf(text, p(head("Kilder til vitamin D"), *list(1..10)), text)).at(0, 3))
        // En lang liste uten kjent overskrift godtas.
        assertEquals(3 to 16, SourceLinks(listOf(text, text, p(*list(1..10)), p(*list(11..20)))).at(0, 16))
        assertNull(SourceLinks(listOf(text, p(*list(1..20)), text, text, text)).at(0, 16))
    }

    @Test
    fun `kilder etter hvert kapittel`() {
        val s = SourceLinks(listOf(text, p(head("Kilder"), *list(1..3)), text, p(para("Slutt."), head("Kilder"), *list(1..6)), text))
        assertEquals(listOf(1 to 2, 3 to 2), listOf(s.at(0, 2), s.at(2, 2)))
        // Kapittelets egen liste har ikke tallet: ingen lenke til et annet kapittel.
        assertNull(s.at(0, 5))
        assertNull(s.at(4, 2))
    }

    @Test
    fun `nummereringen begynner på nytt for hvert kapittel i listen bakerst`() {
        val back = p(head("Kilder"), head("Kapittel 1"), *list(1..3), para("2 Varme"), *list(1..5), head("Lys og liv"), *list(1..4))
        val book = listOf(
            p(head("Forord"), para("x")), p(head("1 Sol"), para("x"), head("3 råd"), para("x")),
            p(para("x"), head("2 Varme og kulde"), para("x")), p(head("Kapittel 3: Lys og liv"), para("x")), back,
        )
        val s = SourceLinks(book)
        fun block(page: Int, n: Int, at: Int = 0) = s.find(page, at, "$n")?.block
        assertNull(block(0, 2)) // forordet: uvisst hvilket kapittel
        assertEquals(3, block(1, 2, at = 3))
        assertEquals(3, block(2, 2, at = 0)) // slutten av kapittel 1 øverst på siden
        assertEquals(7, block(2, 2, at = 2))
        assertNull(block(1, 5, at = 1)) // kapittel 1 har bare tre kilder
        assertEquals(13, block(3, 2, at = 1))
    }

    @Test
    fun `feilleste numre og manglende sider`() {
        val s = SourceLinks(listOf(text, p(head("Noter"), *list(1..5), para("716. Feillest"), *list(7..11), para("2. Feillest for 12"), *list(13..15)), p(*list(40..46))))
        assertEquals(1 to 11, s.at(0, 11))
        assertEquals(2 to 42, s.at(0, 42))
        assertEquals(listOf(1 to 2, 1 to 15), listOf(s.at(0, 2), s.at(0, 15)))
        assertEquals(listOf(null, null), listOf(s.at(0, 716), s.at(0, 12)))
        // «9» lest for 6: kilde 9 er likevel den riktige.
        val t = SourceLinks(listOf(text, p(head("Noter"), *list(1..5), para("9. Feillest for 6"), *list(7..12))))
        assertEquals("k1-9-0", t.find(0, 0, "9")?.id)
        assertNull(t.at(0, 6))
    }

    @Test
    fun `kapittelnavn i listen som ligner en kilde`() {
        val back = p(head("Kilder"), para("1 Sol"), *list(1..3), para("4 Søvn"), *list(1..5))
        val s = SourceLinks(listOf(p(head("1 Sol"), para("x")), p(head("4 Søvn"), para("x")), back))
        assertNull(s.find(0, 1, "4"))
        assertEquals("k2-9-0", s.find(1, 1, "4")?.id)
    }

    @Test
    fun `usikkert kapittel gir ingen lenke`() {
        val back = p(head("Kilder"), head("Kapittel 1"), *list(1..3), head("Kapittel 2"), *list(1..5), head("Kapittel 3"), *list(1..4))
        // Kapittel 2 finnes ikke i boka, så teksten etter kapittel 1 kan høre til begge.
        val s = SourceLinks(listOf(p(head("1 Sol"), para("x"), para("x"), head("3 råd")), p(para("x")), p(head("Kapittel 3"), para("x")), back))
        assertNull(s.find(1, 0, "2"))
        assertEquals(10, s.find(1, 0, "5")?.block)
        assertEquals(13, s.find(2, 1, "2")?.block)
    }

    @Test
    fun `nytt kapittel på siden der forrige kildeliste slutter`() {
        val s = SourceLinks(listOf(text, p(head("Kilder"), *list(1..3), head("Neste"), para("x")), p(head("Kilder"), *list(1..3))))
        assertEquals(listOf(1 to 2, 2 to 2), listOf(s.at(0, 2), s.at(1, 2, block = 5)))
    }

    @Test
    fun `kildeliste med årstall er ikke en innholdsside`() {
        val years = p(head("Kilder"), *(1..8).map { para("$it. Forfatter $it: Tittel, Oslo, ${2020 - it}") }.toTypedArray())
        val pages = p(*listOf(45, 12, 101, 7, 88, 30).mapIndexed { i, n -> para("${i + 9}. Forfatter: Tittel, s. $n") }.toTypedArray())
        assertEquals(emptySet(), BookOutline.tocPages(listOf(text, years, pages)))
        assertEquals(listOf("Kilder"), BookOutline.entries(listOf(text, years, pages)).map { it.title })
    }

    @Test
    fun `lenken får filen kildelisten havnet i`() {
        val entry = SourceLinks.Entry(9, 2, 0, 21)
        val ref = EpubNotes(0, emptyList()).link("a[^21,99]", "a.xhtml") { n -> if (n == "21") SourceLinks.reference(entry, n, "qk9-2-0") else null }
        assertEquals("a<sup><a id=\"qk9-2-0\" href=\"b.xhtml#k9-2-0\">21</a>,99</sup>", SourceLinks.resolve(ref, "a.xhtml", mapOf(entry.id to "b.xhtml")))
        assertEquals("a<sup>21,99</sup>", SourceLinks.resolve(ref, "a.xhtml", emptyMap()))
        assertEquals("<a id=\"k9-2-0\" href=\"a.xhtml#q\">21.</a> Monteiro 21. mai", SourceLinks.target(entry, "21. Monteiro 21. mai", "a.xhtml#q"))
        assertEquals("<span id=\"k9-2-0\">21</span> Monteiro", SourceLinks.target(entry, "21 Monteiro", null))
    }
}
