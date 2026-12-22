package no.oystein.barnebok.data

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import no.oystein.bokhylle.core.OcrPage
import no.oystein.bokhylle.core.PictureBook
import no.oystein.bokhylle.core.Quad
import no.oystein.bokhylle.data.FileStore
import no.oystein.bokhylle.image.ImageOps
import java.io.File
import java.security.MessageDigest

data class ImportResult(val added: Int, val duplicates: Int, val failed: Int)

class Repo(private val context: Context, private val db: BarnebokDatabase, private val files: FileStore) {
    private val _copying = MutableStateFlow<Set<Long>>(emptySet())
    /** Bøker det kopieres bilder inn i akkurat nå. */
    val copying: StateFlow<Set<Long>> = _copying

    suspend fun createBook(title: String): Long = db.books().insert(Bok(tittel = title.trim()))

    suspend fun deleteBook(id: Long) {
        db.books().delete(id)
        withContext(Dispatchers.IO) { files.deleteBook(id) }
    }

    /** @param preCropped bildene er allerede beskåret og rettet opp (dokumentskanneren). */
    suspend fun import(bokId: Long, uris: List<Uri>, preCropped: Boolean): ImportResult = withContext(Dispatchers.IO) {
        _copying.update { it + bokId }
        try {
            val existing = db.spreads().forBook(bokId)
            val known = existing.map { it.kildeHash }.toMutableSet()
            var duplicates = 0
            var failed = 0
            val copied = mutableListOf<Triple<File, String, Long?>>()
            for (uri in uris) {
                val target = files.newIncomingFile(bokId)
                try {
                    val hash = copy(uri, target)
                    if (known.add(hash)) copied += Triple(target, hash, ImageOps.captureTime(target)) else { target.delete(); duplicates++ }
                } catch (e: Exception) {
                    Log.w(TAG, "kunne ikke kopiere et bilde", e)
                    target.delete()
                    failed++
                }
            }
            // Bildevelgeren gir rekkefølgen de ble trykket på; tidspunktet de ble tatt følger boka bedre.
            val sorted = if (copied.all { it.third != null }) copied.sortedBy { it.third } else copied
            var plass = (existing.maxOfOrNull { it.rekkefolge } ?: -1) + 1
            for ((file, hash) in sorted) {
                db.spreads().insert(
                    Oppslag(
                        bokId = bokId, rekkefolge = plass++, bildeSti = file.path, kildeHash = hash,
                        hjorner = if (preCropped) Quad.FULL.encode() else null,
                    ),
                )
            }
            if (sorted.isNotEmpty()) ProcessWorker.enqueue(context, bokId)
            ImportResult(sorted.size, duplicates, failed)
        } finally {
            _copying.update { it - bokId }
        }
    }

    private fun copy(uri: Uri, target: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val input = context.contentResolver.openInputStream(uri) ?: error("kan ikke åpne $uri")
        input.use { inp ->
            target.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    digest.update(buf, 0, n)
                    out.write(buf, 0, n)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Nytt utsnitt: bildet lages på nytt fra originalen. Delingen og rettet tekst beholdes. */
    suspend fun recrop(id: Long, quad: Quad) = reprocess(id) { it.copy(hjorner = quad.encode()) }

    /** Snur originalen 90° med klokka. Utsnittet og delingen må da finnes på nytt. */
    suspend fun rotate(id: Long) {
        val o = db.spreads().get(id) ?: return
        val old = o.originalSti ?: return
        val file = files.newPageFile(o.bokId, "original")
        withContext(Dispatchers.IO) {
            val bitmap = ImageOps.decode(old) ?: return@withContext
            val turned = ImageOps.rotate(bitmap, 90)
            ImageOps.save(turned, file, ProcessWorker.QUALITY)
            turned.recycle()
            bitmap.recycle()
        }
        if (!file.exists()) return
        reprocess(id) { it.copy(originalSti = file.path, hjorner = null, delingValgt = false) }
        files.delete(old)
    }

    private suspend fun reprocess(id: Long, edit: (Oppslag) -> Oppslag) {
        val o = db.spreads().change(id) { edit(it).copy(status = Oppslag.NY) } ?: return
        ProcessWorker.enqueue(context, o.bokId)
    }

    /** Hvor oppslaget deles, eller null for en enkelt side. Teksten fordeles på nytt hvis brukeren ikke har rettet den. */
    suspend fun setSplit(id: Long, split: Float?) { db.spreads().change(id) { divided(it, split) } }

    /** Samme valg (oppslag eller enkeltside) for dette og resten av boka. */
    suspend fun setSplitRest(from: Oppslag) {
        for (o in db.spreads().forBook(from.bokId).filter { it.rekkefolge > from.rekkefolge && (it.deling == null) != (from.deling == null) }) {
            db.spreads().change(o.id) { divided(it, from.deling) }
        }
    }

    private fun divided(o: Oppslag, split: Float?): Oppslag {
        val moved = o.copy(deling = split, delingValgt = true, samlet = o.samlet && split != null)
        val lines = OcrPage.decode(o.ocrLinjer)?.lines
        return when {
            !o.tekstRettet && lines != null -> PictureBook.texts(lines, split).let { (l, r) -> moved.copy(venstreTekst = l, hoyreTekst = r) }
            split == null -> moved.copy(venstreTekst = o.tekst, hoyreTekst = "")
            else -> moved
        }
    }

    suspend fun setText(id: Long, left: String, right: String) {
        db.spreads().change(id) {
            if (it.venstreTekst == left.trim() && it.hoyreTekst == right.trim()) it
            else it.copy(venstreTekst = left.trim(), hoyreTekst = right.trim(), tekstRettet = true)
        }
    }

    suspend fun setTogether(id: Long, together: Boolean) { db.spreads().change(id) { it.copy(samlet = together) } }

    suspend fun deleteSpread(id: Long) {
        val o = db.spreads().get(id) ?: return
        db.spreads().delete(id)
        withContext(Dispatchers.IO) { files.delete(o.bildeSti); files.delete(o.originalSti) }
    }

    companion object {
        const val TAG = "Barnebok"
    }
}
