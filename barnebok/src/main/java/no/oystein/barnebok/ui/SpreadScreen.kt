package no.oystein.barnebok.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.oystein.barnebok.app
import no.oystein.barnebok.data.Oppslag
import no.oystein.bokhylle.core.PictureBook
import no.oystein.bokhylle.core.PictureBook.Half
import no.oystein.bokhylle.core.Quad
import no.oystein.bokhylle.image.ImageOps
import no.oystein.bokhylle.ui.review.QuadEditor
import java.io.File

/** Ett bilde i boka: teksten, delingen i to sider, utsnittet, omslag og sletting. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SpreadScreen(id: Long, onBack: () -> Unit, onCrop: (Long) -> Unit) {
    val app = LocalContext.current.app
    val spread by remember(id) { app.db.spreads().observe(id) }.collectAsState(null)
    var deleting by remember { mutableStateOf(false) }

    // Tekst som er skrevet, men ikke lagret. Den lagres før alt annet som endrer oppslaget, og når skjermen forlates.
    var draft by remember(id) { mutableStateOf<Pair<String, String>?>(null) }
    suspend fun saveDraft() { draft?.let { app.repo.setText(id, it.first, it.second); draft = null } }
    fun change(action: suspend () -> Unit) { app.appScope.launch { saveDraft(); action() } }
    DisposableEffect(id) { onDispose { if (!deleting) change { } } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Rediger bilde") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Tilbake") } },
                actions = { IconButton(onClick = { deleting = true }) { Icon(Icons.Outlined.Delete, "Slett bildet") } },
            )
        },
    ) { padding ->
        val o = spread ?: return@Scaffold
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (o.status == Oppslag.NY) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (o.status == Oppslag.FEIL) Text("Kunne ikke lese bildet. Slett det og prøv på nytt.", color = MaterialTheme.colorScheme.error)
            if (!o.klar) return@Column

            var split by remember(o.deling) { mutableFloatStateOf(o.deling ?: 0.5f) }
            Box(Modifier.fillMaxWidth().heightIn(max = 340.dp), contentAlignment = Alignment.Center) {
                SpreadImage(
                    o, Half.WHOLE, "Bildet",
                    Modifier.drawWithContent {
                        drawContent()
                        if (o.deling != null) {
                            val x = size.width * split
                            drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), 6.dp.toPx())
                            drawLine(Color(0xFFE4572E), Offset(x, 0f), Offset(x, size.height), 3.dp.toPx())
                        }
                    },
                )
            }

            TextFields(o, draft, { draft = it }, onSave = { change { } })

            Choice("To sider på bildet", "Slå av for forsiden og andre enkeltsider.", o.deling != null) { on ->
                change { app.repo.setSplit(id, if (on) 0.5f else null) }
            }
            if (o.deling != null) {
                Text("Dra streken til ryggen i boka", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    split, { split = it }, valueRange = PictureBook.MIN_SPLIT..PictureBook.MAX_SPLIT,
                    onValueChangeFinished = { change { app.repo.setSplit(id, split) } },
                )
                Choice("Vis sidene samlet", "Når tegningen går over begge sidene. Gjelder når telefonen holdes stående.", o.samlet) { on ->
                    change { app.repo.setTogether(id, on) }
                }
            }
            TextButton(onClick = { change { app.repo.setSplitRest(o) } }) {
                Text(if (o.deling != null) "Resten av boka har også to sider per bilde" else "Resten av boka har også én side per bilde")
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val ready = o.originalSti != null && o.status != Oppslag.NY
                OutlinedButton({ onCrop(id) }, Modifier.weight(1f), enabled = ready) { Text("Juster utsnitt") }
                OutlinedButton({ change { app.repo.rotate(id) } }, Modifier.weight(1f), enabled = ready) { Text("Snu bildet") }
            }
            OutlinedButton({ change { app.db.books().setCover(o.bokId, id) } }, Modifier.fillMaxWidth()) { Text("Bruk som omslag") }
        }
    }

    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Slette bildet?") },
            text = { Text("Bildet og teksten fjernes fra boka.") },
            confirmButton = { TextButton(onClick = { deleting = false; app.appScope.launch { app.repo.deleteSpread(id) }; onBack() }) { Text("Slett") } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("Avbryt") } },
        )
    }
}

@Composable
private fun TextFields(o: Oppslag, draft: Pair<String, String>?, onChange: (Pair<String, String>?) -> Unit, onSave: () -> Unit) {
    val saved = o.venstreTekst to o.hoyreTekst
    val (left, right) = draft ?: saved
    OutlinedTextField(left, { onChange(it to right) }, label = { Text(if (o.deling == null) "Tekst" else "Tekst på venstre side") }, modifier = Modifier.fillMaxWidth())
    if (o.deling != null || right.isNotBlank()) {
        OutlinedTextField(right, { onChange(left to it) }, label = { Text("Tekst på høyre side") }, modifier = Modifier.fillMaxWidth())
    }
    if (draft != null && draft != saved) Button(onClick = onSave) { Text("Lagre teksten") }
}

@Composable
private fun Choice(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked, onChange)
    }
}

/** Hele fotoet med hjørner som kan dras til bokas kanter. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CropScreen(id: Long, onBack: () -> Unit) {
    val app = LocalContext.current.app
    val scope = rememberCoroutineScope()
    var path by remember { mutableStateOf<String?>(null) }
    var size by remember { mutableStateOf(0 to 0) }
    var quad by remember { mutableStateOf(Quad.FULL) }
    LaunchedEffect(id) {
        val o = app.db.spreads().get(id)
        val original = o?.originalSti ?: return@LaunchedEffect onBack()
        quad = Quad.decode(o.hjorner) ?: Quad.FULL
        size = withContext(Dispatchers.IO) {
            BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(original, it) }.let { it.outWidth to it.outHeight }
        }
        path = original
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Juster utsnitt") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Tilbake") } },
            )
        },
    ) { padding ->
        val file = path
        if (file == null || size.first <= 0) return@Scaffold
        Column(Modifier.fillMaxSize().padding(padding).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Dra hjørnene til bokas kanter. Ta med begge sidene.", style = MaterialTheme.typography.bodyMedium)
            QuadEditor(File(file), size.first, size.second, quad, { quad = it }, Modifier.fillMaxWidth().weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ quad = Quad.FULL }, Modifier.weight(1f)) { Text("Hele bildet") }
                OutlinedButton(
                    {
                        scope.launch {
                            withContext(Dispatchers.Default) {
                                ImageOps.decode(file)?.let { b -> PictureBook.chooseCrop(ImageOps.detectPages(b), b.width, b.height, cover = false).quad.also { b.recycle() } }
                            }?.let { quad = it }
                        }
                    },
                    Modifier.weight(1f),
                ) { Text("Finn kanter") }
                Button({ app.appScope.launch { app.repo.recrop(id, quad) }; onBack() }, Modifier.weight(1f), enabled = quad.isConvex() && quad.area() > 0.02f) { Text("Lagre") }
            }
        }
    }
}
