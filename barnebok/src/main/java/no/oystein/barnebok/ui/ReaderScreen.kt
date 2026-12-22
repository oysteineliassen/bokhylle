package no.oystein.barnebok.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.SubtitlesOff
import androidx.compose.material.icons.outlined.TextDecrease
import androidx.compose.material.icons.outlined.TextIncrease
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.launch
import no.oystein.barnebok.app
import no.oystein.barnebok.data.Oppslag
import no.oystein.bokhylle.core.PictureBook
import no.oystein.bokhylle.core.PictureBook.Half
import no.oystein.bokhylle.core.PictureBook.View
import no.oystein.bokhylle.ui.book.findActivity

private const val MIN_TEXT = 16f
private const val MAX_TEXT = 48f

/**
 * Leseren. Stående: én side om gangen med teksten i stor skrift under bildet. Liggende: hele oppslaget i fullskjerm,
 * med teksten over nederst. Sveip eller trykk ytterst på skjermen for å bla, trykk midt på for knappene.
 */
@Composable
fun ReaderScreen(bokId: Long, onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val all by remember(bokId) { app.db.spreads().observeBook(bokId) }.collectAsState(null)
    val spreads = remember(all) { all?.filter { it.klar } }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    LaunchedEffect(bokId) { app.db.books().setRead(bokId, System.currentTimeMillis()) }
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Stedet i boka uavhengig av retningen, så den står på samme side når telefonen snus.
    var atSpread by rememberSaveable { mutableIntStateOf(0) }
    var atHalf by rememberSaveable { mutableStateOf(Half.WHOLE.name) }
    var controls by rememberSaveable { mutableStateOf(true) }
    val prefs = remember { context.getSharedPreferences("leser", Context.MODE_PRIVATE) }
    var textSize by remember { mutableFloatStateOf(prefs.getFloat("tekst", 24f)) }
    var overlay by remember { mutableStateOf(prefs.getBoolean("tekstLiggende", true)) }
    fun resize(step: Float) {
        textSize = (textSize + step).coerceIn(MIN_TEXT, MAX_TEXT)
        prefs.edit().putFloat("tekst", textSize).apply()
    }

    val background = if (landscape) Color.Black else MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize().background(background)) {
        if (spreads == null) return@Box
        if (spreads.isEmpty()) { LaunchedEffect(Unit) { onBack() }; return@Box }
        val views = remember(spreads, landscape) { PictureBook.views(spreads.map { it.layout }, landscape) }
        key(landscape) {
            val scope = rememberCoroutineScope()
            val pager = rememberPagerState(PictureBook.indexOf(views, View(atSpread, Half.valueOf(atHalf)))) { views.size }
            LaunchedEffect(pager, views) {
                var first = true
                snapshotFlow { pager.settledPage }.collect { page ->
                    views.getOrNull(page)?.let { atSpread = it.spread; atHalf = it.half.name }
                    // Knappene forsvinner når man begynner å bla.
                    if (!first) controls = false
                    first = false
                }
            }
            fun turn(step: Int) {
                val to = pager.currentPage + step
                if (to in views.indices) scope.launch { pager.animateScrollToPage(to) }
            }
            HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1) { page ->
                val v = views.getOrNull(page) ?: return@HorizontalPager
                val o = spreads.getOrNull(v.spread) ?: return@HorizontalPager
                val zoom = remember(o.id, v.half) { Zoom() }
                LaunchedEffect(pager.settledPage) { if (pager.settledPage != page) zoom.reset() }
                val tap = { x: Float ->
                    when {
                        zoom.scale > 1f -> zoom.reset()
                        x < 0.2f -> turn(-1)
                        x > 0.8f -> turn(1)
                        else -> controls = !controls
                    }
                }
                if (landscape) LandscapePage(o, zoom, overlay, textSize, tap) else PortraitPage(o, v.half, zoom, textSize, tap)
            }
        }

        AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.6f)).windowInsetsPadding(WindowInsets.displayCutout).padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.Default.Close, "Lukk boka", tint = Color.White) }
                Text("${atSpread + 1} av ${spreads.size}", color = Color.White, modifier = Modifier.weight(1f).padding(horizontal = 8.dp))
                if (landscape) {
                    IconButton(onClick = { overlay = !overlay; prefs.edit().putBoolean("tekstLiggende", overlay).apply() }) {
                        Icon(if (overlay) Icons.Outlined.SubtitlesOff else Icons.Outlined.Subtitles, if (overlay) "Skjul teksten" else "Vis teksten", tint = Color.White)
                    }
                }
                IconButton(onClick = { resize(-2f) }) { Icon(Icons.Outlined.TextDecrease, "Mindre tekst", tint = Color.White) }
                IconButton(onClick = { resize(2f) }) { Icon(Icons.Outlined.TextIncrease, "Større tekst", tint = Color.White) }
            }
        }
    }
}

