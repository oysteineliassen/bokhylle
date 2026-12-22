package no.oystein.bokhylle.backup

import android.util.Base64
import no.oystein.bokhylle.data.synlig
import no.oystein.bokhylle.BokhylleApp
import no.oystein.bokhylle.claude.ClaudeOcr
import no.oystein.bokhylle.core.Json
import no.oystein.bokhylle.core.PageLayout
import no.oystein.bokhylle.core.arr
import no.oystein.bokhylle.core.obj
import no.oystein.bokhylle.data.Page
import no.oystein.bokhylle.data.sidetallVisning
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Sideanalysen i en chat i stedet for via API-et (bruker abonnementet, ikke API-kreditt): «Analyser i en chat» lager
 * én eller flere sidefiler (zip med LES-MEG.md, sider.py, sidebildene og samme instruks og skjema som API-et får).
 * Tilbake kommer en .bokhylle-analyser-fil med ett JSON-svar per side, som «Importer analyser» legger inn som om
 * svarene kom fra API-et.
 *
 * sider.json: {"format":"bokhylle-sider","version":1,"book":uuid,"title":…,"part":1,"parts":3,"instructions":…,
 *   "schema":{…},"pages":[{"key","page","pageNumber","image":"sider/<key>.jpg"}]}
 * analyser.json: {"format":"bokhylle-analyser","version":1,"book":uuid,"pages":[{"key","result":{…etter skjemaet}}]}
 */
object PageExchange {
    const val PAGES_EXTENSION = "bokhylle-sider"
    const val RESULTS_EXTENSION = "bokhylle-analyser"
    private const val PAGES_FORMAT = "bokhylle-sider"
    private const val RESULTS_FORMAT = "bokhylle-analyser"
    private const val VERSION = 1
    private const val TOOL = "sider.py"

    /** Sider per fil: nok til at én chat rekker over alle, og godt under grensen for opplasting (~10 MB). */
    const val PAGES_PER_PART = 20

    /**
     * Nøkkel for en side: id og sidebildets filnavn. Tas siden på nytt (nytt bilde) etter eksporten, passer ikke
     * svaret lenger og hoppes over ved import.
     */
    fun keyOf(page: Page) = "s${page.id}-" + File(page.bildeSti).name.hashCode().toUInt().toString(16)

    /** Sidene som kan sendes: ferdig behandlet, med sidebilde, og (uten [all]) ikke analysert av Claude ennå. */
    fun candidates(pages: List<Page>, all: Boolean): List<Page> =
        pages.filter { it.synlig && File(it.bildeSti).exists() && (all || it.blocksJson == null) }
            .sortedBy { it.sorteringsIndeks }

    fun parts(pages: List<Page>): List<List<Page>> = pages.chunked(PAGES_PER_PART)

    /** Filnavnet for del [part] av [parts]. «.zip» til slutt, så filen kan legges ved i en chat. */
    fun fileName(title: String, part: Int, parts: Int): String {
        val name = title.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().ifEmpty { "bok" }
        return "$name $PAGES_EXTENSION" + (if (parts > 1) " del $part av $parts" else "") + ".zip"
    }

