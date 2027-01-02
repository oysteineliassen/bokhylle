package no.oystein.bokhylle.core

import kotlin.math.abs

/**
 * Skille mellom to deler av teksten: en stjerne (eller lignende) midt på linjen, med luft over og under. Claude ser det
 * av og til på som pynt og utelater det. Da settes det inn igjen der telefonens tekstgjenkjenning viser at det er et
 * hull mellom to avsnitt.
 */
object SceneBreaks {
    const val MARK = "*"
    private val mark = Regex("""^(?:\s*[*∗＊⁎⁂✱✲✳✻✽❋❖※◆●•·~]){1,7}\s*$""")
    /** Tekst på siden før det er nok linjer til å vite hva vanlig linjeavstand er. */
    private const val MIN_LINES = 6

    fun isBreak(text: String) = mark.matches(text)
    fun isBreak(b: LayoutBlock) = (b.type == BlockType.PARAGRAPH || b.type == BlockType.HEADING) && isBreak(b.text)

    /**
     * Setter inn skiller som mangler. [lines] er telefonens tekstlinjer. [used]: boka har slike skiller på andre sider; da
     * er et stort nok hull nok, ellers må selve tegnet også være lest.
     */
    fun restore(layout: PageLayout, lines: List<OcrLine>, used: Boolean): PageLayout {
        // En stjerne er aldri en overskrift (den ville blitt et eget kapittel i innholdslisten).
        val blocks = layout.blocks.map { if (it.type == BlockType.HEADING && isBreak(it.text)) it.copy(type = BlockType.PARAGRAPH) else it }
        val inserted = missing(blocks, lines, used)
        if (inserted.isEmpty()) return if (blocks == layout.blocks) layout else layout.copy(blocks = blocks)
        return layout.copy(blocks = (0..blocks.size).flatMap { i ->
            listOfNotNull(inserted[i]?.let { LayoutBlock(BlockType.PARAGRAPH, MARK, box = it) }, blocks.getOrNull(i))
        })
    }

    private class Row(val line: OcrLine, val y: Float) {
        val text = norm(line.text)
    }

    /** Blokkene det mangler et skille foran (antall blokker: etter den siste), og hvor det står på siden. */
    private fun missing(blocks: List<LayoutBlock>, lines: List<OcrLine>, used: Boolean): Map<Int, Box> {
        val (symbols, texts) = lines.filter { it.text.isNotBlank() }.partition { it.text.trim().length <= 3 && it.text.none(Char::isLetterOrDigit) }
        if (texts.size < MIN_LINES) return emptyMap()
        val widest = texts.maxOf { it.width }
        val left = texts.filter { it.width > widest * 0.6f }.map { it.left }.median()
        // Linjene som begynner ved venstremargen. På en bok som buer seg er linjene skrå, så høyden måles på det første ordet.
        val rows = texts.filter { abs(it.left - left) < widest * 0.12f }.map { l ->
            val first = l.elements.firstOrNull { e -> e.text.count(Char::isLetterOrDigit) >= 2 }
            Row(l, first?.let { (it.top + it.bottom) / 2 } ?: l.centerY)
        }.sortedBy { it.y }
        if (rows.size < MIN_LINES) return emptyMap()
        val pitch = rows.zipWithNext { a, b -> b.y - a.y }.median()
        if (pitch <= 0f) return emptyMap()

        fun centered(l: OcrLine) = abs((l.left + l.right) / 2 - (left + widest / 2)) < widest * 0.15f

        val out = mutableMapOf<Int, Box>()
        // Øverst eller nederst på siden er det ikke noe hull å måle; der må stjernen være lest.
        val stars = symbols.filter { isBreak(it.text) && centered(it) }
        if (stars.isNotEmpty() && blocks.none(::isBreak)) {
            val first = blocks.firstOrNull()?.takeIf { it.type == BlockType.PARAGRAPH }?.let { b -> rows.firstOrNull { startsWith(b.text, it.text) } }
            stars.firstOrNull { first != null && first.y - it.centerY in pitch * 0.6f..pitch * 4f && rows.none { r -> r.y < first.y && r.y > it.centerY } }
                ?.let { out[0] = Box(it.left, it.top, it.right, it.bottom) }
            val end = blocks.indexOfLast { it.type != BlockType.FOOTNOTE }
            val last = blocks.getOrNull(end)?.takeIf { it.type == BlockType.PARAGRAPH }?.let { b -> rows.lastOrNull { endsWith(b.text, it.text) } }
            stars.firstOrNull { last != null && it.centerY - last.y in pitch * 0.6f..pitch * 4f && rows.none { r -> r.y > last.y && r.y < it.centerY } }
                ?.let { out[end + 1] = Box(it.left, it.top, it.right, it.bottom) }
        }
        for (i in 1 until blocks.size) {
            val above = blocks[i - 1]
            val below = blocks[i]
            if (above.type != BlockType.PARAGRAPH || below.type != BlockType.PARAGRAPH || isBreak(above) || isBreak(below)) continue
            for (k in 1 until rows.size) {
                val a = rows[k - 1]
                val b = rows[k]
                val gap = (b.y - a.y) / pitch
                if (gap !in 1.6f..5f || !startsWith(below.text, b.text) || !endsWith(above.text, a.text)) continue
                val between = lines.filter { it !== a.line && it !== b.line && it.centerY > a.y + pitch * 0.5f && it.centerY < b.y - pitch * 0.5f && it.width < widest * 0.5f }
                val symbol = between.firstOrNull { l -> l in symbols && centered(l) }
                // Står det noe annet der (et tall, en overskrift), er det ikke et skille.
                if (between.any { it.text.any(Char::isLetterOrDigit) }) continue
                if (symbol == null && (!used || gap < 2.3f)) continue
                val middle = (a.y + b.y) / 2
                out[i] = symbol?.let { Box(it.left, it.top, it.right, it.bottom) }
                    ?: Box(left + widest * 0.48f, middle - pitch * 0.3f, left + widest * 0.52f, middle + pitch * 0.3f)
                break
            }
        }
        return out
    }

    internal fun norm(s: String) = s.replace(PageLayout.FOOTNOTE_REF, "").lowercase().filter { it.isLetterOrDigit() }

    /** Begynner avsnittet med linjen? Noen feilleste bokstaver godtas. */
    private fun startsWith(paragraph: String, line: String) = startScore(paragraph, line) >= 0.7

    /** Hvor likt avsnittet begynner linjen (0–1). Korte avsnitt og linjer må være like i hele sin lengde. */
    internal fun startScore(paragraph: String, line: String): Double {
        val p = norm(paragraph)
        if (p.length >= 14 && line.length >= 14) return TextCleaner.similarity(p.take(14), line.take(14))
        if (p.isEmpty()) return 0.0
        return if (p == line) 1.0 else if (minOf(p.length, line.length) < 6) 0.0 else TextCleaner.similarity(p, line).let { if (it >= 0.8) it else 0.0 }
    }

    /**
     * Er linjen den siste i avsnittet? Bare begynnelsen av linjen sammenlignes: på en bok som buer seg kan slutten av en
     * kort linje være blandet med nabolinjen.
     */
    internal fun endsWith(paragraph: String, line: String): Boolean {
        val tail = norm(paragraph).takeLast(75)
        val head = line.take(12)
        if (head.isEmpty()) return false
        if (head.length < 6) return tail.endsWith(line)
        return (0..tail.length - head.length).any { TextCleaner.similarity(tail.substring(it, it + head.length), head) >= 0.7 }
    }
}
