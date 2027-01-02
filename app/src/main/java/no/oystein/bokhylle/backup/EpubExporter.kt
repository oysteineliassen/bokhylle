package no.oystein.bokhylle.backup

import android.graphics.Bitmap
import no.oystein.bokhylle.data.synlig
import no.oystein.bokhylle.BokhylleApp
import no.oystein.bokhylle.core.BlockType
import no.oystein.bokhylle.core.BookOutline
import no.oystein.bokhylle.core.CoverTrim
import no.oystein.bokhylle.core.EpubMarkup
import no.oystein.bokhylle.core.EpubNotes
import no.oystein.bokhylle.core.LayoutBlock
import no.oystein.bokhylle.core.LayoutMarkup
import no.oystein.bokhylle.core.PageLayout
import no.oystein.bokhylle.core.SceneBreaks
import no.oystein.bokhylle.core.SourceLinks
import no.oystein.bokhylle.core.Sources
import no.oystein.bokhylle.data.Page
import no.oystein.bokhylle.image.ImageOps
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * EPUB 3 for andre lesere: overskrifter, avsnitt (også de som fortsetter over sideskift), faktabokser,
 * figurer (som JPEG, som alle lesere støtter) med bildetekst, og fotnoter som popup-noter.
 * Ny fil ved hver overskrift; innholdslisten har kapitlene under «DEL n», uten bokas egne innholdssider (se BookOutline).
 */
object EpubExporter {
    /** [listed]: er med i innholdslisten (bokas egne innholdssider er ikke det). */
    private class Chapter(val file: String, var title: String, val listed: Boolean = true, val body: StringBuilder = StringBuilder())

