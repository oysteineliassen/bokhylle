package no.oystein.bokhylle.core

/** Finner sider ut fra sidetall skrevet av brukeren: «407, 409 412-415» eller «xii». */
object PagePicker {
    /** [found]: plassen i boka for sidene som ble funnet. [missing]: det som er skrevet, men ikke finnes i boka. */
    data class Result(val found: List<Int>, val missing: List<String>)

    private val DASH = Regex("\\s*[-–—]\\s*")
    private val SEPARATOR = Regex("[,;.\\s]+|\\bog\\b")

    /** [labels] er sidetallene i bokas rekkefølge; utledede sidetall i parentes («(9)») teller også. */
    fun find(text: String, labels: List<String?>): Result {
        val numbers = labels.map { l -> l?.trim('(', ')')?.let(PageNumber::parse) }
        val found = sortedSetOf<Int>()
        val missing = mutableListOf<String>()
        for (part in text.lowercase().replace(DASH, "-").split(SEPARATOR).filter { it.isNotEmpty() }) {
            val ends = part.split('-').map(PageNumber::parse)
            val from = ends.first()
            val to = ends.last()
            val hits = if (ends.size > 2 || from == null || to == null || from.roman != to.roman) emptyList()
            else numbers.indices.filter { i -> numbers[i]?.let { it.roman == from.roman && it.value in from.value..to.value } == true }
            if (hits.isEmpty()) missing += part else found += hits
        }
        return Result(found.toList(), missing)
    }
}
