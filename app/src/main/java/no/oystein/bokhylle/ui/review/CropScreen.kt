package no.oystein.bokhylle.ui.review

import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.oystein.bokhylle.app
import no.oystein.bokhylle.core.Quad
import no.oystein.bokhylle.data.Page
import no.oystein.bokhylle.image.ImageOps
import java.io.File

/** Viser hele originalbildet med sidens fire hjørner, som kan dras på plass. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CropScreen(pageId: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf<Page?>(null) }
    var imageSize by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var quad by remember { mutableStateOf(Quad.FULL) }

    LaunchedEffect(pageId) {
        val p = context.app.repo.page(pageId) ?: return@LaunchedEffect onBack()
        page = p
        quad = Quad.decode(p.beskjaering) ?: Quad.FULL
        val path = p.originalSti ?: p.bildeSti
        imageSize = withContext(Dispatchers.IO) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, o)
            o.outWidth to o.outHeight
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Juster beskjæring") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Tilbake") } },
            )
        },
    ) { padding ->
        val p = page
        val size = imageSize
        Column(Modifier.fillMaxSize().padding(padding).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Dra hjørnene til sidens kanter. Siden rettes opp og leses på nytt når du lagrer.", style = MaterialTheme.typography.bodyMedium)
            if (p != null && size != null && size.first > 0) {
                QuadEditor(File(p.originalSti ?: p.bildeSti), size.first, size.second, quad, { quad = it }, Modifier.fillMaxWidth().weight(1f))
                val valid = quad.isConvex() && quad.area() > 0.02f
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { quad = Quad.FULL }, modifier = Modifier.weight(1f)) { Text("Hele bildet") }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                val detected = withContext(Dispatchers.IO) {
                                    ImageOps.decode(p.originalSti ?: p.bildeSti)?.let { bmp -> ImageOps.detectPages(bmp).also { bmp.recycle() } }
                                }?.minByOrNull { q ->
                                    // Ved oppslag: den siden som ligger nærmest dagens utsnitt.
                                    val c = quad.points; val d = q.points
                                    kotlin.math.abs(c.sumOf { it.x.toDouble() } - d.sumOf { it.x.toDouble() })
                                }
                                if (detected != null) quad = detected
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Finn kanter") }
                    Button(
                        enabled = valid,
                        onClick = { scope.launch { context.app.repo.recrop(p, quad); onBack() } },
                        modifier = Modifier.weight(1f),
                    ) { Text("Lagre") }
                }
            } else {
                Box(Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}
