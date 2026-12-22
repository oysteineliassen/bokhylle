package no.oystein.barnebok.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import no.oystein.bokhylle.core.PictureBook
import java.util.UUID

@Entity(tableName = "boker")
data class Bok(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tittel: String,
    val opprettet: Long = System.currentTimeMillis(),
    val sistLest: Long? = null,
    val favoritt: Boolean = false,
    /** Oppslaget som brukes som omslag. null = det første. */
    val omslagId: Long? = null,
    val uuid: String = UUID.randomUUID().toString(),
)

/** Ett foto i boka: et helt oppslag, eller en enkelt side når [deling] er null (forsiden). */
@Entity(
    tableName = "oppslag",
    foreignKeys = [ForeignKey(entity = Bok::class, parentColumns = ["id"], childColumns = ["bokId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("bokId")],
)
data class Oppslag(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bokId: Long,
    val rekkefolge: Int,
    /** Fotoet slik det ble tatt (rettet opp), så utsnittet kan endres senere. null til det er behandlet. */
    val originalSti: String? = null,
    /** Bildet leseren viser. */
    val bildeSti: String,
    val bredde: Int = 0,
    val hoyde: Int = 0,
    /** Utsnittet av originalen (Quad). null = finn det automatisk. */
    val hjorner: String? = null,
    /** Hvor ryggen er, 0–1 av bredden. */
    val deling: Float? = null,
    /** [deling] er bestemt (av appen eller brukeren) og skal ikke gjettes på nytt. */
    val delingValgt: Boolean = false,
    /** Bildet går over begge sidene og vises samlet også når telefonen står. */
    val samlet: Boolean = false,
    val venstreTekst: String = "",
    val hoyreTekst: String = "",
    /** Brukeren har rettet teksten; ny lesing overskriver den ikke. */
    val tekstRettet: Boolean = false,
    /** Tekstgjenkjenningen med posisjoner, så teksten kan fordeles på nytt når delingen endres. */
    val ocrLinjer: String? = null,
    val kildeHash: String = "",
    val status: Int = NY,
) {
    val layout get() = PictureBook.Layout(deling, samlet)
    val tekst get() = listOf(venstreTekst, hoyreTekst).filter { it.isNotBlank() }.joinToString("\n\n")
    val klar get() = bredde > 0 && hoyde > 0

    companion object {
        const val NY = 0
        const val FERDIG = 1
        const val FEIL = 2
    }
}

data class BokAntall(val bokId: Long, val antall: Int, val venter: Int)

@Dao
interface BokDao {
    @Query("SELECT * FROM boker ORDER BY favoritt DESC, COALESCE(sistLest, opprettet) DESC")
    fun observeAll(): Flow<List<Bok>>

    @Query("SELECT * FROM boker WHERE id = :id")
    fun observe(id: Long): Flow<Bok?>

    @Query("SELECT * FROM boker ORDER BY id")
    suspend fun all(): List<Bok>

    @Insert
    suspend fun insert(bok: Bok): Long

    @Query("UPDATE boker SET tittel = :tittel WHERE id = :id")
    suspend fun setTitle(id: Long, tittel: String)

    @Query("UPDATE boker SET favoritt = :favoritt WHERE id = :id")
    suspend fun setFavourite(id: Long, favoritt: Boolean)

    @Query("UPDATE boker SET sistLest = :tid WHERE id = :id")
    suspend fun setRead(id: Long, tid: Long)

    @Query("UPDATE boker SET omslagId = :oppslagId WHERE id = :id")
    suspend fun setCover(id: Long, oppslagId: Long?)

    @Query("DELETE FROM boker WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface OppslagDao {
    @Query("SELECT * FROM oppslag WHERE bokId = :bokId ORDER BY rekkefolge, id")
    fun observeBook(bokId: Long): Flow<List<Oppslag>>

    @Query("SELECT * FROM oppslag WHERE bokId = :bokId ORDER BY rekkefolge, id")
    suspend fun forBook(bokId: Long): List<Oppslag>

    @Query("SELECT * FROM oppslag WHERE id = :id")
    fun observe(id: Long): Flow<Oppslag?>

    @Query("SELECT * FROM oppslag WHERE id = :id")
    suspend fun get(id: Long): Oppslag?

    /** Omslaget til hver bok: det valgte, ellers det første oppslaget. */
    @Query(
        """
        SELECT * FROM oppslag WHERE id IN (
            SELECT COALESCE(
                (SELECT v.id FROM oppslag v WHERE v.id = b.omslagId),
                (SELECT f.id FROM oppslag f WHERE f.bokId = b.id ORDER BY f.rekkefolge, f.id LIMIT 1)
            ) FROM boker b
        )
        """,
    )
    fun observeCovers(): Flow<List<Oppslag>>

    @Query("SELECT bokId, COUNT(*) AS antall, SUM(CASE WHEN status = 0 THEN 1 ELSE 0 END) AS venter FROM oppslag GROUP BY bokId")
    fun observeCounts(): Flow<List<BokAntall>>

    @Insert
    suspend fun insert(oppslag: Oppslag): Long

    @Update
    suspend fun update(oppslag: Oppslag)

    /** Leser raden på nytt i samme transaksjon, så behandlingen i bakgrunnen og brukerens endringer ikke overskriver hverandre. */
    @Transaction
    suspend fun change(id: Long, edit: (Oppslag) -> Oppslag): Oppslag? = get(id)?.let(edit)?.also { update(it) }

    @Query("UPDATE oppslag SET rekkefolge = :plass WHERE id = :id")
    suspend fun setOrder(id: Long, plass: Int)

    @Transaction
    suspend fun setOrder(ids: List<Long>) = ids.forEachIndexed { i, id -> setOrder(id, i) }

    @Query("DELETE FROM oppslag WHERE id = :id")
    suspend fun delete(id: Long)
}

@Database(entities = [Bok::class, Oppslag::class], version = 1, exportSchema = false)
abstract class BarnebokDatabase : RoomDatabase() {
    abstract fun books(): BokDao
    abstract fun spreads(): OppslagDao

    companion object {
        fun create(context: Context): BarnebokDatabase =
            Room.databaseBuilder(context, BarnebokDatabase::class.java, "barnebok.db").build()
    }
}
