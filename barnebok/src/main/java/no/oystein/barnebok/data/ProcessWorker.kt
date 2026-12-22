package no.oystein.barnebok.data

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.oystein.barnebok.app
import no.oystein.bokhylle.core.PictureBook
import no.oystein.bokhylle.core.Quad
import no.oystein.bokhylle.image.ImageOps
import no.oystein.bokhylle.ocr.MlKitOcr
import java.io.File

/** Behandler nye og endrede oppslag i bakgrunnen: retter opp fotoet, beskjærer, finner ryggen og leser teksten. */
class ProcessWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val app = context.app
    private val dao = app.db.spreads()

    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        val bokId = inputData.getLong(KEY_BOOK, -1)
        while (true) {
            val list = dao.forBook(bokId)
            val next = list.firstOrNull { it.status == Oppslag.NY } ?: break
            process(next, cover = next.id == list.first().id)
        }
        Result.success()
    }

    private suspend fun process(o: Oppslag, cover: Boolean) {
        try {
            val originalPath = o.originalSti ?: createOriginal(o)
            val original = ImageOps.decode(originalPath) ?: error("kan ikke lese originalen")
            // Er utsnittet kjent (skanneren eller brukeren), må bare delingen gjettes.
            val (quad, split) = o.hjorner?.let(Quad::decode)
                ?.let { PictureBook.Crop(it, PictureBook.guessSplit(it, original.width, original.height, cover)) }
                ?: PictureBook.chooseCrop(ImageOps.detectPages(original), original.width, original.height, cover)

            val image = if (quad == Quad.FULL) original else ImageOps.warp(original, quad, MAX_SIDE)
            val file = app.files.newPageFile(o.bokId, "oppslag")
            ImageOps.save(image, file, QUALITY)
            val width = image.width
            val height = image.height
            val ocr = MlKitOcr.recognize(image)
            if (image != original) image.recycle()
            original.recycle()

            val saved = dao.change(o.id) { now ->
                val deling = if (now.delingValgt) now.deling else split
                val (left, right) = if (now.tekstRettet) now.venstreTekst to now.hoyreTekst else PictureBook.texts(ocr.lines, deling)
                // Endret brukeren utsnittet mens dette pågikk, tas oppslaget en gang til.
                val done = now.hjorner == o.hjorner && (o.originalSti == null || now.originalSti == o.originalSti)
                now.copy(
                    originalSti = now.originalSti ?: originalPath, bildeSti = file.path, bredde = width, hoyde = height,
                    hjorner = if (done) quad.encode() else now.hjorner, deling = deling, delingValgt = done || now.delingValgt,
                    venstreTekst = left, hoyreTekst = right, ocrLinjer = ocr.encode(),
                    status = if (done) Oppslag.FERDIG else Oppslag.NY,
                )
            }
            // Slettet underveis: ikke la filene bli liggende.
            if (saved == null) { file.delete(); File(originalPath).delete() }
            if (o.bildeSti != file.path && o.bildeSti != originalPath) app.files.delete(o.bildeSti)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(Repo.TAG, "oppslag ${o.id} feilet", e)
            dao.change(o.id) { it.copy(status = Oppslag.FEIL) }
        }
    }

    /** Fotoet rett vei (EXIF, og teksten hvis telefonen lå flatt), i god nok kvalitet til å zoome i bildene. */
    private suspend fun createOriginal(o: Oppslag): String {
        val decoded = ImageOps.decodeUpright(File(o.bildeSti), MAX_SIDE) ?: error("kan ikke lese bildet")
        val upright = ImageOps.rotate(decoded, MlKitOcr.detectRotation(decoded))
        val file = app.files.newPageFile(o.bokId, "original")
        ImageOps.save(upright, file, QUALITY)
        if (upright != decoded) upright.recycle()
        decoded.recycle()
        return file.path
    }

    companion object {
        private const val KEY_BOOK = "bok"
        /** Høyere enn i Bokhylle (2000): bildet er selve boka, og ett bilde dekker to sider. */
        const val MAX_SIDE = 3000
        const val QUALITY = 88

        fun enqueue(context: Context, bokId: Long) {
            val request = OneTimeWorkRequestBuilder<ProcessWorker>().setInputData(workDataOf(KEY_BOOK to bokId)).build()
            WorkManager.getInstance(context).enqueueUniqueWork("behandle-$bokId", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
