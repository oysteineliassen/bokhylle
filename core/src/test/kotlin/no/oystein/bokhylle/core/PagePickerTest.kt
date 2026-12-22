package no.oystein.bokhylle.core

import kotlin.test.Test
import kotlin.test.assertEquals

class PagePickerTest {
    private val labels = listOf("xii", null, "407", "(408)", "409", "410", "412")

    @Test
    fun enkeltsiderOgOmrader() {
        assertEquals(PagePicker.Result(listOf(2, 3, 5, 6), emptyList()), PagePicker.find("407, 408 og 410 – 415", labels))
        assertEquals(listOf(0), PagePicker.find("XII", labels).found)
    }

    @Test
    fun sierFraOmDetSomIkkeFinnes() {
        assertEquals(PagePicker.Result(listOf(4), listOf("411", "abc", "x-409")), PagePicker.find("409; 411 abc x-409", labels))
        assertEquals(PagePicker.Result(emptyList(), emptyList()), PagePicker.find("  ", labels))
    }
}
