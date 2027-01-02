package no.oystein.bokhylle.core

import kotlin.math.abs

/** Hvordan et avsnitt står i forhold til margen i boka. Uten verdi: helt ute i margen (eller ukjent). */
enum class Indent(val json: String) {
    /** Første linje er rykket inn, slik de fleste romaner markerer nye avsnitt. */
    FIRST("first"),
    /** Første linje stikker ut og resten er rykket inn, f.eks. en litteraturliste. */
    HANGING("hanging"),
    /** Som [HANGING], men hele punktet er også rykket inn: «22. juli: Russiske styrker …». */
    HANGING_INSET("hanging_inset"),
    /** Hele avsnittet er rykket inn, f.eks. et sitat eller et dikt. */
    BLOCK("block"),
    ;

    val hanging get() = this == HANGING || this == HANGING_INSET

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.json == name }
    }
}

/**
 * Finner innrykkene i boka ut fra hvor telefonens tekstgjenkjenning så linjene: innrykk på første linje, punkter med
 * hengende innrykk (datoer, nummer), innrykkede sitater og blanke linjer mellom avsnitt. Claude leverer bare teksten.
 */
object Indents {
    /** Så mye av tekstbredden må en linje være rykket inn for å regnes som innrykket. */
    private const val MIN = 0.016f
    /** Lenger inn enn dette er det ikke et avsnittsinnrykk, men midtstilt eller høyrestilt tekst. */
    private const val MAX = 0.12f
    private const val SAME = 0.013f
    private const val MAX_LABEL = 24

    private class Word(val text: String, val left: Float, val right: Float, val y: Float, val height: Float)

    /** En hel linje på siden. Tekstgjenkjenningen deler noen ganger «22. juli:» og teksten etter i to. */
    private class Row(val words: MutableList<Word>) {
        val text get() = SceneBreaks.norm(words.joinToString(" ") { it.text })
        val first get() = words.firstOrNull { w -> w.text.any(Char::isLetterOrDigit) } ?: words.first()
        val left get() = first.left
        val y get() = (words.firstOrNull { w -> w.text.count(Char::isLetterOrDigit) >= 2 } ?: first).y
        val width get() = words.last().right - words.first().left
    }

    /** Et avsnitt slik det står på siden: innrykket på første linje og på resten, som andel av tekstbredden. */
    private class Measured(val first: Float, val rest: Float?, val row: Row, val offsets: List<Float>, val space: Boolean) {
        var indent: Indent? = null
        var label = 0
        /** Kolonnen teksten står i, for punkter på bare én linje. */
        var column: Float? = null
    }

    fun measure(pages: List<Pair<PageLayout, List<OcrLine>>>): List<PageLayout> {
        val layouts = pages.map { it.first }
        val measured = pages.mapIndexed { pi, (layout, lines) -> if (TocLinks.isTocPage(layout)) null else page(layout, lines, continues(layouts, pi)) }

        // Bruker boka innrykk på nye avsnitt? Det første etter en overskrift eller et skille står gjerne helt ute likevel.
        fun follows(pi: Int, bi: Int): Boolean {
            val prev = layouts[pi].blocks.getOrNull(bi - 1) ?: layouts.getOrNull(pi - 1)?.blocks?.lastOrNull { it.type != BlockType.FOOTNOTE } ?: return false
            return prev.type == BlockType.PARAGRAPH && !SceneBreaks.isBreak(prev)
        }
        val plain = measured.flatMapIndexed { pi, m -> m.orEmpty().filter { (bi, p) -> follows(pi, bi) && !p.space && (p.indent == null || p.indent == Indent.FIRST) }.values }
        val indented = plain.count { it.indent == Indent.FIRST }
        val uses = indented >= 3 && indented * 2 >= plain.size

        return layouts.mapIndexed { pi, layout ->
            val m = measured[pi]
            val blocks = layout.blocks.mapIndexed { bi, b ->
                if (b.type != BlockType.PARAGRAPH || SceneBreaks.isBreak(b)) return@mapIndexed b.plain()
                val p = m?.get(bi)
                val indent = when {
                    p == null -> Indent.FIRST.takeIf { uses && m != null && follows(pi, bi) && !(bi == 0 && continues(layouts, pi)) }
                    p.indent == Indent.FIRST -> Indent.FIRST.takeIf { uses }
                    else -> p.indent
                }
                b.copy(indent = indent, label = p?.label ?: 0, space = p?.space == true)
            }
            if (blocks == layout.blocks) layout else layout.copy(blocks = blocks)
        }
    }

