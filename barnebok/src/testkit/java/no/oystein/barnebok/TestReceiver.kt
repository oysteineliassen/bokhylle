package no.oystein.barnebok

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.launch
import java.io.File

/** Røyktesten: TEST_IMPORT lager en bok av tegnede «foto», TEST_REPORT skriver oppslagene til loggen. */
class TestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.app
        app.appScope.launch {
            try {
                when (intent.action) {
                    "no.oystein.barnebok.TEST_IMPORT" -> {
                        val dir = File(app.cacheDir, "test").apply { deleteRecursively(); mkdirs() }
                        val photos = listOf(cover(), spread("Bjørnen gikk en tur", "i den store skogen.", dark = false), spread("Så ble det natt", "og alle dyrene sov.", dark = true))
                        val uris = photos.mapIndexed { i, b ->
                            Uri.fromFile(File(dir, "$i.jpg").also { f -> f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) } })
                        }
                        // Det første oppslaget to ganger: samme fil skal hoppes over.
                        val r = app.repo.import(app.repo.createBook("Bjørnen"), uris + uris[1], preCropped = false)
                        Log.d("Barnebok", "test: import nye=${r.added} doble=${r.duplicates} feil=${r.failed}")
                    }
                    "no.oystein.barnebok.TEST_REPORT" -> {
                        val book = app.db.books().all().first { it.tittel == "Bjørnen" }
                        app.db.spreads().forBook(book.id).forEach { o ->
                            Log.d("Barnebok", "test: oppslag ${o.rekkefolge} status=${o.status} str=${o.bredde}x${o.hoyde} deling=${o.deling} v=[${o.venstreTekst}] h=[${o.hoyreTekst}]".replace('\n', ' '))
                        }
                        Log.d("Barnebok", "test: slutt")
                    }
                }
            } catch (e: Exception) {
                Log.e("Barnebok", "test feilet", e)
            } finally {
                pending.finish()
            }
        }
    }

    private fun text(size: Float, c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = size; color = c }
    private fun fill(c: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = c }

    private fun cover(): Bitmap = Bitmap.createBitmap(1500, 2000, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        c.drawColor(Color.rgb(60, 45, 35))
        c.drawRect(100f, 100f, 1400f, 1900f, fill(Color.rgb(250, 220, 130)))
        c.drawCircle(750f, 1100f, 420f, fill(Color.rgb(140, 90, 50)))
        c.drawText("Bjørnen", 420f, 420f, text(180f, Color.rgb(40, 40, 60)))
    }

    /** Et oppslag på et mørkt bord. Med [dark] er høyre side en mørk nattillustrasjon, som detektoren ikke ser som papir. */
    private fun spread(left: String, right: String, dark: Boolean): Bitmap = Bitmap.createBitmap(2600, 1700, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        c.drawColor(Color.rgb(60, 45, 35))
        c.drawRect(100f, 100f, 1295f, 1600f, fill(Color.rgb(250, 248, 240)))
        c.drawRect(1305f, 100f, 2500f, 1600f, fill(if (dark) Color.rgb(25, 30, 70) else Color.rgb(248, 246, 238)))
        c.drawRect(1295f, 100f, 1305f, 1600f, fill(Color.rgb(120, 110, 100)))
        c.drawCircle(700f, 650f, 330f, fill(Color.rgb(90, 160, 100)))
        c.drawCircle(1900f, 650f, 330f, fill(if (dark) Color.rgb(240, 220, 120) else Color.rgb(220, 110, 70)))
        c.drawText(left, 200f, 1350f, text(90f, Color.rgb(20, 20, 20)))
        c.drawText(right, 1420f, 1350f, text(90f, if (dark) Color.WHITE else Color.rgb(20, 20, 20)))
    }
}
