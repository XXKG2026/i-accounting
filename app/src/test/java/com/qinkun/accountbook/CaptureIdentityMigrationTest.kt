package com.qinkun.accountbook

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.qinkun.accountbook.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Only synthetic version-1/2 files under the repository build directory. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class CaptureIdentityMigrationTest {
    private fun oldDatabase(version: Int): File {
        val dir = File("build/synthetic-migrations").absoluteFile.apply { mkdirs() }
        val file = File(dir, "v$version-${System.nanoTime()}.sqlite")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { sql ->
            sql.execSQL("""CREATE TABLE transactions (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                amountCents INTEGER NOT NULL, type TEXT NOT NULL, category TEXT NOT NULL,
                merchant TEXT NOT NULL, sourceApp TEXT NOT NULL, note TEXT NOT NULL,
                occurredAt INTEGER NOT NULL, rawText TEXT NOT NULL, createdAt INTEGER NOT NULL)""")
            sql.execSQL("INSERT INTO transactions VALUES (7, 1990, 'EXPENSE', '其他', '合成商户', '美团', '合成备注', 1000000, '合成原文', 1000000)")
            if (version == 2) {
                sql.execSQL("""CREATE TABLE capture_logs (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                    at INTEGER NOT NULL, sourceApp TEXT NOT NULL, title TEXT NOT NULL, text TEXT NOT NULL,
                    success INTEGER NOT NULL, reason TEXT NOT NULL, amountCents INTEGER NOT NULL)""")
                sql.execSQL("CREATE INDEX index_capture_logs_at ON capture_logs(at)")
                sql.execSQL("INSERT INTO capture_logs VALUES (3, 1000000, '美团', '合成标题', '合成文本', 1, '合成原因', 1990)")
            }
            sql.version = version
        }
        return file
    }
    private fun verifyMigration(version: Int) = runBlocking {
        val file = oldDatabase(version)
        fun open() = Room.databaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java, file.absolutePath)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5).build()
        val migrated = open()
        try {
            val db = migrated
            val old = db.txDao().allOnce().single()
            assertEquals(7L, old.id)
            assertEquals(1990L, old.amountCents)
            assertEquals("合成原文", old.rawText)
            val sql = db.openHelper.writableDatabase
            sql.query("SELECT COUNT(*) FROM capture_logs").use { it.moveToFirst(); assertEquals(if (version == 2) 1 else 0, it.getInt(0)) }
            assertEquals(5, sql.version)
            assertTrue(db.txDao().insertIfNew(old.copy(id = 0), eventId = "migration-event") > 0)
            sql.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
        } finally { migrated.close() }
        val reopened = open()
        try {
            val db = reopened
            val tx = db.txDao().allOnce().first()
            assertEquals(-1L, db.txDao().insertIfNew(tx.copy(id = 0), eventId = "migration-event"))
            assertEquals(2, db.txDao().allOnce().size)
        } finally { reopened.close() }
    }
    @Test fun version2MigratesWithoutLosingLedgerOrLogs() { verifyMigration(2) }
    @Test fun version1CanMigrateThroughBothSteps() { verifyMigration(1) }
}