    suspend fun export(app: BokhylleApp, bookId: Long, pages: List<Page>, part: Int, parts: Int, out: OutputStream, again: Boolean = false): Int {
        val book = app.db.books().get(bookId) ?: throw BackupFormatException("Fant ikke boka")
        ZipOutputStream(out.buffered()).use { zip ->
            fun put(name: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
            put("LES-MEG.md", recipe(book.tittel, pages.size, part, parts, again).toByteArray())
            app.assets.open(TOOL).use { put(TOOL, it.readBytes()) }
            val entries = pages.map { p ->
                val key = keyOf(p)
                // Samme bilde som API-et får (nedskalert JPEG).
                put("sider/$key.jpg", Base64.decode(ClaudeOcr.encodeImage(p.bildeSti), Base64.NO_WRAP))
                mapOf("key" to key, "page" to p.id, "pageNumber" to p.sidetallVisning, "image" to "sider/$key.jpg")
            }
            put(
                "sider.json",
                Json.write(
                    mapOf(
                        "format" to PAGES_FORMAT, "version" to VERSION, "book" to book.uuid, "title" to book.tittel,
                        "part" to part, "parts" to parts, "instructions" to ClaudeOcr.SYSTEM_PROMPT, "schema" to ClaudeOcr.SCHEMA,
                        "pages" to entries,
                    ),
                ).toByteArray(),
            )
        }
        return pages.size
    }

    /** Resultatet av en import: sider lagt inn, og sider som ikke passet (feil bok, siden er tatt på nytt, ugyldig svar). */
    data class ImportResult(val added: Int, val skipped: Int)

    /** Legger inn analysene; med [rebuild] = false bygges boka ikke om (gjør det én gang etter flere filer). */
    suspend fun importResults(app: BokhylleApp, bookId: Long, input: InputStream, rebuild: Boolean = true): ImportResult {
        val book = app.db.books().get(bookId) ?: throw BackupFormatException("Fant ikke boka")
        var manifest: Map<String, Any?>? = null
        val files = mutableMapOf<String, String>()
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                when {
                    e.name == "analyser.json" -> manifest = runCatching { Json.parse(String(zip.readBytes())).obj() }.getOrNull()
                        ?: throw BackupFormatException("analyser.json er skadet")
                    e.name.endsWith(".json") && !e.isDirectory -> files[e.name] = String(zip.readBytes())
                }
            }
        }
        val m = manifest ?: throw BackupFormatException("Filen er ikke en Bokhylle-analysefil (mangler analyser.json)")
        if (m["format"] != RESULTS_FORMAT) throw BackupFormatException("Ukjent filformat")
        if (m["book"] != book.uuid) throw BackupFormatException("Analysene hører til en annen bok")
        val byKey = app.db.pages().forBook(bookId).associateBy { keyOf(it) }
        var added = 0
        var skipped = 0
        for (entry in m["pages"].arr().mapNotNull { it.obj() }) {
            val page = byKey[entry["key"] as? String]
            // Svaret står i analyser.json, eller i en egen fil det viser til.
            val result = entry["result"].obj() ?: (entry["file"] as? String)?.let { f -> files[f]?.let { runCatching { Json.parse(it).obj() }.getOrNull() } }
            val json = result?.let { r -> runCatching { PageLayout.fromJson(r, PageLayout.SOURCE_CLAUDE) }.getOrNull()?.let { Json.write(r) } }
            if (page == null || json == null || result["blocks"] !is List<*>) { skipped++; continue }
            app.db.pages().setClaudeResult(page.id, json)
            added++
        }
        if (added > 0) {
            app.db.books().touch(bookId)
            if (rebuild) app.processor.rebuild(bookId)
        }
        return ImportResult(added, skipped)
    }

    /** For sider brukeren selv har valgt ut. */
    private const val AGAIN = "Brukeren har valgt ut disse sidene for å få dem lest på nytt, som oftest fordi ord manglet sist. " +
        "Les derfor hver side ord for ord, også helt ut mot kantene og nederst på siden, og sammenlign svaret med bildet " +
        "før du går videre. Er ord kuttet av kanten på selve bildet, så si fra til brukeren hvilke sider det gjelder.\n\n        "

    /** Oppskriften som ligger først i sidefilen (LES-MEG.md). */
    private fun recipe(title: String, count: Int, part: Int, parts: Int, again: Boolean) = """
        # Oppgave: analyser sidene i «$title»${if (parts > 1) " (del $part av $parts)" else ""}

        Denne zip-filen er eksportert fra Bokhylle, en Android-app som gjør fotograferte bøker om til e-bøker.
        Den inneholder $count fotograferte boksider. Oppgaven er å gjengi hver side som JSON (tekst, overskrifter,
        faktabokser, figurer, fotnoter), slik at boka kan leses som e-bok, og levere en ny zip-fil som brukeren
        importerer i appen med «Importer analyser». Gjør hele jobben uten å spørre først, og svar brukeren på norsk.

        ${if (again) AGAIN else ""}## Fremgangsmåte

        1. Pakk ut filen (Python 3, ingen ekstra pakker):
           `python3 sider.py pakk-ut "<denne filen>" arbeid/`
           (`sider.py` ligger i denne zip-filen; pakk den ut først, f.eks. med `unzip -o <fil> sider.py`.)
        2. For hver side i `arbeid/sider.json`: se på bildet `arbeid/sider/<key>.jpg` og skriv svaret som
           `arbeid/analyser/<key>.json` etter instruksen og skjemaet under. Ta én side om gangen, og se på hele bildet.
        3. Sjekk svarene: `python3 sider.py sjekk arbeid/` (retter du noe, kjør den igjen).
        4. Pakk svarene: `python3 sider.py pakk arbeid/ "$title $RESULTS_EXTENSION${if (parts > 1) " del $part" else ""}.zip"`
           (sider uten svar hoppes over).
        5. Gi brukeren zip-filen fra steg 4 som en nedlastbar fil, og si hvor mange sider som ble analysert og om noen
           ble hoppet over (og hvorfor). Brukeren velger «Importer analyser» i appen.

        ## Instruks for hver side

        ${ClaudeOcr.SYSTEM_PROMPT.replace("\n", "\n        ")}

        ## Skjema for svaret (én JSON-fil per side)

        ```json
        ${Json.write(ClaudeOcr.SCHEMA)}
        ```

        Alle feltene i skjemaet skal være med i hver blokk (null når de ikke gjelder). `sider.py sjekk` kontrollerer det.

        ## Format på filen som leveres

        En zip med `analyser.json`:
        `{"format":"$RESULTS_FORMAT","version":$VERSION,"book":<book fra sider.json>,"pages":[{"key":<key>,"result":<svaret>}]}`
        `sider.py pakk` lager nøyaktig dette. Nøklene og `book` må være uendret, ellers avviser appen svarene.
    """.trimIndent() + "\n"
}
