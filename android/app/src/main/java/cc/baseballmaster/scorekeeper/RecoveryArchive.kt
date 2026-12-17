package cc.baseballmaster.scorekeeper

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Process gate. No Room connection, intent handler or live service may start before this completes. */
internal object RecoveryArchive {
    private var ready = false
    fun file(context: Context) = File(context.noBackupFilesDir, "pre-open-35.zip")
    private val suffixes = listOf("", "-wal", "-shm", "-journal")

    @Synchronized
    fun prepare(context: Context) {
        if (ready) return
        val db = context.getDatabasePath("baseballmaster.db")
        val archive = file(context)
        if (!db.exists()) {
            // Never create an empty replacement if only the WAL or an older snapshot survived.
            check(!archive.exists() && suffixes.none { File(db.path + it).exists() })
        } else {
            capture(db, archive)
            check(db.length() > 0L)
            // A malformed store must not reach the platform's default delete-on-corruption handler.
            SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READONLY, { _ -> }).use { raw ->
                raw.rawQuery("PRAGMA quick_check(1)", null).use {
                    check(it.moveToFirst() && it.getString(0) == "ok")
                }
            }
        }
        ready = true
    }

    private fun InputStream.digest(): ByteArray = use {
        val sha = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            sha.update(buffer, 0, n)
        }
        sha.digest()
    }

    @Synchronized
    internal fun capture(db: File, archive: File) {
        if (archive.isFile) return // Immutable, never replace it with a later state.
        val files = suffixes.map { File(db.path + it) }.filter { it.exists() }
        check(db in files && files.all { it.isFile && it.canRead() })
        val temp = File(archive.parentFile, archive.name + ".part")
        try {
            FileOutputStream(temp).use { file ->
                ZipOutputStream(file.buffered()).use { zip ->
                    zip.setLevel(1)
                    for (source in files) {
                        zip.putNextEntry(ZipEntry(source.name))
                        source.inputStream().use { it.copyTo(zip, 65536) }
                        zip.closeEntry()
                    }
                    zip.finish()
                    zip.flush()
                    file.fd.sync()
                }
            }
            ZipFile(temp).use { zip ->
                check(zip.size() == files.size)
                for (source in files) {
                    val entry = requireNotNull(zip.getEntry(source.name))
                    check(entry.size == source.length())
                    check(zip.getInputStream(entry).digest().contentEquals(source.inputStream().digest()))
                }
            }
            check(!archive.exists() && temp.renameTo(archive))
        } finally {
            temp.delete()
        }
    }
}
