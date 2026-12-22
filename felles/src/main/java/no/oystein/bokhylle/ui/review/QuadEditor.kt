package no.oystein.bokhylle.ui.review

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import no.oystein.bokhylle.core.Point
import no.oystein.bokhylle.core.Quad
import java.io.File
import kotlin.math.hypot
import kotlin.math.min

/** Viser bildet [file] ([imageWidth] × [imageHeight] punkter) med fire hjørner som kan dras på plass. */
@Composable
fun QuadEditor(file: File, imageWidth: Int, imageHeight: Int, quad: Quad, onChange: (Quad) -> Unit, modifier: Modifier = Modifier) {
    val current by rememberUpdatedState(quad)
    val change by rememberUpdatedState(onChange)
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val boxW = with(density) { maxWidth.toPx() }
        val boxH = with(density) { maxHeight.toPx() }
        val scale = min(boxW / imageWidth, boxH / imageHeight)
        val imgW = imageWidth * scale
        val imgH = imageHeight * scale
        val ox = (boxW - imgW) / 2
        val oy = (boxH - imgH) / 2
        fun toScreen(pt: Point) = Offset(ox + pt.x * imgW, oy + pt.y * imgH)
        fun toImage(o: Offset) = Point(((o.x - ox) / imgW).coerceIn(0f, 1f), ((o.y - oy) / imgH).coerceIn(0f, 1f))
        var active by remember { mutableIntStateOf(-1) }
        val handleRadius = with(density) { 14.dp.toPx() }
        val accent = MaterialTheme.colorScheme.primary

        AsyncImage(model = file, contentDescription = "Originalbildet", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        Canvas(
            Modifier.fillMaxSize().pointerInput(imgW, imgH) {
                detectDragGestures(
                    onDragStart = { start ->
                        val pts = current.points.map(::toScreen)
                        val nearest = pts.indices.minByOrNull { hypot(pts[it].x - start.x, pts[it].y - start.y) } ?: -1
                        active = if (nearest >= 0 && hypot(pts[nearest].x - start.x, pts[nearest].y - start.y) < handleRadius * 4) nearest else -1
                    },
                    onDrag = { event, amount ->
                        if (active < 0) return@detectDragGestures
                        event.consume()
                        val pts = current.points.toMutableList()
                        pts[active] = toImage(toScreen(pts[active]) + amount)
                        change(Quad(pts[0], pts[1], pts[2], pts[3]))
                    },
                    onDragEnd = { active = -1 },
                )
            },
        ) {
            val pts = quad.points.map(::toScreen)
            val path = Path().apply {
                moveTo(pts[0].x, pts[0].y)
                pts.drop(1).forEach { lineTo(it.x, it.y) }
                close()
            }
            drawPath(path, Color.Black.copy(alpha = 0.15f))
            drawPath(path, accent, style = Stroke(width = 3.dp.toPx()))
            pts.forEachIndexed { i, pt ->
                drawCircle(Color.White, handleRadius, pt)
                drawCircle(accent, handleRadius * (if (i == active) 0.85f else 0.6f), pt)
            }
        }
    }
}
