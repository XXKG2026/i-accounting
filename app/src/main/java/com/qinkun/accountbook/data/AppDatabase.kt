package com.qinkun.accountbook.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        Transaction::class, CaptureLog::class, CaptureIdentity::class,
        CaptureEvidence::class, ReviewItem::class, AppOperationLog::class,
    ],
    version = 5,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun txDao(): TransactionDao
    abstract fun logDao(): CaptureLogDao
    abstract fun opLogDao(): AppOperationLogDao

    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null

        /**
         * 1 → 2：只新增一张抓取日志表。
         *
         * 两条铁律：
         * 1. 必须写迁移 —— 老用户库里有真实账目，用 fallbackToDestructiveMigration 会把账全清掉。
         * 2. 这段 DDL 必须和 CaptureLog 实体生成的语句**逐字对齐**（尤其不能随意加 DEFAULT），
         *    否则 Room 迁移后的 schema 校验失败，App 一启动就崩。
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `capture_logs` (
                        `id` INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                        `at` INTEGER NOT NULL,
                        `sourceApp` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `text` TEXT NOT NULL,
                        `success` INTEGER NOT NULL,
                        `reason` TEXT NOT NULL,
                        `amountCents` INTEGER NOT NULL
                    )"""
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_capture_logs_at` ON `capture_logs` (`at`)")
            }
        }

        /** Add collection aliases without touching any existing ledger rows. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS `capture_identities` (
                    `identity` TEXT NOT NULL, `transactionId` INTEGER NOT NULL,
                    PRIMARY KEY(`identity`), FOREIGN KEY(`transactionId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )""")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_capture_identities_transactionId` ON `capture_identities` (`transactionId`)")
            }
        }

        /** v4.6：采集证据 + 待确认事项。只建新表，不动已有账目。 */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS `capture_evidence` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `transactionId` INTEGER NOT NULL,
                    `eventDigest` TEXT NOT NULL, `channel` TEXT NOT NULL, `observedAt` INTEGER NOT NULL,
                    `amountCents` INTEGER NOT NULL, `type` TEXT NOT NULL, `merchant` TEXT NOT NULL,
                    `category` TEXT NOT NULL, `note` TEXT NOT NULL, `sourceApp` TEXT NOT NULL,
                    `rawText` TEXT NOT NULL, `decision` TEXT NOT NULL, `reason` TEXT NOT NULL,
                    `identities` TEXT NOT NULL,
                    FOREIGN KEY(`transactionId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )""")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_capture_evidence_transactionId` ON `capture_evidence` (`transactionId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_capture_evidence_eventDigest` ON `capture_evidence` (`eventDigest`)")
                db.execSQL("""CREATE TABLE IF NOT EXISTS `review_items` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `kind` TEXT NOT NULL,
                    `primaryTxId` INTEGER NOT NULL, `otherTxId` INTEGER, `evidenceId` INTEGER,
                    `reason` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `status` TEXT NOT NULL,
                    `resolvedAt` INTEGER,
                    FOREIGN KEY(`primaryTxId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE ,
                    FOREIGN KEY(`otherTxId`) REFERENCES `transactions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )""")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_review_items_primaryTxId` ON `review_items` (`primaryTxId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_review_items_otherTxId` ON `review_items` (`otherTxId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_review_items_status` ON `review_items` (`status`)")
            }
        }

        /** v4.7：APP 操作日志。只建新表，不动账目、证据和待确认事项。 */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS `app_operation_logs` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `at` INTEGER NOT NULL,
                    `level` TEXT NOT NULL, `module` TEXT NOT NULL, `event` TEXT NOT NULL,
                    `result` TEXT NOT NULL, `transactionId` INTEGER, `eventDigest` TEXT,
                    `detail` TEXT NOT NULL, `exception` TEXT
                )""")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_app_operation_logs_at` ON `app_operation_logs` (`at`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_app_operation_logs_event` ON `app_operation_logs` (`event`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_app_operation_logs_module` ON `app_operation_logs` (`module`)")
            }
        }

        fun get(context: Context): AppDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "accountbook.db"
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
                .build()
                .also { INSTANCE = it }
        }
    }
}
