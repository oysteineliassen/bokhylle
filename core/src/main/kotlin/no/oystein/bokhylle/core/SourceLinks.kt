package no.oystein.bokhylle.core

/**
 * Lenker i EPUB-en fra hevede tall i teksten til kildelisten («Kilder», «Noter») bakerst i boka eller i kapittelet.
 * Begynner nummereringen på nytt for hvert kapittel, brukes kapittelets egen del av listen. Er det tvil om hvilken
 * oppføring et tall hører til, gis ingen lenke: en lenke til feil kilde er verre enn ingen.
 */
class SourceLinks(pages: List<PageLayout>, tocPages: Set<Int> = emptySet()) {
    /** En oppføring i kildelisten: linje [line] i blokk [block] på boksiden [page]. */
    data class Entry(val page: Int, val block: Int, val line: Int, val number: Int) {
        val id get() = "k$page-$block-$line"
    }

    private class Line(val page: Int, val block: Int, val line: Int, val text: String, val heading: Boolean) {
        val number = if (heading) null else NUMBERED.find(text)?.groupValues?.get(1)?.toInt()
    }

    /** Sammenhengende nummerering i en kildeliste, med overskriftene den står under («Kapittel 3»). */
    private class Group(val titles: List<String>) {
        val entries = LinkedHashMap<Int, Entry>()
    }

    private class SourceList(val first: Int, var last: Int, val named: Boolean) {
        val lines = mutableListOf<Line>()
        var groups = emptyList<Group>()
        /** Der kapittelet til hver gruppe begynner i boka: (bokside, blokk), eller null når det er uvisst. */
        var starts = emptyList<Heading?>()
        /** Siste oppføring: teksten etter den hører til neste kapittel. */
        val end get() = groups.last().entries.values.last()
    }

    /** En overskrift i boka. [opening]: den står øverst på siden, som et nytt kapittel gjør. */
    private class Heading(val page: Int, val block: Int, val title: String, val opening: Boolean) {
        fun isBefore(page: Int, block: Int) = this.page < page || (this.page == page && this.block <= block)
    }

    private val lists: List<SourceList>
    private val byPlace: Map<Triple<Int, Int, Int>, Entry>
    /** Hele boka har én nummerering: hvert tall finnes bare ett sted. */
    private val unique: Map<Int, Entry>?

    init {
        val found = findLists(pages, tocPages)
        val headings = pages.flatMapIndexed { pi, layout ->
            if (pi in tocPages || found.any { pi in it.first..it.last }) return@flatMapIndexed emptyList()
            val top = layout.blocks.indices.filter { layout.blocks[it].type != BlockType.FIGURE }.take(2)
            layout.blocks.mapIndexedNotNull { bi, b -> if (b.type == BlockType.HEADING) Heading(pi, bi, BookOutline.label(b.text), bi in top) else null }
        }
        found.forEach { it.groups = groups(it.lines, headings) }
        // Uten overskriften «Kilder» må listen være lang og stå bakerst: «20 råd for bedre søvn» er ikke en kildeliste.
        lists = found.filter { l -> l.groups.isNotEmpty() && (l.named || (l.groups.sumOf { it.entries.size } >= MIN_UNNAMED && l.first * 2 >= pages.size)) }
        lists.filter { it.groups.size > 1 }.forEach { it.starts = starts(it.groups, headings) }
        byPlace = lists.flatMap { it.groups }.flatMap { it.entries.values }.associateBy { Triple(it.page, it.block, it.line) }
        unique = byPlace.values.groupBy { it.number }.takeIf { m -> m.values.all { it.size == 1 } }?.mapValues { it.value.single() }
    }

    /** Oppføringen som begynner på linjen, eller null. */
    fun entryAt(page: Int, block: Int, line: Int): Entry? = byPlace[Triple(page, block, line)]

    /** Oppføringen tallet [number] på boksiden [page] (i blokk [block]) viser til, eller null når det er tvil. */
    fun find(page: Int, block: Int, number: String): Entry? {
        val n = number.toIntOrNull() ?: return null
        if (unique != null) return unique[n]
        // Kilder etter hvert kapittel: den neste listen er kapittelets egen.
        val list = lists.firstOrNull { it.end.page > page || (it.end.page == page && it.end.block >= block) } ?: return null
        // Kapittelets egen del av listen. Er begynnelsen på de neste kapitlene ukjent, kan tallet høre til dem også.
        val from = list.starts.indexOfLast { it?.isBefore(page, block) == true }
        val to = (from + 1 until list.starts.size).firstOrNull { list.starts[it] != null } ?: list.groups.size
        return list.groups.subList(from.coerceAtLeast(0), to).mapNotNull { it.entries[n] }.singleOrNull()
    }

