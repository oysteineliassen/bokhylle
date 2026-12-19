package no.oystein.bokhylle.core

/**
 * Samme bokside lagt inn to ganger (to bilder av samme side): samme sidetall og nesten lik tekst, eller begge uten
 * sidetall og så godt som lik tekst (en side med og en uten sidetall regnes ikke som samme side). Den beste beholdes (analysert av Claude, ellers sikrest tekstgjenkjenning, ellers den
 * først lagt inn); de andre skjules. Sider brukeren har godkjent, skjules ikke.
 */
object Duplicates {
    data class Input(
        val id: Long,
        val number: String?,
        val text: String,
        val claude: Boolean,
        val confidence: Float,
        val accepted: Boolean,
    )

    /** For lite tekst til å sammenligne (blanke sider, bildesider). */
    private const val MIN_TEXT = 100
    private const val SAME_NUMBER = 0.5
    private const val NO_NUMBER = 0.8

    private fun grams(text: String): Set<String> {
        val t = text.lowercase().filter { it.isLetterOrDigit() }.take(3000)
        return (0..t.length - 3).map { t.substring(it, it + 3) }.toSet()
    }

    private fun similarity(a: Set<String>, b: Set<String>): Double =
        if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / (a union b).size

    /** Sidene som skal skjules: id → id-en til siden som beholdes. */
    fun hidden(pages: List<Input>): Map<Long, Long> {
        val candidates = pages.filter { it.text.length >= MIN_TEXT }
        val g = candidates.associate { it.id to grams(it.text) }
        // Grupper sider som er like (union-find).
        val parent = candidates.associate { it.id to it.id }.toMutableMap()
        fun root(id: Long): Long = parent.getValue(id).let { if (it == id) id else root(it).also { r -> parent[id] = r } }
        for (i in candidates.indices) for (j in i + 1 until candidates.size) {
            val a = candidates[i]
            val b = candidates[j]
            val limit = when {
                a.number == null && b.number == null -> NO_NUMBER
                a.number == b.number -> SAME_NUMBER
                else -> continue
            }
            if (similarity(g.getValue(a.id), g.getValue(b.id)) >= limit) parent[root(a.id)] = root(b.id)
        }
        val out = mutableMapOf<Long, Long>()
        for (group in candidates.groupBy { root(it.id) }.values.filter { it.size > 1 }) {
            val keep = group.sortedWith(compareByDescending<Input> { it.claude }.thenByDescending { it.confidence }.thenBy { it.id }).first()
            group.filter { it !== keep && !it.accepted }.forEach { out[it.id] = keep.id }
        }
        return out
    }
}
