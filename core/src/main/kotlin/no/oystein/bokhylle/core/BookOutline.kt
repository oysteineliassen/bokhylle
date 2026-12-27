package no.oystein.bokhylle.core

/**
 * Innholdslisten i EPUB-en (nav.xhtml og toc.ncx): hvilke overskrifter som er med, og hvilke som ligger under en
 * «DEL n». Overskrifter på bokas egne innholdssider er ikke kapitler og er ikke med.
 */
object BookOutline {
    /** En overskrift som får egen plass i innholdslisten: boksiden, blokken på siden og teksten i listen. */
    data class Entry(val page: Int, val block: Int, val title: String)

    data class Node<T>(val title: String, val target: T, val children: List<Node<T>> = emptyList())

    /** Overskriften på én linje, uten fotnotemerker. */
    fun label(text: String) = text.replace(PageLayout.FOOTNOTE_REF, "").replace(Regex("\\s+"), " ").trim()

    private val part = Regex("""^del\s+(\d{1,2}|\p{L}+)(?![\p{L}\d])(.*)$""", RegexOption.IGNORE_CASE)
    private val words = listOf("en", "to", "tre", "fire", "fem", "seks", "sju", "åtte", "ni", "ti")

    /** «DEL 2 – Huden» → 2 og «– Huden». Godtar også romertall og tallord («DEL II», «Del to:»), men ikke «Del i et fellesskap». */
    private fun part(title: String): Pair<Int, String>? {
        val (token, rest) = part.find(label(title))?.destructured ?: return null
        val tail = rest.trim()
        token.toIntOrNull()?.let { return it to tail }
        val separated = tail.isEmpty() || tail.first() in ":.–—-"
        val roman = Roman.parse(token)
        if (roman != null && (separated || token.all { it.isUpperCase() })) return roman to tail
        val word = words.indexOf(token.lowercase().replace('é', 'e')) + 1
        return if (word > 0 && separated) word to tail else null
    }

    fun isPart(title: String) = part(title) != null

    private val chapterNumber = Regex("""^(?:kapittel\s+)?(\d{1,3})(?=[.:\s]|$)""", RegexOption.IGNORE_CASE)
    private fun numberOf(title: String) = chapterNumber.find(title)?.groupValues?.get(1)?.toInt()

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    private val tocNames = setOf("innhold", "innholdsfortegnelse", "innholdsoversikt", "contents", "tableofcontents")

    /**
     * Bokas egne innholdssider: de som ser slik ut (se [TocLinks.isTocPage]), sider med overskriften «Innhold», og
     * fortsettelsen på siden etter selv om det bare står et par oppføringer der.
     */
    fun tocPages(pages: List<PageLayout>): Set<Int> {
        val out = mutableSetOf<Int>()
        pages.forEachIndexed { i, layout ->
            val lines = textBlocks(layout).flatMap { it.value.text.lines() }.map(::label).filter { it.isNotEmpty() }
            val named = layout.blocks.firstOrNull { it.type == BlockType.HEADING }?.let { norm(label(it.text)) in tocNames } == true
            // «DEL 1» og «Kapittel 1» ser også ut som tekst med sidetall, men er overskrifter i boka.
            val hits = lines.count { l -> TocLinks.entries(l).isNotEmpty() && part(l)?.second?.isEmpty() != true && norm(l).removePrefix("kapittel").any { !it.isDigit() } }
            if (named || TocLinks.isTocPage(layout) || (i - 1 in out && hits >= 2 && hits >= 0.6f * lines.size)) out += i
        }
        return out
    }

    private fun textBlocks(layout: PageLayout) = layout.blocks.withIndex().filter { (_, b) ->
        b.type != BlockType.FIGURE && b.type != BlockType.CAPTION && b.type != BlockType.FOOTNOTE && (b.text.isNotBlank() || b.title != null)
    }

    /** Overskriftene som skal i innholdslisten, i bokas rekkefølge. */
    fun entries(pages: List<PageLayout>): List<Entry> {
        val toc = tocPages(pages)
        val partsInBook = pages.withIndex().filter { it.index !in toc }.flatMap { it.value.blocks }
            .filter { it.type == BlockType.HEADING }.mapNotNull { part(it.text)?.first }.toSet()
        return pages.flatMapIndexed { pi, layout ->
            val texts = textBlocks(layout)
            val first = texts.firstOrNull()?.takeIf { it.value.type == BlockType.HEADING }
            val opening = first?.let { part(it.value.text) }
            if (pi in toc) {
                // Skilleside for en del med liste over kapitlene sine: delen er med, listen ikke.
                val ownList = opening != null && opening.first !in partsInBook && pi - 1 !in toc && pi + 1 !in toc &&
                    !Regex("""(^|\s)\d{1,4}$""").containsMatchIn(opening.second)
                return@flatMapIndexed if (ownList) listOf(Entry(pi, first!!.index, label(first.value.text))) else emptyList()
            }
            // Skilleside med «DEL 1» og navnet på delen som to overskrifter: én oppføring.
            val name = texts.getOrNull(1)?.value
            if (opening?.second?.isEmpty() == true && texts.size == 2 && name!!.type == BlockType.HEADING && !isPart(name.text) && numberOf(label(name.text)) == null) {
                return@flatMapIndexed listOf(Entry(pi, first!!.index, "${label(first.value.text).trimEnd('.', ':')}: ${label(name.text)}"))
            }
            layout.blocks.mapIndexedNotNull { bi, b ->
                if (b.type == BlockType.HEADING) label(b.text).takeIf { it.isNotEmpty() }?.let { Entry(pi, bi, it) } else null
            }
        }
    }

    private val backMatter = setOf(
        "etterord", "epilog", "takk", "takksigelser", "noter", "sluttnoter", "fotnoter", "referanser", "referanseliste", "litteratur",
        "litteraturliste", "kilder", "kildeliste", "bibliografi", "register", "stikkord", "stikkordregister", "stikkordsregister",
        "ordliste", "ordforklaringer", "kolofon",
    )
    private val backMatterStart = listOf("omforfatter", "vedlegg", "appendiks", "tilleggsnoter")

    /**
     * Der det som hører til hele boka begynner etter den siste delen (etterord, noter, register). «Referanser» som går
     * igjen i flere kapitler, eller som følges av et nytt kapittel, hører til kapittelet.
     */
    private fun backStart(titles: List<String>): Int {
        val lastPart = titles.indexOfLast(::isPart)
        if (lastPart < 0) return titles.size
        val names = titles.map(::norm)
        return (lastPart + 1 until titles.size).firstOrNull { i ->
            val highest = titles.take(i).filterNot(::isPart).mapNotNull(::numberOf).maxOrNull()
            (names[i] in backMatter || backMatterStart.any { names[i].startsWith(it) }) && names.count { it == names[i] } == 1 &&
                (highest == null || titles.drop(i + 1).none { (numberOf(it) ?: 0) > highest })
        } ?: titles.size
    }

    /** Legger kapitlene under «DEL n» de står i. Uten deler blir listen flat. */
    fun <T> tree(items: List<Pair<String, T>>): List<Node<T>> {
        val back = backStart(items.map { it.first })
        val out = mutableListOf<Node<T>>()
        var inPart = false
        items.forEachIndexed { i, (title, target) ->
            val node = Node(title, target)
            if (i >= back) inPart = false
            if (isPart(title)) inPart = true
            if (inPart && !isPart(title)) out[out.lastIndex] = out.last().let { it.copy(children = it.children + node) }
            else out += node
        }
        return out
    }
}
