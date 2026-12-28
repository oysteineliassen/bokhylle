package no.oystein.bokhylle.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class SceneBreaksTest {
    private val pitch = 0.025f
    private fun para(t: String) = LayoutBlock(BlockType.PARAGRAPH, t)
    private val texts = listOf(
        "Toget sto stille på stasjonen hele natten, og ingen visste hvorfor det ikke gikk videre mot nord.",
        "Først ved daggry kom konduktøren gjennom vognene og ba alle om å ta med seg bagasjen sin ut.",
        "Tre uker senere satt Marte på kjøkkenet hos moren og prøvde å forklare hva som hadde hendt den natten.",
        "Moren hørte på uten å avbryte. Så reiste hun seg og satte på kaffe til dem begge to, som hun pleide.",
    )

    /** Linjene for avsnittene, med [gaps] linjeavstander ekstra foran avsnittet, på en side som er litt skjev. */
    private fun lines(gaps: Map<Int, Float> = emptyMap(), extra: List<Pair<Float, String>> = emptyList(), start: Float = 0.1f): List<OcrLine> {
        var row = 0f
        val out = mutableListOf<OcrLine>()
        fun y(r: Float) = start + r * pitch
        texts.forEachIndexed { i, t ->
            row += gaps[i] ?: 0f
            t.chunked(40).forEach { c ->
                val right = 0.1f + 0.8f * c.length / 40
                // Skjev linje: rammen er høyere enn ordene, og det første ordet står øverst.
                val word = OcrElement(c.trim().substringBefore(' ').ifEmpty { "ord" }, 0.1f, y(row), 0.2f, y(row) + 0.015f)
                out += OcrLine(c.trim(), 0.1f, y(row), right, y(row) + 0.015f + 0.03f * c.length / 40, elements = listOf(word))
                row++
            }
        }
        return out + extra.map { (r, t) -> OcrLine(t, 0.49f, y(r), 0.51f, y(r) + 0.01f) }
    }
    private val layout = PageLayout(texts.map(::para))
    private fun shown(l: PageLayout) = l.blocks.map { if (SceneBreaks.isBreak(it)) "*" else texts.indexOf(it.text).toString() }.joinToString("")

    @Test
    fun `hullet mellom to avsnitt får stjernen tilbake`() {
        assertEquals("01*23", shown(SceneBreaks.restore(layout, lines(mapOf(2 to 1.9f)), used = true)))
        // Boka har ingen stjerner ellers, og den er ikke lest her heller: da er det bare luft.
        assertSame(layout, SceneBreaks.restore(layout, lines(mapOf(2 to 1.9f)), used = false))
        assertEquals("01*23", shown(SceneBreaks.restore(layout, lines(mapOf(2 to 1.9f), listOf(7f to "*")), used = false)))
    }

    @Test
    fun `vanlig avstand mellom avsnitt er ikke et skille`() {
        assertSame(layout, SceneBreaks.restore(layout, lines(), used = true))
        assertSame(layout, SceneBreaks.restore(layout, lines(mapOf(1 to 0.6f, 2 to 0.6f, 3 to 0.6f)), used = true))
    }

    @Test
    fun `står skillet der fra før, settes det ikke inn to ganger`() {
        val l = layout.copy(blocks = layout.blocks.toMutableList().apply { add(2, para("* * *")) })
        assertSame(l, SceneBreaks.restore(l, lines(mapOf(2 to 1.9f), listOf(7f to "*")), used = true))
        val once = SceneBreaks.restore(layout, lines(mapOf(2 to 1.9f)), used = true)
        assertSame(once, SceneBreaks.restore(once, lines(mapOf(2 to 1.9f)), used = true))
    }

    @Test
    fun `figur, overskrift eller tall i hullet er ikke en stjerne`() {
        val figure = layout.copy(blocks = layout.blocks.toMutableList().apply { add(2, LayoutBlock(BlockType.FIGURE)) })
        assertSame(figure, SceneBreaks.restore(figure, lines(mapOf(2 to 1.9f)), used = true))
        assertSame(layout, SceneBreaks.restore(layout, lines(mapOf(2 to 1.9f), listOf(7f to "2")), used = true))
    }

    @Test
    fun `mangler det tekst foran hullet, er det ikke et skille`() {
        // Siste linje i avsnittet er ikke lest av telefonen, så hullet er bare tekst som mangler.
        val l = lines(mapOf(2 to 1f))
        val without = l.filterIndexed { i, _ -> i !in 3..5 }
        assertSame(layout, SceneBreaks.restore(layout, without, used = true))
    }

    @Test
    fun `stjerne øverst og nederst på siden`() {
        assertEquals("*0123", shown(SceneBreaks.restore(layout, lines(extra = listOf(-2f to "*"), start = 0.2f), used = false)))
        assertEquals("0123*", shown(SceneBreaks.restore(layout, lines(extra = listOf(14f to "*")), used = false)))
        val notes = layout.copy(blocks = layout.blocks + LayoutBlock(BlockType.FOOTNOTE, "Note", number = "1"))
        assertEquals(listOf(4), SceneBreaks.restore(notes, lines(extra = listOf(14f to "*")), used = false).blocks.indices.filter { SceneBreaks.isBreak(SceneBreaks.restore(notes, lines(extra = listOf(14f to "*")), used = false).blocks[it]) })
    }

    @Test
    fun `stjernen er ikke en overskrift`() {
        val l = PageLayout(listOf(para("En."), LayoutBlock(BlockType.HEADING, "*"), para("To.")))
        assertEquals(BlockType.PARAGRAPH, SceneBreaks.restore(l, emptyList(), used = true).blocks[1].type)
    }

    @Test
    fun `stjernen limes ikke sammen med teksten på neste side`() {
        val flow = ReadingFlow.build(listOf(PageLayout(listOf(para("Slutt."), para("*"))), PageLayout(listOf(para("Ny del."), para("Mer uten punktum"))), PageLayout(listOf(para("*"), para("Siste.")))))
        assertEquals(listOf("Slutt.", "*", "Ny del.", "Mer uten punktum", "*", "Siste."), flow.map { it.text })
        val linked = LayoutBuilder.linkPages(listOf(1L to PageLayout(listOf(para("*"))), 2L to PageLayout(listOf(para("Ny del.")))))
        assertEquals(listOf(false, false), linked.map { it.second.continuesToNext })
    }

    @Test
    fun `hva som er et skille`() {
        assertEquals(listOf(true, true, true, false, false, false), listOf("*", " * * * ", "⁂", "* Se note", "", "2").map(SceneBreaks::isBreak))
    }
}
