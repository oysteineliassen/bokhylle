package no.oystein.bokhylle.core

import kotlin.math.hypot

/**
 * Bildebøker (Barnebokhylla): hele oppslaget lagres som ett bilde, og sidene er halvdeler av det. Da går ingenting
 * tapt når bildet strekker seg over begge sidene, og delingen kan endres når som helst.
 */
object PictureBook {
    /** Utsnittet av fotoet, og hvor ryggen er (0–1 av bredden). [split] er null for én enkelt side. */
    data class Crop(val quad: Quad, val split: Float?)

    enum class Half { WHOLE, LEFT, RIGHT }

    /** Det leseren viser på én skjerm: oppslag nr. [spread], helt eller én side av det. */
    data class View(val spread: Int, val half: Half)

    /** Bredere enn dette i forhold til høyden: bildet er et oppslag, ikke én side. */
    private const val SPREAD_ASPECT = 1.15f

    /**
     * Velger utsnitt ut fra sidene [PageCropDetector] fant. Den leter etter lyst papir, og bommer på mørke eller
     * fargede illustrasjoner (f.eks. bare den hvite siden av oppslaget). Da beholdes heller hele fotoet: litt bord
     * rundt boka er lett å beskjære, men en side som er borte, merkes kanskje ikke.
     * @param cover første bilde i boka: forsiden er én side, også når den er bredere enn høy.
     */
    fun chooseCrop(found: List<Quad>, width: Int, height: Int, cover: Boolean): Crop {
        if (found.size == 2) {
            val (l, r) = found
            val quad = Quad(l.tl, r.tr, r.br, l.bl)
            if (quad.isConvex()) {
                val top = share(l.tl, midpoint(l.tr, r.tl), r.tr, width, height)
                val bottom = share(l.bl, midpoint(l.br, r.bl), r.br, width, height)
                return Crop(quad, ((top + bottom) / 2).coerceIn(MIN_SPLIT, MAX_SPLIT))
            }
        }
        val single = found.singleOrNull()?.takeIf { it.area() >= if (width > height) 0.6f else 0.45f }
        val quad = single ?: Quad.FULL
        return Crop(quad, guessSplit(quad, width, height, cover))
    }

    /** Ryggen midt på når formen på bildet tilsier at det er et oppslag, ellers null. */
    fun guessSplit(quad: Quad, width: Int, height: Int, cover: Boolean): Float? =
        if (!cover && aspect(quad, width, height) > SPREAD_ASPECT) 0.5f else null

    const val MIN_SPLIT = 0.35f
    const val MAX_SPLIT = 0.65f

    /** Bredde/høyde for utsnittet etter oppretting. */
    fun aspect(q: Quad, width: Int, height: Int): Float {
        fun d(a: Point, b: Point) = hypot((a.x - b.x) * width, (a.y - b.y) * height)
        val h = d(q.tl, q.bl) + d(q.tr, q.br)
        return if (h <= 0f) 1f else (d(q.tl, q.tr) + d(q.bl, q.br)) / h
    }

    private fun midpoint(a: Point, b: Point) = Point((a.x + b.x) / 2, (a.y + b.y) / 2)

    private fun share(a: Point, m: Point, b: Point, w: Int, h: Int): Float {
        val left = hypot((m.x - a.x) * w, (m.y - a.y) * h)
        val right = hypot((b.x - m.x) * w, (b.y - m.y) * h)
        return if (left + right <= 0f) 0.5f else left / (left + right)
    }

    /** Teksten på venstre og høyre side. Uten [split] står alt i den første. */
    fun texts(lines: List<OcrLine>, split: Float?): Pair<String, String> {
        if (split == null) return cleanText(lines) to ""
        val (left, right) = lines.partition { (it.left + it.right) / 2 < split }
        return cleanText(left) to cleanText(right)
    }

    private val number = Regex("""^[-–\s]*\d{1,3}[-–\s]*$""")

    /**
     * Teksten til høytlesing: uten sidetall og løse tegn fra illustrasjonene. Linjene i et avsnitt slås sammen, for
     * skjermen bryter dem på nytt i stor skrift. Vers (linjer som begynner med stor bokstav) beholder linjene.
     */
    fun cleanText(lines: List<OcrLine>): String = lines
        .filterNot { l -> number.matches(l.text) && (l.centerY < 0.12f || l.centerY > 0.85f) }
        .filter { l ->
            val letters = l.text.count(Char::isLetter)
            letters > 0 && !(letters < 4 && l.confidence in 0.001f..0.4f)
        }
        .groupBy { it.block }.values
        .sortedWith(compareBy({ b -> b.minOf { it.top } }, { b -> b.minOf { it.left } }))
        .joinToString("\n\n") { block -> joinBlock(block.sortedBy { it.top }.map { it.text.trim() }) }

    private fun joinBlock(lines: List<String>): String {
        val rest = lines.drop(1)
        val capital = rest.count { l -> l.firstOrNull(Char::isLetter)?.isUpperCase() == true }
        if (rest.isNotEmpty() && capital >= rest.size * 0.75f) return lines.joinToString("\n")
        return lines.reduce(TextCleaner::joinLines)
    }

    /** Hvordan et oppslag er delt: [split] som i [Crop], og [together] når bildet skal vises samlet. */
    data class Layout(val split: Float?, val together: Boolean)

    /** Skjermene i boka. Liggende vises hele oppslag; stående én side om gangen, unntatt når bildet hører sammen. */
    fun views(spreads: List<Layout>, landscape: Boolean): List<View> = spreads.flatMapIndexed { i, s ->
        if (landscape || s.split == null || s.together) listOf(View(i, Half.WHOLE))
        else listOf(View(i, Half.LEFT), View(i, Half.RIGHT))
    }

    /** Samme sted i boka etter at telefonen er snudd (eller delingen er endret). */
    fun indexOf(views: List<View>, at: View): Int {
        val exact = views.indexOf(at)
        if (exact >= 0) return exact
        return views.indexOfFirst { it.spread >= at.spread }.let { if (it < 0) (views.size - 1).coerceAtLeast(0) else it }
    }
}
