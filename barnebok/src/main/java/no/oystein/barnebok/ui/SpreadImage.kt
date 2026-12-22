package no.oystein.barnebok.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Size
import no.oystein.barnebok.data.Oppslag
import no.oystein.bokhylle.core.PictureBook.Half
import java.io.File
import kotlin.math.roundToInt

/** Delen av bildet en side dekker: start og bredde som andel av hele oppslaget. */
private fun Oppslag.part(half: Half): Pair<Float, Float> {
    val split = deling ?: return 0f to 1f
    return when (half) {
        Half.WHOLE -> 0f to 1f
        Half.LEFT -> 0f to split
        Half.RIGHT -> split to 1f - split
    }
}

/** Bredde/høyde for siden slik den vises. */
fun Oppslag.aspect(half: Half): Float = if (!klar) 1f else bredde.toFloat() / hoyde * part(half).second

/**
 * Oppslaget, eller en side av det. Halvdelene viser det samme bildet forskjøvet, så ingenting lagres dobbelt.
 * [full] laster bildet i full oppløsning, så det er skarpt også når man zoomer.
 */
@Composable
fun SpreadImage(o: Oppslag, half: Half, description: String?, modifier: Modifier = Modifier, full: Boolean = false) {
    val context = LocalContext.current
    val (start, share) = o.part(half)
    val request = ImageRequest.Builder(context).data(File(o.bildeSti)).apply { if (full) size(Size.ORIGINAL) }.build()
    Box(modifier.aspectRatio(o.aspect(half)).clipToBounds()) {
        AsyncImage(
            model = request,
            contentDescription = description,
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.layout { measurable, c ->
                val width = (c.maxWidth / share).roundToInt()
                val image = measurable.measure(Constraints.fixed(width, c.maxHeight))
                layout(c.maxWidth, c.maxHeight) { image.place(-(start * width).roundToInt(), 0) }
            },
        )
    }
}
