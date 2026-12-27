package no.oystein.bokhylle.core

/**
 * Fotnotene på én bokside i EPUB-en, med lenker fra tallet i teksten til noten og tilbake. Noten må ligge i samme fil
 * som tallet for å vises som popup, og en bokside kan være delt på flere filer når en overskrift står midt på den.
 * [numbers] er numrene på sidens fotnoter i rekkefølge.
 */
class EpubNotes(private val page: Int, private val numbers: List<String?>) {
    /** Filen noten hører hjemme i: der den første henvisningen til den står. */
    private val files = mutableMapOf<Int, String>()
    /** Id-en til den første henvisningen, som noten lenker tilbake til. */
    private val refs = mutableMapOf<Int, String>()

    private fun indexOf(number: String) = numbers.indexOfFirst { it?.trim() == number }

    fun id(note: Int) = "n$page-$note"
    fun backLink(note: Int): String? = refs[note]
    fun fileOf(note: Int, otherwise: String): String = files.getOrPut(note) { otherwise }

    /**
     * Gjør «[^3]» og «[^32,33]» i [xhtml], som står i [file], til hevede tall med lenke til fotnoten. Tall uten fotnote på
     * siden sendes til [other] (kildelisten), som gir lenken eller null.
     */
    fun link(xhtml: String, file: String, other: (String) -> String? = { null }): String = xhtml.replace(PageLayout.FOOTNOTE_REF) { m ->
        val ref = m.groupValues[1]
        var anchor: String? = null
        val linked = ref.replace(TOKEN) { t ->
            val note = indexOf(t.value)
            if (note < 0) return@replace other(t.value) ?: t.value
            val home = fileOf(note, file)
            // Bare den første henvisningen får id: den samme noten kan være brukt flere ganger på siden.
            val first = note !in refs
            if (first) refs[note] = "r$page-$note"
            anchor = anchor ?: refs[note]
            "<a epub:type=\"noteref\"" + (if (first) " id=\"r$page-$note\"" else "") + " href=\"${if (home == file) "" else home}#${id(note)}\">${t.value}</a>"
        }
        // «75–77»: også 76 hører til denne henvisningen.
        anchor?.let { a -> Sources.numbers(ref).map(::indexOf).filter { it >= 0 && it !in refs }.forEach { if (fileOf(it, file) == file) refs[it] = a } }
        "<sup>$linked</sup>"
    }

    private companion object {
        val TOKEN = Regex("[^\\s,;–-]+")
    }
}
