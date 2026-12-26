package com.qinkun.accountbook

import androidx.room.Room
import com.qinkun.accountbook.data.AppDatabase
import com.qinkun.accountbook.data.CaptureChannel
import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TxType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Regression coverage for the two audit P1 duplicate-swallow paths. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class P1DedupSwallowTest {
    private lateinit var db: AppDatabase
    private val base = 1_800_000_000_000L

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build()
    }

    @After fun close() = db.close()

    private suspend fun save(
        tx: Transaction,
        event: String,
        kind: String,
    ) = db.txDao().insertIfNewOutcome(tx, eventId = event, sourceKind = kind, now = tx.occurredAt)

    @Test fun differentAmountNotificationsStaySeparate() = runBlocking {
        save(Transaction(amountCents = 1200L, type = TxType.EXPENSE, merchant = "同一家店", sourceApp = "美团",
            occurredAt = base, rawText = "交易提醒 支出12.00元"), "notice-12", CaptureChannel.GENERIC_NOTIFICATION)
        save(Transaction(amountCents = 1800L, type = TxType.EXPENSE, merchant = "同一家店", sourceApp = "美团",
            occurredAt = base + 1_000L, rawText = "交易提醒 支出18.00元"), "notice-18", CaptureChannel.GENERIC_NOTIFICATION)

        val rows = db.txDao().allOnce()
        assertEquals(2, rows.size)
        assertEquals(listOf(1200L, 1800L), rows.map { it.amountCents }.sorted())
    }

    @Test fun crossSessionTemplateWithoutOrderOrPaymentTimeIsInserted() = runBlocking {
        val first = Transaction(amountCents = 2600L, type = TxType.EXPENSE, merchant = "模板商户", sourceApp = "美团",
            occurredAt = base, rawText = "支付成功 / ¥26.00 / 模板商户 / 完成")
        val second = first.copy(occurredAt = base + 60 * 60_000L)
        save(first, "page-session-1", CaptureChannel.GENERIC_PAGE)
        val outcome = save(second, "page-session-2", CaptureChannel.GENERIC_PAGE)

        assertTrue(outcome.inserted)
        assertEquals(2, db.txDao().allOnce().size)
    }

    @Test fun sameSessionReplayWithSameEventIsStillSkipped() = runBlocking {
        val tx = Transaction(amountCents = 4200L, type = TxType.EXPENSE, merchant = "同一家店", sourceApp = "美团",
            occurredAt = base, rawText = "支付成功 / ¥42.00 / 同一家店 / 完成")
        save(tx, "same-page-event", CaptureChannel.GENERIC_PAGE)
        val replay = save(tx.copy(rawText = tx.rawText + " / 回首页"), "same-page-event", CaptureChannel.GENERIC_PAGE)

        assertFalse(replay.inserted)
        assertEquals(1, db.txDao().allOnce().size)
    }
}
