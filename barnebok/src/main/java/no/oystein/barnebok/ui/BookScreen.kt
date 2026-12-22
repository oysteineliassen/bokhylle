package no.oystein.barnebok.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.oystein.barnebok.app
import no.oystein.barnebok.data.Oppslag
import no.oystein.bokhylle.core.PictureBook.Half
import no.oystein.bokhylle.ui.book.ImportButtons
import no.oystein.bokhylle.ui.review.ReorderableGrid

/** Legge inn og ordne en bok: bilder inn, rekkefølge, og videre til hvert oppslag. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookScreen(bokId: Long, onBack: () -> Unit, onRead: (Long) -> Unit, onSpread: (Long) -> Unit) {
    val app = LocalContext.current.app
    val book by remember(bokId) { app.db.books().observe(bokId) }.collectAsState(null)
    val spreads by remember(bokId) { app.db.spreads().observeBook(bokId) }.collectAsState(emptyList())
    val copying by app.repo.copying.collectAsState()
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(book?.tittel.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Tilbake") } },
                actions = {
                    IconButton(onClick = { renaming = true }) { Icon(Icons.Outlined.Edit, "Endre tittel") }
                    IconButton(onClick = { deleting = true }) { Icon(Icons.Outlined.Delete, "Slett boka") }
                },
            )
        },
    ) { padding ->
        ReorderableGrid(
            items = spreads,
            key = { it.id },
            onMove = { order, _ -> app.appScope.launch { app.db.spreads().setOrder(order) } },
            modifier = Modifier.fillMaxSize().padding(padding),
            minCellSize = 150.dp,
            header = {
                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (spreads.any { it.klar }) Button(onClick = { onRead(bokId) }, modifier = Modifier.fillMaxWidth()) { Text("Les boka") }
                    ImportButtons(enabled = bokId !in copying, notify = false) { uris, preCropped ->
                        app.appScope.launch {
                            val r = app.repo.import(bokId, uris, preCropped)
                            val notes = listOfNotNull(
                                if (r.duplicates > 0) "${r.duplicates} fantes fra før" else null,
                                if (r.failed > 0) "${r.failed} kunne ikke leses" else null,
                            )
                            if (notes.isNotEmpty()) withContext(Dispatchers.Main) { Toast.makeText(app, notes.joinToString(", "), Toast.LENGTH_LONG).show() }
                        }
                    }
                    val waiting = spreads.count { it.status == Oppslag.NY }
                    if (bokId in copying) Progress("Kopierer bilder …") else if (waiting > 0) Progress("Behandler bilder. $waiting igjen.")
                    Text(
                        if (spreads.isEmpty()) "Ta bilde av forsiden først, og så ett bilde av hvert oppslag, med begge sidene på samme bilde. Telefonen kan gjerne ligge på tvers."
                        else "Trykk på et bilde for å rette teksten eller utsnittet. Hold inne og dra for å flytte det.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
        ) { o, _ -> SpreadThumb(o, spreads.indexOfFirst { it.id == o.id } + 1) { onSpread(o.id) } }
    }

    if (renaming) TitleDialog("Endre tittel", book?.tittel.orEmpty(), "Lagre", { renaming = false }) { title ->
        renaming = false
        app.appScope.launch { app.db.books().setTitle(bokId, title.trim()) }
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Slette «${book?.tittel}»?") },
            text = { Text("Boka og alle bildene i den slettes fra appen. Det kan ikke angres.") },
            confirmButton = { TextButton(onClick = { deleting = false; app.appScope.launch { app.repo.deleteBook(bokId) }; onBack() }) { Text("Slett") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Avbryt") } },
        )
    }
}

@Composable
private fun Progress(text: String) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text(text, style = MaterialTheme.typography.bodyMedium)
    LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun SpreadThumb(o: Oppslag, number: Int, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onClick).padding(6.dp)) {
        Box(Modifier.fillMaxWidth().height(110.dp), contentAlignment = Alignment.Center) {
            if (o.klar) SpreadImage(o, Half.WHOLE, "Bilde $number")
            if (o.status == Oppslag.NY) CircularProgressIndicator(Modifier.size(28.dp))
        }
        Text(
            when {
                o.status == Oppslag.FEIL -> "$number · Kunne ikke lese bildet"
                o.status == Oppslag.NY -> "$number"
                o.tekst.isBlank() -> "$number · uten tekst"
                else -> "$number · ${o.tekst.replace('\n', ' ')}"
            },
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium,
        )
    }
}
