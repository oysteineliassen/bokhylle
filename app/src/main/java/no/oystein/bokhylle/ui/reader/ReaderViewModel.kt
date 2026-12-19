package no.oystein.bokhylle.ui.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import no.oystein.bokhylle.data.synlig
import no.oystein.bokhylle.BokhylleApp
import no.oystein.bokhylle.core.BlockType
import no.oystein.bokhylle.core.LayoutBlock
import no.oystein.bokhylle.core.LayoutMarkup
import no.oystein.bokhylle.core.ManualRegion
import no.oystein.bokhylle.core.PageLayout
import no.oystein.bokhylle.data.Book
import no.oystein.bokhylle.data.Page
import no.oystein.bokhylle.data.Marking
import no.oystein.bokhylle.core.ReadingFlow

class ReaderViewModel(val bookId: Long, private val app: BokhylleApp) : ViewModel() {
    private val repo = app.repo
    val book: StateFlow<Book?> = repo.book(bookId).stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val pages: StateFlow<List<Page>?> = repo.pages(bookId)
        .map { list -> list.filter { it.synlig } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val prefs = app.readerPrefs

    init {
        // Etter en oppdatering som lager oppsettet annerledes (f.eks. kapittelnummer): bygg boka om én gang.
        viewModelScope.launch { app.processor.rebuildIfOutdated(bookId) }
    }

    /** Hull i sidetallene: «Side 65–79 er ikke lagt inn ennå». */
    val missing: StateFlow<List<no.oystein.bokhylle.core.MissingPages>> = repo.pages(bookId)
        .map { no.oystein.bokhylle.work.BookProcessor.analyze(it).missing }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val hasClaude: Boolean get() = app.claude.hasKey

    /** Oppsettet uten brukerens tekstrettelser. */
    fun baseLayout(p: Page): PageLayout = PageLayout.decode(p.layoutJson) ?: PageLayout(
        p.ocrTekst.split(Regex("\\n\\s*\\n")).map { it.replace('\n', ' ').trim() }.filter { it.isNotEmpty() }
            .map { LayoutBlock(BlockType.PARAGRAPH, it) },
    )

    /** Oppsettet leseren viser: med rettelsene hvis brukeren har redigert teksten. */
    fun layoutOf(p: Page): PageLayout {
        val base = baseLayout(p)
        return p.redigertTekst?.let { LayoutMarkup.parse(it, base) } ?: base
    }

    fun editableText(p: Page): String = p.redigertTekst ?: LayoutMarkup.toMarkup(baseLayout(p))

    /** Bokmerke og markert tekst i boka. */
    val markings: StateFlow<List<Marking>> = app.db.markings().observe(bookId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Lesestrømmen: boksidene etter hverandre (se ReadingFlow). */
    fun flowOf(pages: List<Page>, missing: List<no.oystein.bokhylle.core.MissingPages>): List<ReadingFlow.Block> =
        ReadingFlow.build(pages.map { layoutOf(it) }) { i ->
            missing.filter { it.afterPageId == pages[i].id }.map { it.label to it.count }
        }

    private var saveJob: Job? = null
    /** Husker hvor i teksten leseren står (begynnelsen av skjermsiden). */
    fun saveLastRead(pageId: Long, block: Int = 0, offset: Int = 0) {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(400)
            app.db.books().setLastRead(bookId, pageId, block, offset)
        }
    }

    fun setBookmark(pageId: Long, block: Int, offset: Int, text: String) = viewModelScope.launch {
        app.db.markings().setBookmark(
            Marking(bookId = bookId, type = Marking.BOKMERKE, sideId = pageId, blokk = block, tegn = offset,
                sluttSideId = pageId, sluttBlokk = block, sluttTegn = offset, tekst = text),
        )
    }

    fun removeBookmark() = viewModelScope.launch { app.db.markings().deleteType(bookId, Marking.BOKMERKE) }

    fun addHighlight(start: Pair<Long, ReadingFlow.Anchor>, end: Pair<Long, ReadingFlow.Anchor>, text: String) = viewModelScope.launch {
        app.db.markings().insert(
            Marking(bookId = bookId, type = Marking.MARKERING, sideId = start.first, blokk = start.second.block, tegn = start.second.offset,
                sluttSideId = end.first, sluttBlokk = end.second.block, sluttTegn = end.second.offset, tekst = text),
        )
    }

    fun removeMarking(id: Long) = viewModelScope.launch { app.db.markings().delete(id) }

    fun saveEdit(page: Page, text: String?) = viewModelScope.launch {
        val unchanged = text != null && text.trim() == LayoutMarkup.toMarkup(baseLayout(page)).trim()
        app.db.pages().setEditedText(page.id, if (unchanged) null else text)
        app.processor.rebuild(bookId)
    }

    fun addRegion(page: Page, region: ManualRegion) = viewModelScope.launch {
        val regions = ManualRegion.decode(page.manuelleOmrader) + region
        app.db.pages().setRegions(page.id, ManualRegion.encode(regions))
        app.processor.rebuild(bookId)
    }

    fun clearRegions(page: Page) = viewModelScope.launch {
        app.db.pages().setRegions(page.id, null)
        app.processor.rebuild(bookId)
    }

    fun runClaude(page: Page) = app.claude.runPage(bookId, page.id)

    /** Teksten til en henvisning: fotnoten på samme side, ellers oppføringene i kildelisten (også «32,33» og «75–77»). */
    fun findFootnote(pageIndex: Int, number: String): String? {
        val list = pages.value ?: return null
        val found = no.oystein.bokhylle.core.Sources.lookup(list.map { layoutOf(it) }, pageIndex, number)
        if (found.isEmpty()) return null
        return if (found.size == 1) found[0].second else found.joinToString("\n\n") { (n, t) -> "$n. $t" }
    }
}
