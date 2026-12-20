package cc.baseballmaster.scorekeeper

import android.content.Context
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.sqlite.db.SupportSQLiteDatabase
import cc.baseballmaster.core.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Callable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Entity(tableName = "season_book")
data class SeasonBookEntity(@PrimaryKey val id: Int = 1, val payload: String)

/** One-time adoption of the earlier app-private file. Leave the original untouched.
 * A damaged legacy file must not prevent scoring or be silently replaced by an empty book. */
internal fun importLegacySeasonBook(db: SupportSQLiteDatabase, legacy: File) {
    if (!legacy.exists() && !File(legacy.path + ".bak").exists()) return
    if (db.query("SELECT id FROM season_book WHERE id = 1 AND length(CAST(payload AS BLOB)) > 0").use { it.moveToFirst() }) return
    // Read the recovered copy first, as AtomicFile would, without moving or removing either file.
    val original = File(legacy.path + ".bak").takeIf { it.exists() } ?: legacy
    val bytes = try { original.readBytes() } catch (_: java.io.IOException) {
        // A marker keeps scoring available and blocks any blind replacement of the original.
        byteArrayOf()
    }
    db.execSQL("INSERT OR REPLACE INTO season_book(id, payload) VALUES(1, CAST(? AS TEXT))", arrayOf(bytes))
}

/** Called in the same Room transaction as the owning match changes. */
internal fun LocalDatabase.readSeasonBook(): SeasonBook {
    val out = ByteArrayOutputStream()
    do {
        val part = dao().seasonChunk(out.size() + 1) ?: return SeasonBook()
        out.write(part)
    } while (part.size == 262144)
    return Json.decodeFromString(out.toByteArray().decodeToString(throwOnInvalidSequence = true))
}

internal fun LocalDatabase.writeSeasonBook(next: SeasonBook) {
    dao().saveSeason(SeasonBookEntity(payload = Json.encodeToString(next)))
    check(readSeasonBook() == next) { "赛会资料校验失败，未保存" }
}

internal class SeasonStore(private val db: LocalDatabase) {
    constructor(context: Context) : this(LocalDatabase.forApplication(context))

    fun load(): SeasonBook = db.runInTransaction(Callable { db.readSeasonBook() })
    fun save(book: SeasonBook, expected: SeasonBook? = null) {
        db.runInTransaction {
            val current = db.readSeasonBook()
            if (expected != null) check(current == expected) { "赛会资料已更新，请重新打开核对。" }
            db.writeSeasonBook(book)
        }
    }
}