    private fun LayoutBlock.plain() = if (indent == null && label == 0 && !space) this else copy(indent = null, label = 0, space = false)

    /** Første avsnitt på siden er resten av det siste på forrige side. */
    private fun continues(layouts: List<PageLayout>, pi: Int): Boolean {
        val text = layouts[pi].blocks.firstOrNull()?.takeIf { it.type == BlockType.PARAGRAPH }?.text ?: return false
        return layouts[pi].continuesFromPrevious || layouts.getOrNull(pi - 1)?.continuesToNext == true || text.firstOrNull()?.isLowerCase() == true
    }

    private fun rows(lines: List<OcrLine>): List<Row> {
        val parts = lines.filter { it.text.any(Char::isLetterOrDigit) }.map { l ->
            l.elements.filter { it.text.isNotBlank() }.map { Word(it.text, it.left, it.right, (it.top + it.bottom) / 2, it.height) }
                .ifEmpty { listOf(Word(l.text, l.left, l.right, l.centerY, l.height)) }.sortedBy { it.left }
        }.sortedBy { it.first().left }
        val out = mutableListOf<Row>()
        for (words in parts) {
            val start = words.first()
            val row = out.filter { r -> r.words.last().let { it.right <= start.left + 0.01f && abs(it.y - start.y) < minOf(it.height, start.height) * 0.6f } }
                .minByOrNull { r -> abs(r.words.last().y - start.y) }
            if (row != null) row.words += words else out += Row(words.toMutableList())
        }
        return out.sortedBy { it.y }
    }

