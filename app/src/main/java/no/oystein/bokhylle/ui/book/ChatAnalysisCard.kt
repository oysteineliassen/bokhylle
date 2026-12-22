package no.oystein.bokhylle.ui.book

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.oystein.bokhylle.data.synlig
import no.oystein.bokhylle.app
import no.oystein.bokhylle.backup.PageExchange
import no.oystein.bokhylle.data.Book
import no.oystein.bokhylle.data.Page

/**
 * Sideanalysen i en chat med Claude i stedet for via API-et: eksporter sidene (i deler på 20), legg filene ved i en
 * chat, og importer svarfilene som kommer tilbake. Bruker abonnementet, ikke API-kreditt.
 */
@Composable
fun ChatAnalysisCard(book: Book, pages: List<Page>) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    var all by remember { mutableStateOf(false) }
    val list = remember(pages, all) { PageExchange.candidates(pages, all) }
    val parts = remember(list) { PageExchange.parts(list) }
    val analysed = remember(pages) { pages.count { it.synlig && it.blocksJson != null } }
    var busy by remember { mutableStateOf<String?>(null) }

    // Flere svarfiler kan velges på én gang (én per del); boka bygges om én gang til slutt.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        busy = "Legger inn analysene …"
        scope.launch {
            val message = withContext(Dispatchers.IO) {
                var added = 0
                var skipped = 0
                val errors = mutableListOf<String>()
                uris.forEachIndexed { i, uri ->
                    busy = "Legger inn analysene (fil ${i + 1} av ${uris.size}) …"
                    runCatching { context.contentResolver.openInputStream(uri)?.use { PageExchange.importResults(app, book.id, it, rebuild = false) } }
                        .onSuccess { r -> if (r == null) errors += "kunne ikke åpne en fil" else { added += r.added; skipped += r.skipped } }
                        .onFailure { errors += (it.message ?: "kunne ikke lese en fil") }
                }
                if (added > 0) {
                    busy = "Bygger boka om …"
                    app.processor.rebuild(book.id)
                }
                "$added sider lagt inn" + (if (uris.size > 1) " fra ${uris.size} filer" else "") +
                    (if (skipped > 0) ", $skipped passet ikke" else "") +
                    (if (errors.isNotEmpty()) ". " + errors.distinct().joinToString("; ") else "")
            }
            busy = null
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Analysere sidene i en chat", style = MaterialTheme.typography.titleMedium)
            Text(
                (if (list.isEmpty()) "Alle sidene er analysert av Claude. "
                else "${list.size} sider${if (all) "" else " er ikke analysert av Claude ennå"}. Eksporter dem, legg filene ved i en chat " +
                    "med Claude (én chat per del), og importer svarfilen du får tilbake. ") +
                    "Bruker abonnementet ditt, ikke API-kreditt.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (analysed > 0) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = all, onCheckedChange = { all = it })
                    Text("Ta med sider som allerede er analysert", style = MaterialTheme.typography.bodySmall)
                }
            }
            busy?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            PageFileRows(book, parts, busy, { busy = it })
            OutlinedButton(
                enabled = busy == null,
                onClick = { picker.launch(arrayOf("*/*")) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Importer analyser") }
        }
    }
}
