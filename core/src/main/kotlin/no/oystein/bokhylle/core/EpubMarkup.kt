package no.oystein.bokhylle.core

/** Teksten i EPUB-en som XHTML, og innholdslisten i de to formatene lesere bruker (nav.xhtml og toc.ncx). */
object EpubMarkup {
    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** Linjeskift inne i teksten (dikt, lister, kolofon) blir <br/>; ellers viser e-boklesere dem som mellomrom. */
    fun lines(s: String) = esc(s.trim()).replace(Regex("[ \\t]*\\r?\\n[ \\t]*"), "<br/>")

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
