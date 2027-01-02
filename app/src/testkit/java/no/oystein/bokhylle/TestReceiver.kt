package no.oystein.bokhylle

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import no.oystein.bokhylle.core.BlockType
import no.oystein.bokhylle.core.Json
import no.oystein.bokhylle.core.LayoutBlock
import no.oystein.bokhylle.core.PageLayout
import no.oystein.bokhylle.core.arr
import no.oystein.bokhylle.core.obj
import no.oystein.bokhylle.data.Page
import no.oystein.bokhylle.image.ImageOps
import java.io.File
import java.io.FileOutputStream

/**
 * Brukes av røyktesten (bokhylle/test/smoke.mjs):
 * TEST_IMPORT lager en testbok av syntetiske, skjevt «fotograferte» boksider og importerer dem i tilfeldig rekkefølge,
 * TEST_REPORT skriver bokas tilstand til loggen som JSON.
 */
class TestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.app
        app.appScope.launch {
            try {
                when (intent.action) {
                    "no.oystein.bokhylle.TEST_IMPORT" -> testImport(app)
                    "no.oystein.bokhylle.TEST_REPORT" -> report(app, intent.getStringExtra("title") ?: TITLE)
                    "no.oystein.bokhylle.TEST_CLAUDE" -> testClaude(app, intent.getStringExtra("mode") ?: "batch")
                    "no.oystein.bokhylle.TEST_BACKUP" -> testBackup(app)
                    "no.oystein.bokhylle.TEST_DRAW" -> testDraw(app)
                    "no.oystein.bokhylle.TEST_FIGURES" -> testFigureExchange(app)
                    "no.oystein.bokhylle.TEST_PAGES" -> testPageExchange(app)
                    "no.oystein.bokhylle.TEST_RATE" -> {
                        val r = no.oystein.bokhylle.claude.ExchangeRates.refresh(app)
                        Log.d(TAG, "test: kurs ${r?.nokPerUnit} dato ${r?.date} format=${no.oystein.bokhylle.claude.formatUsd(0.05)}")
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "test feilet", e)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun testImport(app: BokhylleApp) {
        val dir = File(app.cacheDir, "testsider").apply { deleteRecursively(); mkdirs() }
        // Side 5 mangler med vilje. Rekkefølgen er stokket, og side 2 er med to ganger (samme fil).
        val numbers = listOf(3, 1, 2, 4, 7, 6, 8)
        val files = numbers.map { n ->
            // Side 7 er fotografert liggende (uten EXIF-retning, som når telefonen ligger flatt): appen må snu den selv.
            val bitmap = if (n == 7) ImageOps.rotate(drawPage(n), 90) else drawPage(n)
            File(dir, "side-$n.jpg").also { f -> FileOutputStream(f).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
        }
        // Et oppslag med side 9 og 10 i samme bilde, også liggende (motsatt vei), så ryggen går på tvers av bildet.
        val spread = File(dir, "oppslag-9-10.jpg").also { f -> FileOutputStream(f).use { ImageOps.rotate(drawSpread(9), 270).compress(Bitmap.CompressFormat.JPEG, 90, it) } }
        val uris = files.map { Uri.fromFile(it) } + Uri.fromFile(files[2]) + Uri.fromFile(spread)
        val bookId = app.repo.createBook(TITLE, "Test Testesen")
        val result = app.importer.import(bookId, uris)
        Log.d(TAG, "test: importert ${result.added} nye, ${result.duplicates} duplikater")
    }

    /** Peker Claude-klienten mot testserveren (adb reverse) og sender testboka. */
    private suspend fun testClaude(app: BokhylleApp, mode: String) {
        app.claude.baseUrl = "http://127.0.0.1:8089"
        app.claude.keys.set("test-nokkel-1234")
        val book = app.db.books().all().firstOrNull { it.tittel == TITLE } ?: return
        val pages = app.db.pages().forBook(book.id)
        when (mode) {
            "single" -> app.claude.runPage(book.id, pages.first().id)
            "poll" -> app.claude.schedulePoll(0, replace = true)
            else -> app.claude.submitBook(book.id, pages.map { it.id })
        }
        Log.d(TAG, "test: claude $mode")
    }

    private fun drawings(pages: List<Page>) = pages.sumOf { p ->
        no.oystein.bokhylle.core.PageLayout.decode(p.layoutJson)?.blocks.orEmpty()
            .count { no.oystein.bokhylle.data.PageImages.isDrawing(it.image) && File(it.image!!).exists() }
    }

    /**
     * «Tegn diagrammene på nytt» for hele testboka (mot testserveren), så tilbake til fotoet for én figur.
     * Resultatet skrives til loggen («test: tegning …»).
     */
    private suspend fun testDraw(app: BokhylleApp) {
        val book = app.db.books().all().first { it.tittel == TITLE }
        val before = no.oystein.bokhylle.claude.DrawWorker.candidates(app, app.db.pages().forBook(book.id))
        no.oystein.bokhylle.claude.DrawWorker.book(app, book.id)
        val wm = androidx.work.WorkManager.getInstance(app)
        val info = wm.getWorkInfosForUniqueWorkFlow(no.oystein.bokhylle.claude.DrawWorker.bookWorkName(book.id))
            .first { list -> list.firstOrNull()?.state?.isFinished == true }.first()
        val pages = app.db.pages().forBook(book.id)
        val drawn = drawings(pages)
        // Bildet tegningen ble til, og fotoet som er tatt vare på.
        val block = pages.flatMap { no.oystein.bokhylle.core.PageLayout.decode(it.layoutJson)?.blocks.orEmpty().map { b -> it to b } }
            .firstOrNull { (_, b) -> no.oystein.bokhylle.data.PageImages.isDrawing(b.image) }
        val size = block?.second?.image?.let { path ->
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(path, o)
            "${o.outWidth}x${o.outHeight}"
        }
        val photoKept = block?.second?.photo?.let { File(it).exists() } == true
        // «Bruk fotoet igjen» legger tegningen til side; «Bruk tegningen igjen» tar den tilbake. Så fotoet igjen.
        block?.let { (p, b) -> app.repo.usePhoto(p.id, b.image!!) }
        val parked = block?.let { (p, b) ->
            no.oystein.bokhylle.core.PageLayout.decode(app.db.pages().get(p.id)?.layoutJson)?.blocks
                ?.firstOrNull { it.image == b.photo }?.drawing == b.image && File(b.image!!).exists()
        } == true
        block?.let { (p, b) -> app.repo.useParkedDrawing(p.id, b.photo!!) }
        val again = drawings(app.db.pages().forBook(book.id))
        block?.let { (p, b) -> app.repo.usePhoto(p.id, b.image!!) }
        val after = drawings(app.db.pages().forBook(book.id))
        Log.d(TAG, "test: tegning kandidater=$before status=${info.state} tegnet=$drawn bilde=$size foto=$photoKept " +
            "tilside=$parked igjen=$again etter=$after")
    }

    /**
     * Sideanalyse via chat: eksporter første sidefil, lag en analysefil slik Claude i en chat ville gjort (her med
     * sidenes egne Claude-svar, så boka ikke endres), og importer den. Resultatet skrives til loggen («test: sidefil …»).
     */
    private suspend fun testPageExchange(app: BokhylleApp) {
        val book = app.db.books().all().first { it.tittel == TITLE }
        val pages = app.db.pages().forBook(book.id)
        val list = no.oystein.bokhylle.backup.PageExchange.candidates(pages, all = true)
        val parts = no.oystein.bokhylle.backup.PageExchange.parts(list)
        val dir = File(app.cacheDir, "sidetest").apply { deleteRecursively(); mkdirs() }
        val file = File(dir, "sider.zip")
        file.outputStream().use { no.oystein.bokhylle.backup.PageExchange.export(app, book.id, parts[0], 1, parts.size, it) }
        var manifest: Map<String, Any?>? = null
        var images = 0
        var readme = false
        var tool = false
        java.util.zip.ZipInputStream(file.inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.name == "sider.json") manifest = no.oystein.bokhylle.core.Json.parse(String(zip.readBytes())).obj()
                if (e.name.startsWith("sider/") && e.name.endsWith(".jpg") && zip.readBytes().size > 1000) images++
                if (e.name == "LES-MEG.md") readme = String(zip.readBytes()).let { it.contains("sider.py pakk") && it.contains("\"blocks\"") }
                if (e.name == "sider.py") tool = String(zip.readBytes()).contains("def pakk")
            }
        }
        val schema = manifest?.get("schema").obj() != null && (manifest?.get("instructions") as? String)?.isNotEmpty() == true
        val byKey = pages.associateBy { no.oystein.bokhylle.backup.PageExchange.keyOf(it) }
        val keys = manifest?.get("pages").arr().mapNotNull { it.obj()?.get("key") as? String }
        val answers = keys.mapNotNull { k -> byKey[k]?.blocksJson?.let { k to it } }
        val resultFile = File(dir, "analyser.zip")
        java.util.zip.ZipOutputStream(resultFile.outputStream()).use { zip ->
            val entries = answers.map { (k, json) -> mapOf("key" to k, "result" to no.oystein.bokhylle.core.Json.parse(json)) } +
                mapOf("key" to "finnes-ikke", "result" to mapOf("blocks" to emptyList<Any>()))
            val json = no.oystein.bokhylle.core.Json.write(mapOf("format" to "bokhylle-analyser", "version" to 1, "book" to manifest?.get("book"), "pages" to entries))
            zip.putNextEntry(java.util.zip.ZipEntry("analyser.json")); zip.write(json.toByteArray()); zip.closeEntry()
        }
        // Innholdet sammenlignes (felter med null skrives ikke ut igjen, men leses likt).
        fun canonical(json: String) = no.oystein.bokhylle.core.Json.write(no.oystein.bokhylle.core.Json.parse(json))
        val before = answers.associate { (k, json) -> byKey.getValue(k).id to canonical(json) }
        // Delt rett til appen (fra chatten): den generelle importen skal kjenne igjen filen og boka.
        val shared = resultFile.inputStream().use { no.oystein.bokhylle.backup.BackupManager.kindOf(it) } == "analyses" &&
            resultFile.inputStream().use { no.oystein.bokhylle.backup.BackupManager.exchangeInfo(it, "analyser.json", "pages") }?.first == book.uuid
        val result = resultFile.inputStream().use { no.oystein.bokhylle.backup.PageExchange.importResults(app, book.id, it) }
        val wrongBook = runCatching {
            val other = app.repo.createBook("Annen bok", "")
            try { resultFile.inputStream().use { no.oystein.bokhylle.backup.PageExchange.importResults(app, other, it) } } finally { app.repo.deleteBook(other) }
        }.isFailure
        val same = before.all { (id, json) -> app.db.pages().get(id)?.blocksJson?.let { canonical(it) } == json }
        Log.d(TAG, "test: sidefil sider=${list.size} deler=${parts.size} bilder=$images oppskrift=${readme && tool && schema} " +
            "medsvar=${answers.size} importert=${result.added} hoppet=${result.skipped} annenbok=$wrongBook uendret=$same delt=$shared")
    }

    /**
     * Figurer via chat: eksporter figurfilen, lag en tegningsfil slik Claude i en chat ville gjort (en SVG per figur),
     * og importer den. Resultatet skrives til loggen («test: figurfil …»).
     */
    private suspend fun testFigureExchange(app: BokhylleApp) {
        val book = app.db.books().all().first { it.tittel == TITLE }
        val dir = File(app.cacheDir, "figurtest").apply { deleteRecursively(); mkdirs() }
        val figFile = File(dir, "bok.${no.oystein.bokhylle.backup.FigureExchange.FIGURES_EXTENSION}")
        val exported = figFile.outputStream().use { no.oystein.bokhylle.backup.FigureExchange.export(app, book.id, it) }
        var manifest: Map<String, Any?>? = null
        var contexts = 0
        var readme = false
        var tool = false
        java.util.zip.ZipInputStream(figFile.inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.name == "figurer.json") manifest = no.oystein.bokhylle.core.Json.parse(String(zip.readBytes())).obj()
                if (e.name.startsWith("kontekst/")) contexts++
                if (e.name == "LES-MEG.md") readme = String(zip.readBytes()).contains("tegninger.py pakk")
                if (e.name == "tegninger.py") tool = String(zip.readBytes()).contains("def pakk")
            }
        }
        val keys = manifest?.get("figures").arr().mapNotNull { it.obj()?.get("key") as? String }
        val drawFile = File(dir, "bok.${no.oystein.bokhylle.backup.FigureExchange.DRAWINGS_EXTENSION}")
        java.util.zip.ZipOutputStream(drawFile.outputStream()).use { zip ->
            val json = no.oystein.bokhylle.core.Json.write(
                mapOf(
                    "format" to "bokhylle-tegninger", "version" to 1, "book" to manifest?.get("book"),
                    "drawings" to keys.map { mapOf("key" to it, "svg" to "tegninger/$it.svg") } + mapOf("key" to "finnes-ikke", "svg" to "tegninger/x.svg"),
                ),
            )
            zip.putNextEntry(java.util.zip.ZipEntry("tegninger.json")); zip.write(json.toByteArray()); zip.closeEntry()
            for (k in keys) {
                zip.putNextEntry(java.util.zip.ZipEntry("tegninger/$k.svg"))
                zip.write("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 200 120\"><rect width=\"200\" height=\"120\" fill=\"#F4C766\"/><circle cx=\"100\" cy=\"60\" r=\"40\" fill=\"#E8A33C\"/></svg>".toByteArray())
                zip.closeEntry()
            }
        }
        val result = drawFile.inputStream().use { no.oystein.bokhylle.backup.FigureExchange.importDrawings(app, book.id, it) }
        val wrongBook = runCatching {
            val other = app.repo.createBook("Annen bok", "")
            try { drawFile.inputStream().use { no.oystein.bokhylle.backup.FigureExchange.importDrawings(app, other, it) } } finally { app.repo.deleteBook(other) }
        }.isFailure
        Log.d(TAG, "test: figurfil eksportert=$exported kontekst=$contexts importert=${result.added} hoppet=${result.skipped} " +
            "annenbok=$wrongBook oppskrift=${readme && tool} tegninger=${drawings(app.db.pages().forBook(book.id))}")
    }

    /**
     * Eksporterer testboka som .bokhylle og importerer den igjen som kopi, lager EPUB, og tar en sikkerhetskopi
     * av biblioteket og forhåndsviser den. Resultatet skrives til loggen («test: backup …»).
     */
    private suspend fun testBackup(app: BokhylleApp) {
        val book = app.db.books().all().first { it.tittel == TITLE }
        val pages = app.db.pages().forBook(book.id)
        val dir = File(app.cacheDir, "testkopi").apply { deleteRecursively(); mkdirs() }
        val bookFile = File(dir, "bok.bokhylle")
        bookFile.outputStream().use { no.oystein.bokhylle.backup.BookPackage.export(app, book.id, it, withImages = false) }
        val info = bookFile.inputStream().use { no.oystein.bokhylle.backup.BookPackage.peek(it) }
        val copyId = bookFile.inputStream().use { no.oystein.bokhylle.backup.BookPackage.import(app, it, newUuid = true) }
        val copy = app.db.pages().forBook(copyId)
        val sameText = copy.map { it.ryddetTekst } == pages.map { it.ryddetTekst }
        val figures = copy.flatMap { no.oystein.bokhylle.data.PageImages.figurePaths(it) }.count { File(it).exists() }
        // Tegnede figurer skal følge med (også etter at kopien er bygget opp på nytt).
        app.processor.rebuild(copyId)
        val drawingsOk = drawings(app.db.pages().forBook(copyId)) == drawings(pages)
        val epub = File(dir, "bok.epub")
        epub.outputStream().use { no.oystein.bokhylle.backup.EpubExporter.export(app, book.id, it) }
        val txt = File(dir, "bok.txt")
        txt.outputStream().use { no.oystein.bokhylle.backup.TxtExporter.export(app, book.id, it) }
        val backupFile = File(dir, "alt.bokhylle-backup")
        backupFile.outputStream().use { app.backup.write(it) }
        val preview = backupFile.inputStream().use { app.backup.preview(it) }
        // Skadet fil skal gi en feilmelding, ikke krasj.
        val broken = File(dir, "skadet.bokhylle").apply { writeBytes(bookFile.readBytes().copyOf(200)) }
        val brokenOk = runCatching { broken.inputStream().use { no.oystein.bokhylle.backup.BookPackage.import(app, it, newUuid = true) } }.isFailure
        val booksAfter = app.db.books().all().size
        Log.d(
            TAG,
            "test: backup uuid=${info.uuid == book.uuid} sider=${copy.size}/${pages.size} tekst=$sameText figurer=$figures " +
                "epub=${epub.length()} txt=${txt.length()} kopi=${preview.books.size} like=${preview.compare.count { it.status.name == "SAME" }} " +
                "skadet=$brokenOk bøker=$booksAfter tegninger=$drawingsOk",
        )
        app.repo.deleteBook(copyId)
        testEpub(app, dir)
        testBreaks(app, dir)
        testIndents(app, dir)
    }

    /** Innrykk fra boka: datoliste i egen kolonne, innrykk på første linje og en blank linje, i EPUB-en og i leseren. */
    private suspend fun testIndents(app: BokhylleApp, dir: File) {
        val bookId = app.repo.createBook("Innrykktest", "")
        // (linje, venstre kant, luft over); ny blokk der linjen begynner med «|».
        val rows = listOf(
            Triple("|Det regnet hele uken, og veien", 0f, 0), Triple("var nesten borte for dem alle.", 0f, 0),
            Triple("|Ingen hadde sett båten siden", 0.04f, 0), Triple("mandag morgen i forrige uke.", 0f, 0),
            Triple("|22. juli: Styrkene rykket fram", 0.04f, 0), Triple("mot byen i øst og i sør.", 0.27f, 0),
            Triple("|25. juli: Ingenting nytt.", 0.04f, 0),
            Triple("|Klokka seks slo han på lampen", 0.04f, 0), Triple("selv om det ennå var lyst ute.", 0f, 0),
            Triple("|Havnesjefen noterte tiden i", 0f, 1), Triple("boka si og gikk inn igjen.", 0f, 0),
            Triple("|Så ringte telefonen endelig", 0.04f, 0), Triple("på kontoret, og alle reiste seg.", 0f, 0),
        )
        var row = 0
        val lines = rows.map { (t, left, air) ->
            row += air
            val y = 0.1f + row++ * 0.03f
            var x = 0.1f + left * 0.8f
            val words = t.removePrefix("|").split(' ').mapIndexed { i, w ->
                if (i == 2 && "juli:" in t) x = 0.1f + 0.27f * 0.8f
                no.oystein.bokhylle.core.OcrElement(w, x, y, x + w.length * 0.02f, y + 0.02f).also { x = it.right + 0.01f }
            }
            no.oystein.bokhylle.core.OcrLine(t.removePrefix("|"), words.first().left, y, words.last().right, y + 0.02f, elements = words)
        }
        val blocks = rows.joinToString(" ") { it.first }.split("|").map { it.trim() }.filter { it.isNotEmpty() }.map { LayoutBlock(BlockType.PARAGRAPH, it) }
        val layout = PageLayout(blocks, pageNumber = "1")
        app.db.pages().insert(Page(bookId = bookId, bildeSti = File(dir, "finnes-ikke").path, sorteringsIndeks = 0, status = Page.STATUS_FERDIG,
            ocrTekst = layout.plainText(), ocrLinjer = no.oystein.bokhylle.core.OcrPage(lines).encode(), blocksJson = layout.encode(), kildeHash = "innrykktest"))
        app.processor.rebuild(bookId)
        val shown = PageLayout.decode(app.db.pages().forBook(bookId).single().layoutJson)!!
        val codes = shown.blocks.joinToString(",") { b -> (b.indent?.json ?: "-") + (if (b.label > 0) b.label.toString() else "") + (if (b.space) "+" else "") }

        // Leseren: begynner teksten der den skal på første og andre linje, og er det tett mellom avsnittene?
        val density = androidx.compose.ui.unit.Density(app)
        val measurer = androidx.compose.ui.text.TextMeasurer(androidx.compose.ui.text.font.createFontFamilyResolver(app), density, androidx.compose.ui.unit.LayoutDirection.Ltr)
        val styles = no.oystein.bokhylle.ui.reader.ReaderStyles(no.oystein.bokhylle.ui.reader.ReaderSettings())
        val width = (300 * density.density).toInt()
        val screens = no.oystein.bokhylle.ui.reader.Paginator(measurer, density, styles, width, 4000, onFootnote = { _, _ -> })
            .paginate(no.oystein.bokhylle.core.ReadingFlow.build(listOf(shown)))
        val items = screens.flatMap { it.items }.filterIsInstance<no.oystein.bokhylle.ui.reader.ScreenItem.Text>()
        val reader = items.joinToString(",") { item ->
            val l = measurer.measure(item.text, styles.of(item), constraints = androidx.compose.ui.unit.Constraints(maxWidth = width))
            val em = with(density) { styles.body.fontSize.toPx() }
            val first = l.getHorizontalPosition(0, true)
            val second = if (l.lineCount > 1) l.getHorizontalPosition(l.getLineStart(1), true) else -1f
            val column = item.text.text.indexOf("juli: ").takeIf { it >= 0 }?.let { l.getHorizontalPosition(it + 6, true) }
            val aligned = if (column != null && second >= 0) (if (kotlin.math.abs(column - second) < em * 0.15f) "k" else "x") else ""
            (if (first > em) "i" else "0") + (if (second > em) "i" else if (second >= 0) "0" else "") + aligned + ":" + (item.gap?.let { g -> if (g == 0f) "tett" else "luft" } ?: "vanlig")
        }
        val out = java.io.ByteArrayOutputStream()
        no.oystein.bokhylle.backup.EpubExporter.export(app, bookId, out)
        var epub = ""
        java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (true) { val e = zip.nextEntry ?: break; if (e.name.contains("kapittel-")) epub += Regex("<p(?: class=\"([a-z ]+)\")?").findAll(String(zip.readBytes())).joinToString(",") { it.groupValues[1].ifEmpty { "-" } } }
        }
        Log.d(TAG, "test: innrykk blokker=$codes leser=$reader epub=$epub")
        app.repo.deleteBook(bookId)
    }

    /** Stjernen mellom to deler av teksten: står på side 1, utelatt av Claude på side 2, der telefonens linjer viser hullet. */
    private suspend fun testBreaks(app: BokhylleApp, dir: File) {
        val bookId = app.repo.createBook("Skilletest", "")
        fun p(t: String) = LayoutBlock(BlockType.PARAGRAPH, t)
        val first = PageLayout(listOf(p("Den første delen slutter her."), p("*")), pageNumber = "1")
        val texts = listOf("Den andre delen begynner øverst på siden og fortsetter noen linjer nedover, helt til den er ferdig.",
            "Noen uker senere hadde alt forandret seg, og ingen snakket lenger om det som skjedde den gangen i fjor.")
        val second = PageLayout(texts.map(::p), pageNumber = "2")
        val lines = texts.flatMapIndexed { i, t ->
            t.chunked(25).mapIndexed { k, c ->
                val top = 0.1f + (i * 6 + k) * 0.03f
                no.oystein.bokhylle.core.OcrLine(c.trim(), 0.1f, top, 0.1f + c.length * 0.03f, top + 0.02f)
            }
        }
        listOf(first to emptyList(), second to lines).forEachIndexed { i, (layout, ocr) ->
            app.db.pages().insert(Page(bookId = bookId, bildeSti = File(dir, "finnes-ikke-$i").path, sorteringsIndeks = i, status = Page.STATUS_FERDIG,
                ocrTekst = layout.plainText(), ocrLinjer = no.oystein.bokhylle.core.OcrPage(ocr).encode(), blocksJson = layout.encode(), kildeHash = "skilletest-$i"))
        }
        app.processor.rebuild(bookId)
        val shown = app.db.pages().forBook(bookId).map { pg ->
            PageLayout.decode(pg.layoutJson)?.blocks.orEmpty().joinToString("") { if (it.text == "*") "*" else "a" }
        }
        val out = java.io.ByteArrayOutputStream()
        no.oystein.bokhylle.backup.EpubExporter.export(app, bookId, out)
        var marks = 0
        java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (true) { val e = zip.nextEntry ?: break; if (e.name.endsWith(".xhtml")) marks += String(zip.readBytes()).split("<p class=\"skille\">*</p>").size - 1 }
        }
        Log.d(TAG, "test: skille sider=${shown.joinToString("|")} epub=$marks")
        app.repo.deleteBook(bookId)
    }

    /**
     * EPUB av en liten bok med innholdsside, deler, dikt, fotnote, kildeliste og et bredt omslagsbilde med hvite marger. Skriver til loggen
     * («test: epubinnhold …») om alle filene er velformet, og hva som ble av linjeskift, innholdsliste og omslag.
     */
    private suspend fun testEpub(app: BokhylleApp, dir: File) {
        val bookId = app.repo.createBook("Epubtest", "")
        val wide = Bitmap.createBitmap(1200, 630, Bitmap.Config.ARGB_8888)
        Canvas(wide).apply { drawColor(Color.WHITE); drawRect(390f, 0f, 810f, 630f, Paint().apply { color = Color.rgb(30, 60, 120) }) }
        val image = File(dir, "omslag.png").also { f -> f.outputStream().use { wide.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        app.repo.setCoverImage(bookId, Uri.fromFile(image))
        fun h(t: String) = LayoutBlock(BlockType.HEADING, t)
        fun p(t: String) = LayoutBlock(BlockType.PARAGRAPH, t)
        listOf(
            listOf(h("Innhold"), h("DEL 1 SOLEN 9"), p("1 Lys 11\n2 Varme 23")),
            listOf(h("DEL 1"), h("SOLEN")),
            // En ny overskrift mellom fotnotetallet og fotnoten.
            listOf(h("1 Lys"), p("Dikt & vers\nlinje to[^1]"), h("2 Varme"), p("Mer.[^2]"), LayoutBlock(BlockType.FOOTNOTE, "Noten.", number = "1")),
            listOf(h("Kilder"), p("1. Forfatter, 2018\n2. Forfatter, 2019")),
        ).forEachIndexed { i, blocks ->
            app.db.pages().insert(Page(bookId = bookId, bildeSti = File(dir, "finnes-ikke-$i").path, sorteringsIndeks = i, status = Page.STATUS_FERDIG,
                layoutJson = PageLayout(blocks).encode(), kildeHash = "epubtest-$i"))
        }
        val out = java.io.ByteArrayOutputStream()
        no.oystein.bokhylle.backup.EpubExporter.export(app, bookId, out)
        val files = mutableMapOf<String, ByteArray>()
        java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (true) { val e = zip.nextEntry ?: break; files[e.name] = zip.readBytes() }
        }
        val valid = files.filterKeys { k -> listOf(".xhtml", ".ncx", ".opf", ".xml").any { k.endsWith(it) } }.values.all { bytes ->
            runCatching { javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(bytes.inputStream()) }.isSuccess
        }
        val text = files.filterKeys { it.contains("kapittel-") }.values.joinToString("") { String(it) }
        val nav = String(files["OEBPS/nav.xhtml"] ?: ByteArray(0)).replace(Regex("<head>.*</head>|<h1>.*</h1>|</?(?!/?ol\\b)[^>]+>"), "").replace(Regex("\\s+"), " ")
        // Hver lenke skal treffe noe som finnes i filen den peker til.
        val chapters = files.filterKeys { it.contains("kapittel-") }.map { (k, v) -> k.substringAfterLast('/') to String(v) }.toMap()
        val links = chapters.flatMap { (file, t) -> Regex("href=\"([^\"#]*)#([^\"]+)\"").findAll(t).map { (it.groupValues[1].ifEmpty { file }) to it.groupValues[2] } }
        val working = links.count { (file, id) -> chapters[file]?.contains(" id=\"$id\"") == true }
        val cover = files["OEBPS/bilder/omslag.jpg"]?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
        Log.d(TAG, "test: epubinnhold gyldig=$valid br=${text.contains("Dikt &amp; vers<br/>linje to")} omslag=${cover?.width}x${cover?.height} lenker=$working/${links.size} nav=$nav")
        app.repo.deleteBook(bookId)
    }

    private suspend fun report(app: BokhylleApp, title: String) {
        val book = app.db.books().all().firstOrNull { it.tittel == title }
        if (book == null) { Log.d(TAG, "RAPPORT {}"); return }
        val pages = app.db.pages().forBook(book.id)
        val usage = app.db.claude().observeBookTotal(book.id).first()
        val json = Json.write(
            mapOf(
                "usage" to mapOf("input" to usage.inputTokens, "output" to usage.outputTokens, "usd" to usage.kostnadUsd),
                "openJobs" to app.db.claude().openJobs().size,
                "pages" to pages.map { p ->
                    mapOf(
                        "id" to p.id, "status" to p.status, "number" to p.oppdagetSidetall, "inferred" to p.utledetSidetall,
                        "flags" to p.flaggGrunner, "flagged" to p.flagget, "crop" to p.beskjaering,
                        "source" to p.ocrKilde, "text" to (p.redigertTekst ?: p.ryddetTekst ?: p.ocrTekst).take(300),
                        "layout" to (p.layoutJson?.take(5000) ?: ""),
                    )
                },
            ),
        )
        // Loggen kutter lange linjer; del opp.
        json.chunked(3000).forEachIndexed { i, part -> Log.d(TAG, "RAPPORT[$i] $part") }
        Log.d(TAG, "RAPPORT-SLUTT ${(json.length + 2999) / 3000}")
    }

    /** Et oppslag (to sider ved siden av hverandre, mørk rygg i midten) fotografert rett ovenfra. */
    private fun drawSpread(left: Int): Bitmap {
        val a = drawContent(left)
        val b = drawContent(left + 1)
        val photo = Bitmap.createBitmap(2300, 1650, Bitmap.Config.ARGB_8888)
        val c = Canvas(photo)
        c.drawColor(Color.rgb(55, 45, 40))
        c.drawBitmap(a, 140f, 100f, null)
        c.drawBitmap(b, 1160f, 100f, null)
        // Skygge i ryggen.
        c.drawRect(1120f, 100f, 1180f, 100f + a.height, Paint().apply { color = Color.rgb(150, 145, 135) })
        a.recycle(); b.recycle()
        return photo
    }

    /** Selve boksiden: topptekst med sidetall, avsnitt med innrykk, og en faktaboks på side 3. */
    private fun drawContent(n: Int): Bitmap {
        val pw = 1000; val ph = 1450
        val page = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val c = Canvas(page)
        c.drawColor(Color.rgb(250, 248, 240))
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(20, 20, 20); textSize = 30f; typeface = Typeface.SERIF }
        val small = Paint(text).apply { textSize = 24f }
        val header = if (n % 2 == 0) "$n          TESTBOKA" else "KAPITTEL EN          $n"
        c.drawText(header, if (n % 2 == 0) 80f else 560f, 90f, small)
        var y = 170f
        // Siste linje er ulik på hver side, ellers ligner den en løpende bunntekst.
        val body = BODY[(n - 1) % BODY.size] + ">Her slutter side ${WORDS[n % WORDS.size]} av fortellingen."
        for ((i, line) in body.withIndex()) {
            val indent = if (line.startsWith(">")) 40f else 0f
            c.drawText(line.removePrefix(">"), 80f + indent, y, text)
            y += 46f
            if (i == 6 && n == 3) {
                // Faktaboks med farget bakgrunn.
                val box = Paint().apply { color = Color.rgb(205, 228, 240) }
                c.drawRect(70f, y, 930f, y + 230f, box)
                c.drawText("Fakta om bøker", 100f, y + 50f, Paint(text).apply { isFakeBoldText = true })
                c.drawText("Den eldste trykte boka er over tusen år", 100f, y + 105f, text)
                c.drawText("gammel og ligger i et museum i London.", 100f, y + 150f, text)
                y += 290f
            }
        }
        return page
    }

    /** En bokside med topptekst og sidetall, fotografert litt skjevt på et mørkt bord, med kanten av nabosiden synlig. */
    private fun drawPage(n: Int): Bitmap {
        val page = drawContent(n)
        val pw = page.width; val ph = page.height

        // «Fotografi»: mørkt bord, siden litt rotert, og en stripe av nabosiden til venstre.
        val photo = Bitmap.createBitmap(1300, 1800, Bitmap.Config.ARGB_8888)
        val pc = Canvas(photo)
        pc.drawColor(Color.rgb(60, 50, 45))
        pc.drawRect(0f, 160f, 150f, 1640f, Paint().apply { color = Color.rgb(240, 238, 230) })
        pc.drawRect(130f, 160f, 160f, 1640f, Paint().apply { color = Color.rgb(110, 100, 95) })
        pc.save()
        pc.translate(160f, 170f)
        pc.rotate(if (n % 2 == 0) 2.5f else -2f, pw / 2f, ph / 2f)
        pc.drawBitmap(page, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        pc.restore()
        page.recycle()
        return photo
    }

    companion object {
        private const val TAG = "Bokhylle"
        const val TITLE = "Testbok OCR"

        private val WORDS = listOf("null", "en", "to", "tre", "fire", "fem", "seks", "sju", "åtte", "ni", "ti", "elleve")

        // Linjer som begynner med «>» har innrykk (nytt avsnitt).
        private val BODY = listOf(
            listOf(
                ">Det var en gang en liten bok som sto i en",
                "stor hylle. Den var full av ord som ingen",
                "hadde lest på mange år, og den ventet.",
                ">Så kom det en leser inn i rommet. Hun tok",
                "boka ned fra hyllen og blåste støvet av den.",
                "Hun satte seg i en god stol ved vinduet og",
                "begynte å lese den gamle fortellingen.",
                ">Ute regnet det, men inne var det varmt.",
            ),
            listOf(
                ">Fortellingen handlet om en gammel bok-",
                "handel i en smal gate i byen. Der jobbet",
                "en mann som kjente alle bøkene sine.",
                ">Hver morgen låste han opp døren og satte",
                "kaffen på. Han likte lukten av papir og",
                "lyden av sider som ble bladd i.",
                ">En dag kom det en kunde han aldri hadde",
                "sett før, og hun spurte etter en bok.",
            ),
        )
    }
}
