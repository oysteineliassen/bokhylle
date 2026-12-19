package no.oystein.bokhylle.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DuplicatesTest {
    private val side47 = "Kroppen er programmert til å gjøre ulike ting på ulike tider av døgnet, og genene som styrer de ulike " +
        "prosessene, er styrt av døgnrytmer. Alle levende vesener har en innebygd døgnrytme."
    private val side48 = "Det å spise når kroppen er innstilt på å sove, ser ut til å spille en rolle i vektøkning og metabolske " +
        "forstyrrelser. Studier på vektøkning har vist at samme mengde energi gir større økning."
    private fun page(id: Long, number: String?, text: String, claude: Boolean = false, confidence: Float = 0.8f, accepted: Boolean = false) =
        Duplicates.Input(id, number, text, claude, confidence, accepted)

    @Test
    fun `samme side to ganger skjules, den beste beholdes`() {
        // Andre bilde litt dårligere lest (noen tegn feil), men analysert av Claude: det beholdes.
        val pages = listOf(page(1, "47", side47), page(2, "47", side47.replace("ø", "o").replace("å", "a"), claude = true), page(3, "48", side48))
        assertEquals(mapOf(1L to 2L), Duplicates.hidden(pages))
        // Uten Claude: sikrest tekstgjenkjenning.
        assertEquals(mapOf(2L to 1L), Duplicates.hidden(listOf(page(1, "47", side47, confidence = 0.9f), page(2, "47", side47, confidence = 0.7f))))
    }

    @Test
    fun `ulike sider skjules ikke`() {
        // Samme sidetall (feillest), men ulik tekst.
        assertTrue(Duplicates.hidden(listOf(page(1, "47", side47), page(2, "47", side48))).isEmpty())
        // Lik tekst, men ulike sidetall: ikke samme side.
        assertTrue(Duplicates.hidden(listOf(page(1, "47", side47), page(2, "49", side47))).isEmpty())
        // Blanke sider og bildesider.
        assertTrue(Duplicates.hidden(listOf(page(1, null, ""), page(2, null, ""))).isEmpty())
    }

    @Test
    fun `uten sidetall kreves nesten lik tekst, og godkjente sider skjules ikke`() {
        assertEquals(mapOf(2L to 1L), Duplicates.hidden(listOf(page(1, null, side47, confidence = 0.9f), page(2, null, side47))))
        // Én med og én uten sidetall: ikke sikkert at det er samme side.
        assertTrue(Duplicates.hidden(listOf(page(1, "47", side47), page(2, null, side47))).isEmpty())
        assertTrue(Duplicates.hidden(listOf(page(1, "47", side47), page(2, "47", side47, confidence = 0.1f, accepted = true))).isEmpty())
    }
}