    companion object {
        private const val MIN_UNNAMED = 15
        /** «21. Monteiro, C. A. …», «21) …», «21 …». */
        private val NUMBERED = Regex("""^(\d{1,3})[.)]?\s+\S""")
        private val LABEL = Regex("""^\d{1,3}[.)]?(?=\s)""")
        private val PENDING = Regex("""<a class="kilde"([^>]*) href="#(k\d+-\d+-\d+)">([^<]*)</a>""")
        private val names = setOf(
            "kilder", "kildeliste", "kildehenvisninger", "referanser", "referanseliste", "noter", "sluttnoter", "fotnoter", "litteratur",
            "litteraturliste", "litteraturhenvisninger", "bibliografi", "sources", "references", "notes", "endnotes", "bibliography",
        )

        private fun isListName(heading: String): Boolean {
            val words = heading.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() && it != "og" && it != "and" }
            return words.isNotEmpty() && words.all { it in names }
        }

        private fun linesOf(page: Int, layout: PageLayout): List<Line> = layout.blocks.flatMapIndexed { bi, b ->
            when (b.type) {
                BlockType.HEADING -> listOf(Line(page, bi, 0, BookOutline.label(b.text), true))
                BlockType.PARAGRAPH -> b.text.trim().lines().mapIndexed { li, t -> Line(page, bi, li, t.trim(), false) }
                else -> emptyList()
            }.filter { it.text.isNotEmpty() }
        }

        private fun follows(previous: Int, n: Int) = n in previous + 1..previous + 5

        private fun findLists(pages: List<PageLayout>, tocPages: Set<Int>): List<SourceList> {
            val out = mutableListOf<SourceList>()
            var open: SourceList? = null
            var announced = false // «Kilder» stod nederst på forrige side, uten oppføringer
            pages.forEachIndexed { pi, layout ->
                val lines = if (pi in tocPages) emptyList() else linesOf(pi, layout)
                val texts = lines.filter { !it.heading }
                val count = texts.count { it.number != null }
                val isList = count >= 5 && count >= 0.7f * texts.size
                val name = lines.indexOfFirst { isListName(it.text) }
                val before = if (name >= 0) lines.take(name) else lines
                val previous = open?.takeIf { it.last == pi - 1 }
                val lastNumber = previous?.lines?.lastOrNull { it.number != null }?.number
                val first = before.firstNotNullOfOrNull { it.number }
                val mostly = before.count { it.number != null } * 2 >= before.count { !it.heading }
                open = if (previous != null && first != null && ((name < 0 && isList) || (mostly && follows(lastNumber!!, first)))) {
                    previous.also { it.lines += before; it.last = pi }
                } else if (name < 0 && isList) SourceList(pi, pi, named = announced).also { it.lines += lines; out += it }
                else null
                announced = false
                if (name >= 0) {
                    val after = lines.drop(name + 1)
                    if (after.any { it.number != null }) open = SourceList(pi, pi, named = true).also { it.lines += after; out += it }
                    else announced = after.isEmpty()
                }
            }
            return out
        }

        /**
         * Deler listen i sammenhengende nummereringer. Et enslig tall som ikke passer («12» lest for 112, «718» for 118)
         * hoppes over; et hull (en side som mangler) godtas når nummereringen fortsetter derfra. «4 Søvn» rett før en ny
         * nummerering er overskriften på neste kapittel, ikke kilde 4, når boka har et kapittel som heter det.
         */
        private fun groups(lines: List<Line>, headings: List<Heading>): List<Group> {
            val out = mutableListOf<Group>()
            val numbered = lines.withIndex().filter { it.value.number != null }
            var last: Int? = null
            var titlesFrom = 0
            numbered.forEachIndexed { k, (at, line) ->
                val n = line.number!!
                val next = numbered.getOrNull(k + 1)?.value?.number
                if (next == 1 && headings.any { numberOf(it.title) == n && match(it.title, line.text) == Match.NAME }) return@forEachIndexed
                if (last == null || !follows(last!!, n)) {
                    val credible = if (next == null) n == 1 else follows(n, next) || (n == 1 && next == 1)
                    if (!credible) return@forEachIndexed
                    val back = last != null && n > 2 && n in last!! - 4..last!!
                    // «9» lest for 6 rett før 7: gå tilbake til riktig nummerering.
                    if (back) out.last().entries.keys.removeAll { it >= n }
                    else if (last == null || n <= last!!) {
                        out += Group(lines.subList(titlesFrom, at).filter { it.text.length <= 100 && !isListName(it.text) }.map { it.text })
                    }
                }
                out.last().entries.putIfAbsent(n, Entry(line.page, line.block, line.line, n))
                last = n
                titlesFrom = at + 1
            }
            return out.filter { it.entries.isNotEmpty() }
        }

