package no.oystein.barnebok.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import no.oystein.barnebok.app
import no.oystein.barnebok.data.Bok
import no.oystein.barnebok.data.Oppslag
import no.oystein.bokhylle.core.PictureBook.Half

/** Bokhylla: store omslag barna kan peke på. Et trykk åpner boka rett i leseren. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(onRead: (Long) -> Unit, onEdit: (Long) -> Unit) {
    val app = LocalContext.current.app
    val scope = rememberCoroutineScope()
    val books by remember { app.db.books().observeAll() }.collectAsState(null)
    val covers by remember { app.db.spreads().observeCovers() }.collectAsState(emptyList())
    val byBook = remember(covers) { covers.associateBy { it.bokId } }
    var creating by remember { mutableStateOf(false) }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Barnebokhylla") }) },
        floatingActionButton = {
            // Material skjuler teksten i knappen for skjermlesere, så navnet må settes her.
            ExtendedFloatingActionButton(
                onClick = { creating = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("Ny bok") },
                modifier = Modifier.semantics { contentDescription = "Ny bok" },
            )
        },
    ) { padding ->
        val list = books ?: return@Scaffold
        if (list.isEmpty()) {
            Text(
                "Ingen bøker ennå.\nTrykk «Ny bok» og ta bilde av oppslagene.",
                textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.fillMaxSize().padding(padding).wrapContentSize().padding(32.dp),
            )
            return@Scaffold
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(150.dp),
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            items(list, key = { it.id }) { book ->
                val cover = byBook[book.id]
                BookCard(book, cover, onOpen = { if (cover?.klar == true) onRead(book.id) else onEdit(book.id) }, onEdit = { onEdit(book.id) })
            }
        }
    }

    if (creating) {
        TitleDialog("Ny bok", "", "Lag boka", onDismiss = { creating = false }) { title ->
            creating = false
            scope.launch { onEdit(app.repo.createBook(title)) }
        }
    }
}

@Composable
private fun BookCard(book: Bok, cover: Oppslag?, onOpen: () -> Unit, onEdit: () -> Unit) {
    Column {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.85f).clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable(onClick = onOpen).semantics { contentDescription = "Les ${book.tittel}" },
            contentAlignment = Alignment.Center,
        ) {
            if (cover?.klar == true) SpreadImage(cover, if (cover.deling == null) Half.WHOLE else Half.RIGHT, null)
            else Text(book.tittel, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(12.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(book.tittel, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            IconButton(onClick = onEdit) { Icon(Icons.Outlined.Edit, "Rediger ${book.tittel}", tint = MaterialTheme.colorScheme.outline) }
        }
    }
}

@Composable
fun TitleDialog(heading: String, initial: String, confirm: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var title by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(heading) },
        text = {
            OutlinedTextField(
                title, { title = it }, label = { Text("Tittel") }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
        },
        confirmButton = { TextButton(enabled = title.isNotBlank(), onClick = { onDone(title) }) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Avbryt") } },
    )
}