    /** Avsnittene på én side (blokk → måling), eller null når margen ikke lar seg finne. */
    private fun page(layout: PageLayout, lines: List<OcrLine>, continues: Boolean): Map<Int, Measured>? {
        val rows = rows(lines)
        if (rows.size < 4) return null
        val width = rows.maxOf { it.width }
        val pitch = rows.zipWithNext { a, b -> b.y - a.y }.median()
        if (width <= 0f || pitch <= 0f) return null

        // Hvilke linjer hører til hvilket avsnitt?
        val starts = LinkedHashMap<Int, Int>()
        var from = 0
        layout.blocks.forEachIndexed { bi, b ->
            if (b.type != BlockType.PARAGRAPH || SceneBreaks.isBreak(b)) return@forEachIndexed
            val scores = (from until rows.size).map { it to SceneBreaks.startScore(b.text, rows[it].text) }
            val best = scores.firstOrNull { it.second >= 0.95 } ?: scores.filter { it.second >= 0.7 }.maxByOrNull { it.second } ?: return@forEachIndexed
            starts[bi] = best.first
            from = best.first + 1
        }
        val rest = starts.entries.zip(starts.values.drop(1) + rows.size).associate { (start, next) ->
            val length = SceneBreaks.norm(layout.blocks[start.key].text).length
            var read = rows[start.value].text.length
            start.key to rows.subList(start.value + 1, next).takeWhile { r -> (read < length - 3).also { read += r.text.length } }
        }

        // Margen: der linjene inne i avsnittene begynner. Den kan helle litt på bildet.
        val inner = rest.values.flatten() + listOfNotNull(starts[0]?.takeIf { continues }?.let { rows[it] })
        val margin = margin(inner, width) ?: return null
        fun offset(r: Row, left: Float = r.left) = (left - margin(r.y)) / width

        val gaps = starts.values.filter { it > 0 }.map { (rows[it].y - rows[it - 1].y) / pitch }
        val tight = gaps.median() <= 1.35f
        val wordHeight = rows.flatMap { it.words }.map { it.height }.median()
        val out = LinkedHashMap<Int, Measured>()
        for ((bi, at) in starts) {
            if (bi == 0 && continues) continue
            val row = rows[at]
            val text = layout.blocks[bi].text
            // En stor forbokstav skyver linjene ved siden av seg inn.
            if (row.first.height > wordHeight * 1.8f) continue
            // Anførselstegn og tankestrek foran teksten hører til linjen.
            val left = if (text.trimStart().firstOrNull()?.isLetterOrDigit() == true) row.left else row.words.first().left
            val offsets = rest.getValue(bi).map { offset(it) }.sorted()
            val prev = layout.blocks.getOrNull(bi - 1)
            val space = tight && at > 0 && prev?.type == BlockType.PARAGRAPH && !SceneBreaks.isBreak(prev) &&
                (row.y - rows[at - 1].y) / pitch in 1.6f..5f && SceneBreaks.endsWith(prev.text, rows[at - 1].text)
            out[bi] = Measured(offset(row, left), offsets.getOrNull(offsets.size / 4), row, offsets, space).also { classify(it) }
        }

        // «28. juli: …» på bare én linje hører til listen når teksten står i samme kolonne som i punktet ved siden av.
        fun label(p: Measured, column: Float, text: String): Int {
            val words = p.row.words.dropWhile { it !== p.row.first }
            val k = words.indexOfFirst { abs(offset(p.row, it.left) - column) < SAME }
            if (k < 1) return 0
            var end = 0
            repeat(k) { end = text.indexOf(' ', end + 1).also { i -> if (i < 0) return 0 } }
            val same = TextCleaner.similarity(SceneBreaks.norm(text.take(end)), SceneBreaks.norm(words.take(k).joinToString("") { it.text })) >= 0.6
            return if (same && end <= MAX_LABEL) end else 0
        }
        for ((bi, p) in out) if (p.indent?.hanging == true) p.label = label(p, p.rest!!, layout.blocks[bi].text)
        for (order in listOf(out.keys.toList(), out.keys.reversed())) for (bi in order) {
            val p = out.getValue(bi)
            if (p.rest != null || p.indent?.hanging == true) continue
            val near = listOf(bi - 1, bi + 1).mapNotNull { out[it] }.firstOrNull { it.indent?.hanging == true && it.label > 0 && abs(it.first - p.first) < SAME } ?: continue
            val column = near.rest ?: near.column ?: continue
            val k = label(p, column, layout.blocks[bi].text)
            if (k > 0) { p.indent = near.indent; p.label = k; p.column = column }
        }
        return out
    }

    private fun classify(p: Measured) {
        val rest = p.rest
        p.indent = when {
            rest == null || rest <= MIN -> Indent.FIRST.takeIf { p.first in MIN..MAX }
            // Linjer som begynner litt her og der, er midtstilt tekst.
            p.offsets.last() - p.offsets.first() > MIN * 2 || rest > 0.4f -> null
            p.first < rest - MIN -> if (p.first > MIN) Indent.HANGING_INSET else Indent.HANGING
            else -> Indent.BLOCK
        }
    }

    /** Linjen margen følger nedover siden: høyde → venstre kant. */
    private fun margin(rows: List<Row>, width: Float): ((Float) -> Float)? {
        if (rows.size < 2) return null
        val low = rows.map { it.left }.sorted()[rows.size / 4]
        var flush = rows.filter { abs(it.left - low) < width * 0.022f }
        if (flush.size < 2) return null
        var slope = 0f
        var start = flush.map { it.left }.median()
        repeat(2) {
            slope = if (flush.size < 6) 0f else flush.indices.flatMap { i ->
                (i + 1 until flush.size).filter { j -> flush[j].y - flush[i].y > 0.1f }.map { j -> (flush[j].left - flush[i].left) / (flush[j].y - flush[i].y) }
            }.median().coerceIn(-0.05f, 0.05f)
            start = flush.map { it.left - slope * it.y }.median()
            flush = rows.filter { abs(it.left - start - slope * it.y) < width * 0.01f }
            if (flush.size < 2) return null
        }
        return { y -> start + slope * y }
    }
}