        private enum class Match { NAME, NUMBER }

        private val CHAPTER = Regex("""^(?:kapittel\s+)?(\d{1,3})(?=[.:\s]|$)""", RegexOption.IGNORE_CASE)
        private fun numberOf(s: String) = CHAPTER.find(s)?.groupValues?.get(1)?.toInt()
        private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

        /**
         * Er overskriften i boka og den i kildelisten samme kapittel? «3 Lys og liv» og «Lys og liv» har samme navn;
         * «3 Lys og liv» og «Kapittel 3» har bare samme nummer, og det har også «3 råd».
         */
        private fun match(heading: String, listed: String): Match? {
            val a = numberOf(heading)
            val b = numberOf(listed)
            val x = norm(heading.replaceFirst(CHAPTER, ""))
            val y = norm(listed.replaceFirst(CHAPTER, ""))
            if (x.isEmpty() || y.isEmpty()) return Match.NUMBER.takeIf { a != null && a == b }
            // Forkortet navn i listen («2 Varme» for «2 Varme og kulde») må være langt nok til å bety noe når nummeret ikke er likt.
            val enough = if (a != null && a == b) 3 else 6
            return Match.NAME.takeIf { (a == null || b == null || a == b) && (x == y || (minOf(x.length, y.length) >= enough && (x.startsWith(y) || y.startsWith(x)))) }
        }

        /** Finner overskriften i boka for hver gruppe, i rekkefølge. Bare nummeret er nok når det er én overskrift å velge mellom. */
        private fun starts(groups: List<Group>, headings: List<Heading>): List<Heading?> {
            fun candidates(g: Group, from: Int, to: Int, kind: Match) =
                (from until to).filter { i -> g.titles.any { match(headings[i].title, it) == kind } }
            val out = arrayOfNulls<Int>(groups.size)
            var from = 0
            groups.forEachIndexed { k, g -> candidates(g, from, headings.size, Match.NAME).firstOrNull()?.let { out[k] = it; from = it + 1 } }
            groups.forEachIndexed { k, g ->
                if (out[k] != null) return@forEachIndexed
                val after = (out.take(k).lastOrNull { it != null } ?: -1) + 1
                val before = out.drop(k + 1).firstOrNull { it != null } ?: headings.size
                val all = candidates(g, after, before, Match.NUMBER).filter { headings[it].opening || headings[it].title.startsWith("kapittel", ignoreCase = true) }
                out[k] = all.singleOrNull() ?: all.singleOrNull { norm(headings[it].title.replaceFirst(CHAPTER, "")).isEmpty() }
            }
            return out.map { it?.let(headings::get) }
        }

        /** Lenken fra tallet i teksten; filen fylles inn av [resolve] når kildelisten er skrevet. */
        fun reference(entry: Entry, text: String, id: String?) = "<a class=\"kilde\"" + (id?.let { " id=\"$it\"" } ?: "") + " href=\"#${entry.id}\">$text</a>"

        /** Oppføringen i kildelisten ([xhtml] er linjen), med nummeret som lenke tilbake til [back] når det er brukt i teksten. */
        fun target(entry: Entry, xhtml: String, back: String?): String = xhtml.replaceFirst(LABEL) { m ->
            if (back != null) "<a id=\"${entry.id}\" href=\"$back\">${m.value}</a>" else "<span id=\"${entry.id}\">${m.value}</span>"
        }

        /** Setter inn filene kildelisten havnet i ([files]: oppføringens id → fil) i kapittelet som ligger i [file]. */
        fun resolve(xhtml: String, file: String, files: Map<String, String>): String = xhtml.replace(PENDING) { m ->
            val (attributes, id, text) = m.destructured
            val home = files[id] ?: return@replace text
            "<a$attributes href=\"${if (home == file) "" else home}#$id\">$text</a>"
        }

        private inline fun String.replaceFirst(regex: Regex, transform: (MatchResult) -> String): String {
            val m = regex.find(this) ?: return this
            return substring(0, m.range.first) + transform(m) + substring(m.range.last + 1)
        }
    }
}