    suspend fun export(app: BokhylleApp, bookId: Long, out: OutputStream, onProgress: (Int, Int) -> Unit = { _, _ -> }) {
        val grayFigures = grayFigures(app)
        val book = app.db.books().get(bookId) ?: throw BackupFormatException("Fant ikke boka")
        val pages = app.db.pages().forBook(bookId).filter { it.synlig }
        val chapters = mutableListOf<Chapter>()
        fun begin(title: String, listed: Boolean = true) { chapters += Chapter("kapittel-${chapters.size + 1}.xhtml", title, listed) }
        begin(book.tittel)
        val images = mutableListOf<Pair<String, ByteArray>>()
        var openParagraph: StringBuilder? = null // avsnitt som fortsetter på neste side
        var wrapOpen: (String) -> String = { it } // innrykket til avsnittet som er åpent

        fun closeParagraph() {
            openParagraph?.let { chapters.last().body.append(wrapOpen(it.toString())) }
            openParagraph = null
        }

        val layouts = pages.map { page ->
            val base = PageLayout.decode(page.layoutJson) ?: PageLayout(
                page.ocrTekst.split(Regex("\\n\\s*\\n")).filter { it.isNotBlank() }.map { LayoutBlock(BlockType.PARAGRAPH, it.replace('\n', ' ')) },
            )
            page.redigertTekst?.let { LayoutMarkup.parse(it, base, keepLines = true) } ?: base
        }.let(Sources::normalize)
        val headings = BookOutline.entries(layouts).associateBy { it.page to it.block }
        val tocPages = BookOutline.tocPages(layouts)
        val sources = SourceLinks(layouts, tocPages)
        val sourceFiles = mutableMapOf<String, String>() // oppføring i kildelisten → filen den står i
        val sourceRefs = mutableMapOf<String, String>() // oppføring → det første tallet i teksten som viser til den

        layouts.forEachIndexed { pi, layout ->
            // Bokas egen innholdsfortegnelse står for seg, så den ikke havner bakerst i forordet.
            if (pi in tocPages && pi - 1 !in tocPages) {
                closeParagraph()
                if (chapters.last().body.isEmpty()) chapters.removeAt(chapters.lastIndex)
                begin("Innhold", listed = false)
            }
            val notes = layout.blocks.filter { it.type == BlockType.FOOTNOTE }
            val links = EpubNotes(pi, notes.map { it.number })
            var block = 0 // blokken som skrives nå
            fun inline(text: String, file: String = chapters.last().file) = links.link(EpubMarkup.lines(text), file) { number ->
                sources.find(pi, block, number)?.let { entry ->
                    val id = "q${entry.id}".takeIf { entry.id !in sourceRefs }
                    if (id != null) sourceRefs[entry.id] = "$file#$id"
                    SourceLinks.reference(entry, number, id)
                }
            }
            /** Avsnittet, med oppføringene i kildelisten som mål for lenkene. */
            fun paragraph(text: String): String {
                val lines = text.trim().lines()
                if (lines.indices.none { sources.entryAt(pi, block, it) != null }) return inline(text)
                return lines.mapIndexed { i, line ->
                    val entry = sources.entryAt(pi, block, i) ?: return@mapIndexed inline(line)
                    val file = chapters.last().file
                    sourceFiles[entry.id] = file
                    SourceLinks.target(entry, inline(line), sourceRefs[entry.id]?.removePrefix("$file#")?.let { if ('#' in it) it else "#$it" })
                }.joinToString("<br/>")
            }
            val body = layout.blocks.filter { it.type != BlockType.FOOTNOTE }
            val blockIndex = layout.blocks.indices.filter { layout.blocks[it].type != BlockType.FOOTNOTE }
            body.forEachIndexed { bi, b ->
                val continuing = bi == 0 && layout.continuesFromPrevious && b.type == BlockType.PARAGRAPH && openParagraph != null && !SceneBreaks.isBreak(b)
                if (!continuing) closeParagraph()
                block = blockIndex[bi]
                when (b.type) {
                    BlockType.HEADING -> {
                        val heading = headings[pi to block]
                        if (heading != null) {
                            if (chapters.last().body.isNotEmpty()) begin(heading.title)
                            // Boka begynner rett på «DEL 1»: den må hete det, ellers får kapitlene ingen del å ligge under.
                            else if (BookOutline.isPart(heading.title)) chapters.last().title = heading.title
                        }
                        chapters.last().body.append("<h2>").append(inline(b.text)).append("</h2>\n")
                    }
                    BlockType.PARAGRAPH -> if (SceneBreaks.isBreak(b)) {
                        chapters.last().body.append("<p class=\"skille\">").append(EpubMarkup.lines(b.text)).append("</p>\n")
                    } else {
                        // «22. juli:» i egen kolonne, like bred for alle punktene i listen (men ikke i kildelisten, der nummeret er en lenke).
                        val label = b.text.take(b.label).takeIf { it.isNotEmpty() && sources.entryAt(pi, block, 0) == null }?.let { inline(it) }
                        val text = if (label != null) inline(b.text.drop(b.label)) else paragraph(b.text)
                        val column = if (label != null) EpubMarkup.column(listAround(body, bi).map { it.text.take(it.label) }) else 0.0
                        val wrap = { html: String -> EpubMarkup.paragraph(html, b.indent, b.space, label, column) }
                        if (continuing) openParagraph!!.append(if (openParagraph!!.endsWith("-")) "" else " ").append(text)
                        else if (bi == body.lastIndex && layout.continuesToNext) { openParagraph = StringBuilder(text); wrapOpen = wrap }
                        else chapters.last().body.append(wrap(text))
                    }
                    BlockType.BOX -> {
                        val c = chapters.last().body
                        c.append("<aside class=\"boks\">")
                        b.title?.let { c.append("<h3>").append(inline(it)).append("</h3>") }
                        b.text.split(Regex("\\n\\s*\\n")).filter { it.isNotBlank() }.forEach { c.append("<p>").append(inline(it)).append("</p>") }
                        c.append("</aside>\n")
                    }
                    BlockType.FIGURE -> {
                        val jpeg = b.image?.let { jpegOf(it, gray = grayFigures) }
                        val c = chapters.last().body
                        if (jpeg != null) {
                            val name = "bilder/figur-${images.size + 1}.jpg"
                            images += name to jpeg
                            val caption = body.getOrNull(bi + 1)?.takeIf { it.type == BlockType.CAPTION }?.text
                            c.append("<figure><img src=\"").append(name).append("\" alt=\"").append(esc(b.description ?: "Figur")).append("\"/>")
                            // Som i leseren: uten bildetekst fra boka vises beskrivelsen under figuren.
                            if (caption != null) c.append("<figcaption>").append(inline(caption)).append("</figcaption>")
                            else if (!b.description.isNullOrBlank()) c.append("<figcaption class=\"beskrivelse\">").append(EpubMarkup.lines(b.description!!)).append("</figcaption>")
                            c.append("</figure>\n")
                        } else if (b.description != null) {
                            c.append("<p class=\"figur\">[").append(esc(b.description!!)).append("]</p>\n")
                        }
                    }
                    BlockType.CAPTION -> {
                        val prev = body.getOrNull(bi - 1)
                        if (prev?.type != BlockType.FIGURE || prev.image == null) chapters.last().body.append("<p class=\"bildetekst\">").append(inline(b.text)).append("</p>\n")
                    }
                    BlockType.FOOTNOTE -> Unit
                }
            }
            notes.forEachIndexed { i, n ->
                // Ekte EPUB-fotnote: vises som popup på Kindle og andre lesere, med lenke tilbake. Den legges i kapittelet
                // tallet står i, også når et nytt kapittel har begynt lenger nede på siden.
                val file = links.fileOf(i, otherwise = chapters.last().file)
                if (file == chapters.last().file) closeParagraph()
                val number = esc(n.number ?: "")
                chapters.first { it.file == file }.body.append("<aside epub:type=\"footnote\" id=\"${links.id(i)}\" class=\"fotnote\"><p>")
                    .append(links.backLink(i)?.let { "<a href=\"#$it\">$number</a>" } ?: number)
                    .append(" ").append(inline(n.text, file)).append("</p></aside>\n")
            }
            onProgress(pi + 1, pages.size)
        }
        closeParagraph()
        val nonEmpty = chapters.filter { it.body.isNotEmpty() }.ifEmpty { listOf(Chapter("kapittel-1.xhtml", book.tittel, body = StringBuilder("<p></p>"))) }
        // Omslag: valgt forside, ellers første side (hvis sidebildet finnes).
        val coverPage = pages.firstOrNull { it.id == book.coverPageId } ?: pages.firstOrNull()
        val cover = (book.omslagBilde ?: coverPage?.bildeSti)?.takeIf { java.io.File(it).exists() }?.let { jpegOf(it, trim = true) }
        val outline = BookOutline.tree(nonEmpty.filter { it.listed }.map { it.title to it.file })
            .ifEmpty { listOf(BookOutline.Node(book.tittel, nonEmpty.first().file)) }

        val zip = ZipOutputStream(out.buffered())
        // «mimetype» må være første fil og ukomprimert.
        val mime = "application/epub+zip".toByteArray()
        zip.putNextEntry(ZipEntry("mimetype").apply {
            method = ZipEntry.STORED; size = mime.size.toLong(); compressedSize = mime.size.toLong()
            crc = CRC32().apply { update(mime) }.value
        })
        zip.write(mime); zip.closeEntry()
        fun add(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
        add("META-INF/container.xml", """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""")
        add("OEBPS/stil.css", CSS)
        if (cover != null) {
            zip.putNextEntry(ZipEntry("OEBPS/bilder/omslag.jpg")); zip.write(cover); zip.closeEntry()
            add("OEBPS/omslag.xhtml", """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="nb" xml:lang="nb">
<head><title>${esc(book.tittel)}</title><link rel="stylesheet" type="text/css" href="stil.css"/></head>
<body class="omslag"><section epub:type="cover"><img src="bilder/omslag.jpg" alt="${esc(book.tittel)}"/></section></body>
</html>""")
        }
        nonEmpty.forEach { c ->
            add("OEBPS/${c.file}", """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="nb" xml:lang="nb">
<head><title>${esc(c.title)}</title><link rel="stylesheet" type="text/css" href="stil.css"/></head>
<body>
${SourceLinks.resolve(c.body.toString(), c.file, sourceFiles)}</body>
</html>""")
        }
        add("OEBPS/nav.xhtml", """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="nb" xml:lang="nb">
<head><title>Innhold</title></head>
<body><nav epub:type="toc" id="toc"><h1>Innhold</h1>
${EpubMarkup.navList(outline)}
</nav></body>
</html>""")
        add("OEBPS/toc.ncx", """<?xml version="1.0" encoding="UTF-8"?>
<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1" xml:lang="nb">
<head><meta name="dtb:uid" content="urn:uuid:${book.uuid}"/></head>
<docTitle><text>${esc(book.tittel)}</text></docTitle>
<navMap>
${EpubMarkup.ncxPoints(outline)}
</navMap>
</ncx>""")
        val modified = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
        add("OEBPS/content.opf", """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bokid" xml:lang="nb">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="bokid">urn:uuid:${book.uuid}</dc:identifier>
    <dc:title>${esc(book.tittel)}</dc:title>
    ${if (book.forfatter.isNotBlank()) "<dc:creator>${esc(book.forfatter)}</dc:creator>" else ""}
    <dc:language>nb</dc:language>
    <meta property="dcterms:modified">$modified</meta>
    ${if (cover != null) "<meta name=\"cover\" content=\"omslag-bilde\"/>" else ""}
  </metadata>
  <manifest>
    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
    <item id="stil" href="stil.css" media-type="text/css"/>
    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
${if (cover != null) "    <item id=\"omslag-bilde\" href=\"bilder/omslag.jpg\" media-type=\"image/jpeg\" properties=\"cover-image\"/>\n    <item id=\"omslag\" href=\"omslag.xhtml\" media-type=\"application/xhtml+xml\"/>" else ""}
${nonEmpty.indices.joinToString("\n") { "    <item id=\"k${it + 1}\" href=\"${nonEmpty[it].file}\" media-type=\"application/xhtml+xml\"/>" }}
${images.indices.joinToString("\n") { "    <item id=\"b${it + 1}\" href=\"${images[it].first}\" media-type=\"image/jpeg\"/>" }}
  </manifest>
  <spine toc="ncx">
${if (cover != null) "    <itemref idref=\"omslag\" linear=\"yes\"/>" else ""}
${nonEmpty.indices.joinToString("\n") { "    <itemref idref=\"k${it + 1}\"/>" }}
  </spine>
</package>""")
        images.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry("OEBPS/$name")); zip.write(bytes); zip.closeEntry() }
        zip.finish()
        zip.flush()
    }

    /** Valget «figurer i gråtoner» (for Kindle uten farger), delt av eksportdialogen og «Send til Kindle». */
    fun grayFigures(context: android.content.Context) =
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getBoolean(KEY_GRAY, true)

    fun setGrayFigures(context: android.content.Context, gray: Boolean) =
        context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().putBoolean(KEY_GRAY, gray).apply()

    private const val PREFS = "eksport"
    private const val KEY_GRAY = "gratoner"

    /**
     * JPEG på maks [MAX_IMAGE] px og 80 % kvalitet, så fila holder seg liten (Kindle har grenser for størrelse).
     * [gray]: gråtoneversjon laget for lesebrett uten farger (se FigureCleanup.einkGray). [trim]: uten hvite marger.
     */
    private fun jpegOf(path: String, gray: Boolean = false, trim: Boolean = false): ByteArray? {
        val bmp = ImageOps.decode(path)?.let { if (trim) withoutMargins(it) else it } ?: return null
        val scale = MAX_IMAGE.toFloat() / maxOf(bmp.width, bmp.height)
        var small = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
        if (gray) {
            val px = IntArray(small.width * small.height)
            small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
            val g = no.oystein.bokhylle.core.FigureCleanup.einkGray(px)
            for (i in px.indices) px[i] = (0xFF shl 24) or (g[i] * 0x010101)
            val grayBitmap = Bitmap.createBitmap(px, small.width, small.height, Bitmap.Config.ARGB_8888)
            if (small != bmp) small.recycle()
            small = grayBitmap
        }
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 80, out)
        if (small != bmp) small.recycle()
        bmp.recycle()
        return out.toByteArray()
    }

    private fun withoutMargins(bmp: Bitmap): Bitmap {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        val (l, t, r, b) = CoverTrim.bounds(px, bmp.width, bmp.height)
        if (r - l == bmp.width && b - t == bmp.height) return bmp
        return Bitmap.createBitmap(bmp, l, t, r - l, b - t).also { bmp.recycle() }
    }

    private const val MAX_IMAGE = 1200

    private fun esc(s: String) = EpubMarkup.esc(s)

    /** Punktene med egen kolonne som står rett etter hverandre rundt blokk [i]. */
    private fun listAround(blocks: List<LayoutBlock>, i: Int): List<LayoutBlock> {
        val from = (i downTo 0).takeWhile { blocks[it].label > 0 }.last()
        return blocks.drop(from).takeWhile { it.label > 0 }
    }

    // Enkel CSS som Kindle forstår: marger, kantlinjer og bakgrunnsfarge, ingen avansert layout.
    private const val CSS = """body { margin: 0 2%; }
h2 { margin: 1.5em 0 0.8em 0; }
p { margin: 0.5em 0 0 0; text-indent: 0; }
${EpubMarkup.INDENT_CSS}p.skille { margin: 1em 0; text-align: center; }
aside.boks { margin: 1em 0; padding: 0.6em 0.8em; border: 2px solid #555555; background-color: #e8f0ea; }
aside.boks h3 { margin: 0 0 0.4em 0; }
figure { margin: 1em 0; text-align: center; }
img { max-width: 100%; }
figcaption, p.bildetekst { font-style: italic; font-size: 0.9em; margin-top: 0.3em; }
figcaption.beskrivelse { font-size: 0.8em; }
aside.fotnote { font-size: 0.85em; margin: 0.4em 0; }
body.omslag { margin: 0; text-align: center; }
body.omslag img { max-height: 100%; }
"""
}
