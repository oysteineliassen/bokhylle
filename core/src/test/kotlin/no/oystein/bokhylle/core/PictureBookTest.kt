package no.oystein.bokhylle.core

import no.oystein.bokhylle.core.PictureBook.Half
import no.oystein.bokhylle.core.PictureBook.Layout
import no.oystein.bokhylle.core.PictureBook.View
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class PictureBookTest {
    private fun rect(l: Float, t: Float, r: Float, b: Float) = Quad(Point(l, t), Point(r, t), Point(r, b), Point(l, b))
    private fun line(text: String, x: Float, y: Float, block: Int, conf: Float = 0.9f) =
        OcrLine(text, x, y, x + 0.3f, y + 0.03f, block, conf)

    @Test
    fun `to sider blir ett oppslag med ryggen der den er`() {
        val c = PictureBook.chooseCrop(listOf(rect(0.1f, 0.1f, 0.48f, 0.9f), rect(0.52f, 0.1f, 0.9f, 0.9f)), 3000, 2000, cover = false)
        assertEquals(Point(0.1f, 0.1f), c.quad.tl)
        assertEquals(Point(0.9f, 0.9f), c.quad.br)
        assertEquals(0.5f, assertNotNull(c.split), 0.01f)
    }

    @Test
    fun `fant den bare den hvite halvdelen, beholdes hele fotoet`() {
        // Venstre side er en mørk illustrasjon: detektoren ser bare høyre side.
        val c = PictureBook.chooseCrop(listOf(rect(0.5f, 0.05f, 0.95f, 0.95f)), 3000, 2000, cover = false)
        assertEquals(Quad.FULL, c.quad)
        assertEquals(0.5f, c.split)
        assertEquals(Quad.FULL, PictureBook.chooseCrop(emptyList(), 3000, 2000, cover = false).quad)
    }

    @Test
    fun `stående side og forside deles ikke`() {
        val page = rect(0.1f, 0.1f, 0.9f, 0.9f)
        assertNull(PictureBook.chooseCrop(listOf(page), 2000, 3000, cover = false).split)
        assertEquals(page, PictureBook.chooseCrop(listOf(page), 2000, 3000, cover = false).quad)
        assertNull(PictureBook.chooseCrop(listOf(rect(0.02f, 0.02f, 0.98f, 0.98f)), 3000, 2300, cover = true).split)
    }

    @Test
    fun `teksten fordeles på sidene, uten sidetall og rusk`() {
        val lines = listOf(
            line("Det var en gang en liten", 0.1f, 0.70f, 0),
            line("bjørn som ikke ville so-", 0.1f, 0.74f, 0),
            line("ve om natten.", 0.1f, 0.78f, 0),
            line("«God natt», sa mamma.", 0.6f, 0.72f, 1),
            line("14", 0.1f, 0.95f, 2),
            line("vy", 0.7f, 0.30f, 3, conf = 0.2f),
        )
        val (left, right) = PictureBook.texts(lines, 0.5f)
        assertEquals("Det var en gang en liten bjørn som ikke ville sove om natten.", left)
        assertEquals("«God natt», sa mamma.", right)
        assertEquals("$left\n\n$right", PictureBook.texts(lines, null).first)
    }

    @Test
    fun `vers beholder linjene`() {
        val lines = listOf(
            line("Lille venn, nå er det kveld,", 0.1f, 0.2f, 0),
            line("Månen skinner på vårt fjell,", 0.1f, 0.25f, 0),
            line("Lukk nå øynene og sov,", 0.1f, 0.3f, 0),
        )
        assertEquals(3, PictureBook.cleanText(lines).lines().size)
    }

    @Test
    fun `stående vises sidene hver for seg, liggende hele oppslaget`() {
        val book = listOf(Layout(null, false), Layout(0.5f, false), Layout(0.5f, together = true))
        val portrait = PictureBook.views(book, landscape = false)
        assertEquals(listOf(View(0, Half.WHOLE), View(1, Half.LEFT), View(1, Half.RIGHT), View(2, Half.WHOLE)), portrait)
        val landscape = PictureBook.views(book, landscape = true)
        assertEquals(3, landscape.size)
        // Snur telefonen på høyre side av oppslag 1, og tilbake.
        assertEquals(1, PictureBook.indexOf(landscape, portrait[2]))
        assertEquals(1, PictureBook.indexOf(portrait, landscape[1]))
        assertEquals(0, PictureBook.indexOf(emptyList(), landscape[1]))
    }
}
