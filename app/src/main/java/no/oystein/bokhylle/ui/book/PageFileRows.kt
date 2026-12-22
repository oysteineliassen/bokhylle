package no.oystein.bokhylle.ui.book

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.oystein.bokhylle.app
import no.oystein.bokhylle.backup.PageExchange
import no.oystein.bokhylle.data.Book
import no.oystein.bokhylle.data.Page
import no.oystein.bokhylle.data.sidetallVisning
import java.io.File

/**
 * Sidefilene til chat, én rad per del med «Del» og «Lagre». Med [chosen] er sidene valgt ut av brukeren for å leses på
 * nytt: filene får et eget navn, og flere deler kan deles på én gang.
 */
@Composable
fun PageFileRows(book: Book, parts: List<List<Page>>, busy: String?, onBusy: (String?) -> Unit, chosen: Boolean = false) {
    val context = LocalContext.current
    val app = context.app
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(-1) }

    fun label(part: List<Page>): String {
        if (chosen && part.size <= 6) return "s. " + part.joinToString(", ") { it.sidetallVisning ?: "?" }
        val first = part.first().sidetallVisning
        val last = part.last().sidetallVisning
        return when {
            chosen -> "${part.size} sider"
            first != null && last != null -> "s. $first–$last"
            else -> "${part.size} sider"
        }
    }
    fun name(index: Int) = PageExchange.fileName(book.tittel + if (chosen) " utvalg" else "", index + 1, parts.size)

    fun share(indices: List<Int>) {
        scope.launch {
            val uris = ArrayList<Uri>()
            for (i in indices) {
                onBusy(if (parts.size > 1) "Lager del ${i + 1} av ${parts.size} …" else "Lager filen …")
                val result = withContext(Dispatchers.IO) {
                    val f = File(File(context.cacheDir, "del").apply { mkdirs() }, name(i))
                    runCatching { f.outputStream().use { PageExchange.export(app, book.id, parts[i], i + 1, parts.size, it, chosen) }; f }
                        .onFailure { f.delete() }
                }
                val file = result.getOrNull()
                if (file == null) {
                    onBusy(null)
                    Toast.makeText(context, result.exceptionOrNull()?.message ?: "Kunne ikke lage filen", Toast.LENGTH_LONG).show()
                    return@launch
                }
                uris += FileProvider.getUriForFile(context, "${context.packageName}.filer", file)
            }
            onBusy(null)
            val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            send.setType("application/zip").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(send, "Send sidene til analyse"))
        }
    }

    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val index = saving
        saving = -1
        if (uri == null || index !in parts.indices) return@rememberLauncherForActivityResult
        onBusy(if (parts.size > 1) "Lagrer del ${index + 1} …" else "Lagrer filen …")
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { PageExchange.export(app, book.id, parts[index], index + 1, parts.size, it, chosen) }
                        ?: throw IllegalStateException("Kunne ikke åpne filen")
                }.onFailure { runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) } }.isSuccess
            }
            onBusy(null)
            val what = if (parts.size > 1) "Del ${index + 1}" else "Filen"
            Toast.makeText(context, if (ok) "$what er lagret" else "Kunne ikke lagre filen", Toast.LENGTH_LONG).show()
        }
    }

    parts.forEachIndexed { i, part ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (parts.size > 1) "Del ${i + 1}: " else "") + label(part),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                enabled = busy == null,
                onClick = { share(listOf(i)) },
                modifier = Modifier.semantics { contentDescription = "Del sidefil ${i + 1}" },
            ) { Text("Del") }
            TextButton(enabled = busy == null, onClick = { saving = i; saveAs.launch(name(i)) }) { Text("Lagre") }
        }
    }
    if (chosen && parts.size > 1) {
        Button(enabled = busy == null, onClick = { share(parts.indices.toList()) }, modifier = Modifier.fillMaxWidth()) {
            Text("Del alle ${parts.size} filene samtidig")
        }
    }
}