@Composable
private fun PortraitPage(o: Oppslag, half: Half, zoom: Zoom, textSize: Float, onTap: (Float) -> Unit) {
    val text = when (half) {
        Half.WHOLE -> o.tekst
        Half.LEFT -> o.venstreTekst
        Half.RIGHT -> o.hoyreTekst
    }
    BoxWithConstraints(Modifier.fillMaxSize().taps(onTap).zoomGestures(zoom).windowInsetsPadding(WindowInsets.displayCutout)) {
        // Høye sider krympes litt, så det blir plass til teksten.
        val aspect = o.aspect(half)
        val maxImage = if (text.isBlank()) maxHeight else maxHeight * 0.66f
        val width = min(maxWidth, maxImage * aspect)
        Column(Modifier.fillMaxSize(), verticalArrangement = if (text.isBlank()) Arrangement.Center else Arrangement.Top, horizontalAlignment = Alignment.CenterHorizontally) {
            SpreadImage(o, half, "Bildet", Modifier.zIndex(1f).width(width).zoomed(zoom), full = true)
            if (text.isNotBlank()) {
                Text(
                    text, fontSize = textSize.sp, lineHeight = (textSize * 1.35f).sp, color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
                )
            }
        }
    }
}

@Composable
private fun LandscapePage(o: Oppslag, zoom: Zoom, overlay: Boolean, textSize: Float, onTap: (Float) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().taps(onTap).zoomGestures(zoom), contentAlignment = Alignment.Center) {
        SpreadImage(o, Half.WHOLE, "Bildet", Modifier.width(min(maxWidth, maxHeight * o.aspect(Half.WHOLE))).zoomed(zoom), full = true)
        if (overlay && o.tekst.isNotBlank() && zoom.scale == 1f) {
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = maxHeight * 0.45f)
                    .background(Color.Black.copy(alpha = 0.72f)).verticalScroll(rememberScrollState())
                    .windowInsetsPadding(WindowInsets.displayCutout).padding(horizontal = 24.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(32.dp),
            ) {
                for (t in listOf(o.venstreTekst, o.hoyreTekst).filter { it.isNotBlank() }) {
                    Text(t, fontSize = (textSize * 0.85f).sp, lineHeight = (textSize * 1.1f).sp, color = Color.White, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Stable
private class Zoom {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    fun reset() { scale = 1f; offset = Offset.Zero }

    /** Zoomer rundt fingrene ([focus] regnet fra midten), og holder bildet på skjermen. */
    fun transform(factor: Float, pan: Offset, focus: Offset, size: IntSize) {
        val next = (scale * factor).coerceIn(1f, 5f)
        val moved = (offset - focus) * (next / scale) + focus + pan
        val maxX = size.width * (next - 1) / 2
        val maxY = size.height * (next - 1) / 2
        scale = next
        offset = Offset(moved.x.coerceIn(-maxX, maxX), moved.y.coerceIn(-maxY, maxY))
    }
}

private fun Modifier.zoomed(z: Zoom) = graphicsLayer {
    scaleX = z.scale
    scaleY = z.scale
    translationX = z.offset.x
    translationY = z.offset.y
}

/** Knip zoomer, og én finger flytter bildet når det er zoomet. Ellers går bevegelsen videre, så man kan bla. */
private fun Modifier.zoomGestures(z: Zoom) = pointerInput(z) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        do {
            val event = awaitPointerEvent()
            val fingers = event.changes.count { it.pressed }
            if (fingers >= 2 || (fingers == 1 && z.scale > 1f)) {
                val centroid = event.calculateCentroid(useCurrent = true)
                val focus = if (centroid.isSpecified) centroid - Offset(size.width / 2f, size.height / 2f) else Offset.Zero
                z.transform(if (fingers >= 2) event.calculateZoom() else 1f, event.calculatePan(), focus, size)
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        } while (event.changes.any { it.pressed })
        if (z.scale < 1.05f) z.reset()
    }
}

/** Trykk: hvor langt fra venstre kant (0–1). */
@Composable
private fun Modifier.taps(onTap: (Float) -> Unit): Modifier {
    val current by rememberUpdatedState(onTap)
    return pointerInput(Unit) { detectTapGestures { current(it.x / size.width) } }
}
