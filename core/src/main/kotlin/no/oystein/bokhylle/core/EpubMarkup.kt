package no.oystein.bokhylle.core

/** Teksten i EPUB-en som XHTML, og innholdslisten i de to formatene lesere bruker (nav.xhtml og toc.ncx). */
object EpubMarkup {
    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** Linjeskift inne i teksten (dikt, lister, kolofon) blir <br/>; ellers viser e-boklesere dem som mellomrom. */
    fun lines(s: String) = esc(s.trim()).replace(Regex("[ \\t]*\\r?\\n[ \\t]*"), "<br/>")

    /** Omtrentlig bredde i em, så teksten etter «22. juli:» kan stå i egen kolonne uten å kjenne skriften. */
    private fun em(text: String) = text.sumOf { c ->
        when {
            c in "iljtfr.,:;!|()[]'’- " -> 0.28
            c in "mwMW—" -> 0.85
            c.isUpperCase() -> 0.7
            else -> 0.53
        }
    }

    private fun n(v: Double) = "%.1f".format(java.util.Locale.ROOT, v)

    /** Bredden på kolonnen foran teksten i punktene [labels], som hører sammen i en liste. */
    fun column(labels: List<String>) = labels.maxOfOrNull { em(it) + 0.3 } ?: 0.0

    /**
     * Avsnittet [html] med innrykket fra boka. [column] er bredden på kolonnen med [label] («22. juli:», ferdig XHTML)
     * når avsnittet er et punkt med egen kolonne foran teksten.
     */
    fun paragraph(html: String, indent: Indent?, space: Boolean = false, label: String? = null, column: Double = 0.0): String {
        val classes = listOfNotNull(
            when (indent) { null -> null; Indent.FIRST -> "inn"; Indent.BLOCK -> "blokk"; Indent.HANGING -> "heng"; Indent.HANGING_INSET -> "heng inne" },
            "luft".takeIf { space },
        )
        val start = if (classes.isEmpty()) "<p" else "<p class=\"${classes.joinToString(" ")}\""
        if (label == null || indent?.hanging != true) return "$start>$html</p>\n"
        val inset = if (indent == Indent.HANGING_INSET) INSET else 0.0
        return "$start style=\"margin-left: ${n(inset + column)}em; text-indent: -${n(column)}em\"><span class=\"kolonne\" style=\"min-width: ${n(column)}em\">$label </span>$html</p>\n"
    }

    private const val INSET = 1.2

    /** Innrykkene i [paragraph]. */
    const val INDENT_CSS = """p.inn, p.heng, p.blokk { margin-top: 0; }
p.inn { text-indent: 1.2em; }
p.heng { margin-left: 1.5em; text-indent: -1.5em; }
p.inne { margin-left: 2.7em; }
p.blokk { margin-left: 1.5em; }
p.luft { margin-top: 1.2em; }
span.kolonne { display: inline-block; text-indent: 0; }
"""

    /** Listen i nav.xhtml; målet er filnavnet. */
    fun navList(nodes: List<BookOutline.Node<String>>): String = nodes.joinToString("\n", "<ol>\n", "\n</ol>") { n ->
        "<li><a href=\"${n.target}\">${esc(n.title)}</a>" + (if (n.children.isEmpty()) "" else "\n" + navList(n.children)) + "</li>"
    }

    /** Punktene i toc.ncx, nummerert i leserekkefølge. */
    fun ncxPoints(nodes: List<BookOutline.Node<String>>): String {
        var order = 0
        fun points(list: List<BookOutline.Node<String>>): String = list.joinToString("\n") { n ->
            order++
            "<navPoint id=\"p$order\" playOrder=\"$order\"><navLabel><text>${esc(n.title)}</text></navLabel><content src=\"${n.target}\"/>" +
                (if (n.children.isEmpty()) "" else "\n" + points(n.children) + "\n") + "</navPoint>"
        }
        return points(nodes)
    }
}
