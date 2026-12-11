package com.qinkun.accountbook

import androidx.room.Room
import com.qinkun.accountbook.data.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** v4 → v5：只新增 app_operation_logs，已有账目、采集日志、证据、待确认事项一条都不能少。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class OperationLogMigrationTest {
    private lateinit var db: AppDatabase
    private lateinit var file: File

    private fun build() = Room.databaseBuilder(
        RuntimeEnvironment.getApplication(), AppDatabase::class.java, file.absolutePath
    ).addMigrations(
        AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3,
        AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5,
    ).build()

    @Before fun setup() {
        file = File("build/synthetic-migration", "oplog-${System.nanoTime()}.sqlite").absoluteFile
        file.parentFile!!.mkdirs()
        db = build()
    }

    @After fun close() { runCatching { db.close() } }

    @Test fun migrationFromVersion4KeepsAllBusinessData() = runBlocking {
        val txId = db.txDao().insertIfNewOutcome(
            Transaction(amountCents = 2800, type = TxType.EXPENSE, merchant = "天外山",
                sourceApp = "支付宝", occurredAt = 1_765_377_293_134, rawText = "支付成功"),
            eventId = "page-1", channel = CaptureChannel.ALIPAY_RESULT_PAGE, now = 1,
        ).id
        db.logDao().insert(CaptureLog(at = 5, sourceApp = "支付宝", title = "交易提醒",
            text = "合成", success = true, reason = "支出 ¥28.00", amountCents = 2800))
        val evidence = db.txDao().evidenceFor(txId).size
        assertTrue(evidence >= 1)

        // 退回 v4：去掉 v5 新表，版本号写回 4
        db.openHelper.writableDatabase.apply {
            execSQL("DROP TABLE IF EXISTS app_operation_logs")
            execSQL("PRAGMA user_version = 4")
        }
        db.close()

        db = build()
        assertEquals(5, db.openHelper.writableDatabase.version)
        assertEquals(txId, db.txDao().allOnce().single().id)
        assertEquals(evidence, db.txDao().evidenceFor(txId).size)
        assertEquals(1, db.logDao().recent(10).first().size)
        assertEquals(0, db.opLogDao().count())
    }

    @Test fun operationLogsAreNewestFirstAndPrunable() = runBlocking {
        val dao = db.opLogDao()
        dao.insert(AppOperationLog(at = 100, level = "INFO", module = "APP", event = "OLD", result = "SUCCESS"))
        dao.insert(AppOperationLog(at = 200, level = "ERROR", module = "NOTIFY", event = "NEW", result = "FAILED"))
        assertEquals(listOf("NEW", "OLD"), dao.recent(10).first().map { it.event })
        assertEquals(1, dao.byLevel("ERROR", 10).first().size)
        assertEquals(1, dao.prune(before = 150))
        assertEquals(listOf("NEW"), dao.recentOnce(10).map { it.event })
        assertEquals(1, dao.clear())
    }

    @Test fun operationLogSurvivesTwoReopens() = runBlocking {
        db.opLogDao().insert(AppOperationLog(at = 300, level = "INFO", module = "UI",
            event = "MANUAL_ADD", result = "SUCCESS", transactionId = 42, detail = """{"a":1}"""))
        db.close(); db = build(); db.close(); db = build()
        val row = db.opLogDao().recentOnce(10).single()
        assertEquals("MANUAL_ADD", row.event)
        assertEquals(42L, row.transactionId)
        assertEquals("""{"a":1}""", row.detail)
    }
}
