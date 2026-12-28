package com.dogukan.isler

import android.content.Context
import androidx.room.Room
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File

/** Opens the SQLCipher database. The key is random per install and wrapped by the phone's secure hardware. */
object EncryptedDatabase {
    private const val NAME = "isler.db"

    fun open(context: Context, settings: Settings): AppDatabase {
        System.loadLibrary("sqlcipher")
        val file = context.getDatabasePath(NAME)
        val key = settings.databaseKey() ?: run {
            // The secure key is gone, so the old file can never be read again. The server still has everything that was synced.
            if (file.exists() && !isPlain(file)) moveAside(file)
            settings.createDatabaseKey()
        }
        if (file.exists() && isPlain(file)) encrypt(file, key)
        return Room.databaseBuilder(context, AppDatabase::class.java, NAME)
            .openHelperFactory(SupportOpenHelperFactory(key.toByteArray()))
            .build()
    }

    /** Version 1.0 stored a plain SQLite file. It is replaced only after the encrypted copy is complete. */
    private fun encrypt(file: File, key: String) {
        val copy = File(file.path + ".new")
        copy.delete()
        SQLiteDatabase.openOrCreateDatabase(file, "", null, null).use { db ->
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            db.rawExecSQL("ATTACH DATABASE '${copy.path}' AS encrypted KEY \"$key\"")
            db.rawQuery("SELECT sqlcipher_export('encrypted')", null).use { it.moveToFirst() }
            db.rawExecSQL("PRAGMA encrypted.user_version = ${db.version}")
            db.rawExecSQL("DETACH DATABASE encrypted")
        }
        for (suffix in listOf("-wal", "-shm")) File(file.path + suffix).delete()
        check(copy.renameTo(file)) { "Encrypted database could not be moved into place" }
    }

    private fun moveAside(file: File) {
        file.renameTo(File(file.path + ".okunamadi"))
        for (suffix in listOf("-wal", "-shm")) File(file.path + suffix).delete()
    }

    private fun isPlain(file: File): Boolean {
        val magic = "SQLite format 3".toByteArray()
        return file.length() >= magic.size && file.inputStream().use { input -> ByteArray(magic.size).also { input.read(it) } }.contentEquals(magic)
    }
}
