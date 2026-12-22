package no.oystein.barnebok

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import no.oystein.barnebok.data.BarnebokDatabase
import no.oystein.barnebok.data.Repo
import no.oystein.bokhylle.data.FileStore

class BarnebokApp : Application() {
    /** Lever like lenge som prosessen; kopiering og lagring avbrytes ikke når en skjerm lukkes. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val db by lazy { BarnebokDatabase.create(this) }
    val files by lazy { FileStore(this) }
    val repo by lazy { Repo(this, db, files) }
}

val Context.app: BarnebokApp get() = applicationContext as BarnebokApp
