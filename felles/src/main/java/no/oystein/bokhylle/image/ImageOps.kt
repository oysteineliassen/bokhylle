package no.oystein.bokhylle.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import no.oystein.bokhylle.core.Box
import no.oystein.bokhylle.core.PageCropDetector
import no.oystein.bokhylle.core.Quad
import java.io.File
import java.io.FileOutputStream
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

object ImageOps {
    /** Full oppløsning mens siden analyseres og kontrolleres. */
    const val MAX_SIDE = 2000
    /** Sidebildet etter at boka er kontrollert (for «Vis original»). */
    const val ARCHIVE_SIDE = 1600
    const val QUALITY = 80
    const val FIGURE_QUALITY = 90

    /** Leser et bilde, retter opp etter EXIF-orienteringen og skalerer ned til maks [maxSide] på langsiden. */
    fun decodeUpright(file: File, maxSide: Int = MAX_SIDE): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null

        val orientation = runCatching {
            ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
        }
        val scale = maxSide.toFloat() / max(decoded.width, decoded.height)
        if (scale < 1f) matrix.postScale(scale, scale)
        if (matrix.isIdentity) return decoded
        val result = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (result != decoded) decoded.recycle()
        return result
    }

    fun decode(path: String): Bitmap? = BitmapFactory.decodeFile(path)

    /** Roterer med klokka (0, 90, 180 eller 270 grader). Gir samme bitmap tilbake ved 0. */
    fun rotate(bitmap: Bitmap, degrees: Int): Bitmap {
        if (degrees % 360 == 0) return bitmap
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
    }

    /** Lagrer som WebP (tapsbasert). */
    fun save(bitmap: Bitmap, file: File, quality: Int = QUALITY) {
        file.parentFile?.mkdirs()
        @Suppress("DEPRECATION")
        val format = if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        FileOutputStream(file).use { bitmap.compress(format, quality, it) }
    }

    /**
     * Utsnitt av sidebildet rundt en figur, med figurens område markert med en rød ramme, så den som tegner
     * figuren på nytt ser det som stikker utenfor (etiketter, piler) og hva som er brødtekst.
     * null når sidebildet ikke finnes lenger.
     */
    fun figureContext(pagePath: String, box: Box, margin: Float = 0.12f): Bitmap? {
        if (!File(pagePath).exists()) return null
        val page = decode(pagePath) ?: return null
        try {
            val outer = Box(
                (box.left - margin).coerceAtLeast(0f), (box.top - margin).coerceAtLeast(0f),
                (box.right + margin).coerceAtMost(1f), (box.bottom + margin).coerceAtMost(1f),
            )
            val cut = crop(page, outer) ?: return null
            val img = cut.copy(Bitmap.Config.ARGB_8888, true)
            if (img != cut) cut.recycle()
            val sx = img.width / (outer.width * page.width)
            val sy = img.height / (outer.height * page.height)
            Canvas(img).drawRect(
                (box.left - outer.left) * page.width * sx, (box.top - outer.top) * page.height * sy,
                (box.right - outer.left) * page.width * sx, (box.bottom - outer.top) * page.height * sy,
                Paint().apply { color = Color.RED; style = Paint.Style.STROKE; strokeWidth = maxOf(3f, img.width / 300f) },
            )
            return img
        } finally {
            page.recycle()
        }
    }

    /** Lagrer som JPEG (for bilder som sendes videre). */
    fun saveJpeg(bitmap: Bitmap, file: File, quality: Int = 90) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
    }

    /** Skalerer et lagret bilde ned til maks [maxSide] på langsiden (ingenting skjer om det allerede er mindre). */
    fun downscaleFile(path: String, maxSide: Int, target: File): Boolean {
        val bitmap = decode(path) ?: return false
        val scale = maxSide.toFloat() / max(bitmap.width, bitmap.height)
        if (scale >= 1f) { bitmap.recycle(); return false }
        val small = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt(), true)
        save(small, target)
        small.recycle(); bitmap.recycle()
        return true
    }

    /** Når bildet ble tatt, fra EXIF (millisekunder), hvis kjent. */
    fun captureTime(file: File): Long? = runCatching {
        val exif = ExifInterface(file.path)
        exif.dateTimeOriginal ?: exif.dateTimeDigitized ?: exif.dateTime
    }.getOrNull()

    /** Finner sidens hjørner på en liten gråtonekopi av bildet. */
    fun detectPage(bitmap: Bitmap): Quad? = detectPages(bitmap).firstOrNull()

    /** Én side, eller to (venstre først) når bildet er et oppslag. */
    fun detectPages(bitmap: Bitmap): List<Quad> {
        val scale = 400f / max(bitmap.width, bitmap.height)
        val w = max(8, (bitmap.width * scale).roundToInt())
        val h = max(8, (bitmap.height * scale).roundToInt())
        val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small != bitmap) small.recycle()
        val lum = IntArray(px.size) { luminance(px[it]) }
        return PageCropDetector.detectPages(lum, w, h)
    }

    /** Retter opp perspektivet og beskjærer til hjørnene. Resultatet blir maks [maxSide] på langsiden. */
    fun warp(source: Bitmap, quad: Quad, maxSide: Int = MAX_SIDE): Bitmap {
        val sw = source.width.toFloat()
        val sh = source.height.toFloat()
        val src = quad.points.flatMap { listOf(it.x * sw, it.y * sh) }.toFloatArray()
        fun dist(i: Int, j: Int) = hypot(src[2 * i] - src[2 * j], src[2 * i + 1] - src[2 * j + 1])
        var outW = (dist(0, 1) + dist(3, 2)) / 2f
        var outH = (dist(0, 3) + dist(1, 2)) / 2f
        val scale = maxSide / max(outW, outH)
        if (scale < 1f) { outW *= scale; outH *= scale }
        val w = max(1, outW.roundToInt())
        val h = max(1, outH.roundToInt())
        val dst = floatArrayOf(0f, 0f, w.toFloat(), 0f, w.toFloat(), h.toFloat(), 0f, h.toFloat())
        val matrix = Matrix()
        matrix.setPolyToPoly(src, 0, dst, 0, 4)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return out
    }

    /** Klipper ut et område (normalisert) av bildet, f.eks. en figur. */
    fun crop(source: Bitmap, box: Box): Bitmap? {
        val l = (box.left.coerceIn(0f, 1f) * source.width).roundToInt()
        val t = (box.top.coerceIn(0f, 1f) * source.height).roundToInt()
        val r = (box.right.coerceIn(0f, 1f) * source.width).roundToInt()
        val b = (box.bottom.coerceIn(0f, 1f) * source.height).roundToInt()
        if (r - l < 8 || b - t < 8) return null
        return Bitmap.createBitmap(source, l, t, r - l, b - t)
    }

    /**
     * Klipper ut en figur slik at den ligner originalen: [box] er allerede uten bildetekst, bildet roteres
     * [skew] grader tilbake (målt fra tekstlinjene) og fargene rettes mot [paper] (se FigureCleanup).
     */
    fun figure(source: Bitmap, box: Box, skew: Float?, paper: Int): Bitmap? {
        val w = source.width
        val h = source.height
        val cut = if (skew == null) {
            crop(source, box) ?: return null
        } else {
            // Klipp ut litt mer, roter rundt midten, og klipp så ut selve figuren: hjørnene som blir tomme faller utenfor.
            val m = 0.04f
            val outer = Box((box.left - m).coerceAtLeast(0f), (box.top - m).coerceAtLeast(0f), (box.right + m).coerceAtMost(1f), (box.bottom + m).coerceAtMost(1f))
            val big = crop(source, outer) ?: return null
            val turned = Bitmap.createBitmap(big, 0, 0, big.width, big.height, Matrix().apply { postRotate(-skew) }, true)
            if (turned != big) big.recycle()
            val cw = (box.width * w).roundToInt()
            val ch = (box.height * h).roundToInt()
            // Figurens midtpunkt i det utvidede utsnittet, flyttet til det roterte bildets midte.
            val cx = turned.width / 2f + ((box.centerX - outer.centerX) * w)
            val cy = turned.height / 2f + ((box.centerY - outer.centerY) * h)
            val l = (cx - cw / 2f).roundToInt().coerceIn(0, turned.width - 8)
            val t = (cy - ch / 2f).roundToInt().coerceIn(0, turned.height - 8)
            val result = Bitmap.createBitmap(turned, l, t, cw.coerceAtMost(turned.width - l), ch.coerceAtMost(turned.height - t))
            if (result != turned) turned.recycle()
            result
        }
        val out = if (cut.isMutable) cut else cut.copy(Bitmap.Config.ARGB_8888, true).also { if (it != cut) cut.recycle() }
        val px = IntArray(out.width * out.height)
        out.getPixels(px, 0, out.width, 0, 0, out.width, out.height)
        // Tomme hjørner etter rotasjonen (gjennomsiktige) fylles med papirfarge, ikke svart.
        for (i in px.indices) if ((px[i] ushr 24) < 128) px[i] = paper or (0xFF shl 24)
        // Faktaboks o.l. med farget bakgrunn: skjær bort sidebiter rundt boksen.
        val (l, t, r, b) = no.oystein.bokhylle.core.FigureCleanup.backgroundBounds(px, out.width, out.height, paper).toList()
        val w2 = r - l
        val h2 = b - t
        val inner = if (w2 == out.width && h2 == out.height) px else IntArray(w2 * h2).also { dst ->
            for (y in 0 until h2) System.arraycopy(px, (y + t) * out.width + l, dst, y * w2, w2)
        }
        out.recycle()
        // Jevnt lys og ren bakgrunn (bare tegninger/bokser, ikke fotografier), så skannerfarger.
        no.oystein.bokhylle.core.FigureCleanup.flattenIllumination(inner, w2, h2)
        no.oystein.bokhylle.core.FigureCleanup.enhance(inner, w2, h2, paper)
        return Bitmap.createBitmap(inner, w2, h2, Bitmap.Config.ARGB_8888)
    }

    fun luminance(c: Int): Int = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000

    /** Papirfargen: snittet av de lyseste halvparten av punktene i et rutenett over siden. */
    fun paperColor(bitmap: Bitmap): Int = backgroundColor(bitmap, Box(0f, 0f, 1f, 1f))

    /** Bakgrunnsfargen i et område: tekst er mørk, så de lyseste punktene viser bakgrunnen. */
    fun backgroundColor(bitmap: Bitmap, box: Box): Int {
        val samples = mutableListOf<Int>()
        val steps = 24
        for (i in 0..steps) for (j in 0..steps) {
            val x = ((box.left + box.width * i / steps) * (bitmap.width - 1)).roundToInt().coerceIn(0, bitmap.width - 1)
            val y = ((box.top + box.height * j / steps) * (bitmap.height - 1)).roundToInt().coerceIn(0, bitmap.height - 1)
            samples += bitmap.getPixel(x, y)
        }
        val bright = samples.sortedByDescending { luminance(it) }.take(max(1, samples.size / 2))
        return Color.rgb(bright.sumOf { Color.red(it) } / bright.size, bright.sumOf { Color.green(it) } / bright.size, bright.sumOf { Color.blue(it) } / bright.size)
    }

    fun colorDistance(a: Int, b: Int): Float {
        val dr = (Color.red(a) - Color.red(b)).toFloat()
        val dg = (Color.green(a) - Color.green(b)).toFloat()
        val db = (Color.blue(a) - Color.blue(b)).toFloat()
        return sqrt(dr * dr + dg * dg + db * db)
    }
}
