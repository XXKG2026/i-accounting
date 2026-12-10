package com.qinkun.accountbook

import androidx.room.Room
import com.qinkun.accountbook.data.*
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class TransactionIdentityTest {
    private lateinit var db: AppDatabase
    private val first = Transaction(amountCents = 2800, type = TxType.EXPENSE,
        merchant = "合成商户", sourceApp = "美团", occurredAt = 1_000_000L)
    @Before fun setup() { db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build() }
    @After fun close() { db.close() }

    @Test fun blankRawIsNotAnIdentity() = runBlocking {
        db.txDao().insertIfNew(first)
        db.txDao().insertIfNew(first.copy(merchant = "其他商户", occurredAt = 1_001_000L))
        assertEquals(2, db.txDao().allOnce().size)
    }
    @Test fun identicalTextWithoutEventEvidenceDoesNotSwallowAnotherPayment() = runBlocking {
        db.txDao().insertIfNew(first.copy(rawText = "支付成功28元"))
        db.txDao().insertIfNew(first.copy(rawText = "支付成功28元", occurredAt = 1_020_000L))
        assertEquals(2, db.txDao().allOnce().size)
    }
    @Test fun sameTextWithDifferentDirectionOrSourceRemainsIndependent() = runBlocking {
        db.txDao().insertIfNew(first.copy(rawText = "合成原文"))
        db.txDao().insertIfNew(first.copy(rawText = "合成原文", type = TxType.INCOME))
        db.txDao().insertIfNew(first.copy(rawText = "合成原文", sourceApp = "支付宝"))
        assertEquals(3, db.txDao().allOnce().size)
    }
    @Test fun identicalMerchantAndPlaceholderAreNotOrderEvidence() = runBlocking {
        for (merchant in listOf("合成商户", "美团")) {
            db.txDao().insertIfNew(first.copy(merchant = merchant, rawText = "合成回执$merchant"))
            db.txDao().insertIfNew(first.copy(merchant = merchant, rawText = "合成页面$merchant", occurredAt = 1_020_000L))
        }
        assertEquals(4, db.txDao().allOnce().size)
    }
    @Test fun eventIdentityIsDurableAcrossDaoInstancesAndRawChanges() = runBlocking {
        assertTrue(db.txDao().insertIfNew(first, eventId = "event-A") > 0)
        assertEquals(-1L, db.txDao().insertIfNew(first.copy(rawText = "重绘后的原文"), eventId = "event-A"))
        assertTrue(db.txDao().insertIfNew(first, eventId = "event-B") > 0)
        assertEquals(2, db.txDao().allOnce().size)
    }
    @Test fun eventIdentityDoesNotCrossSourceDirectionOrAmount() = runBlocking {
        val dao = db.txDao()
        dao.insertIfNew(first, eventId = "event-A")
        dao.insertIfNew(first.copy(type = TxType.INCOME), eventId = "event-A")
        dao.insertIfNew(first.copy(sourceApp = "支付宝"), eventId = "event-A")
        dao.insertIfNew(first.copy(amountCents = 2900), eventId = "event-A")
        assertEquals(4, dao.allOnce().size)
    }
    @Test fun concurrentEventReplaysAreAtomic() = runBlocking {
        coroutineScope {
            (1..12).map { async(Dispatchers.IO) { db.txDao().insertIfNew(first, eventId = "concurrent-event") } }.awaitAll()
        }
        assertEquals(1, db.txDao().allOnce().size)
    }
    @Test fun failedWriteDoesNotRegisterEventAndCanRetry() = runBlocking {
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER synthetic_failure BEFORE INSERT ON transactions BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END")
        val failed = runCatching { db.txDao().insertIfNew(first, eventId = "retry-event") }
        assertTrue(failed.isFailure)
        sql.execSQL("DROP TRIGGER synthetic_failure")
        assertTrue(db.txDao().insertIfNew(first, eventId = "retry-event") > 0)
        assertEquals(1, db.txDao().allOnce().size)
    }
    @Test fun identityFailureRollsBackBusinessInsertAsWell() = runBlocking {
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER synthetic_failure BEFORE INSERT ON capture_identities BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END")
        assertTrue(runCatching { db.txDao().insertIfNew(first, eventId = "retry-event") }.isFailure)
        assertTrue(db.txDao().allOnce().isEmpty())
        sql.execSQL("DROP TRIGGER synthetic_failure")
        assertTrue(db.txDao().insertIfNew(first, eventId = "retry-event") > 0)
        assertEquals(1, db.txDao().allOnce().size)
    }
    @Test fun explicitOrderMergesAndRegistersBothEventAliases() = runBlocking {
        val dao = db.txDao()
        val order = first.copy(rawText = "订单号 SYNTHETIC0001")
        dao.insertIfNew(order, eventId = "notice-event")
        assertEquals(-1L, dao.insertIfNew(order.copy(occurredAt = 90_000_000L, note = "支付方式"), eventId = "page-event"))
        assertEquals(-1L, dao.insertIfNew(order.copy(rawText = "无订单号的重绘"), eventId = "page-event"))
        assertEquals(1, dao.allOnce().size)
    }
    @Test fun explicitProviderOrderMergesInBothArrivalOrders() = runBlocking {
        for (index in 0..1) {
            val order = "支付宝交易号 SYNTHETIC000$index"
            val platform = first.copy(rawText = order)
            val channel = first.copy(sourceApp = "支付宝", rawText = order)
            val pair = if (index == 0) listOf(platform, channel) else listOf(channel, platform)
            assertTrue(db.txDao().insertIfNew(pair[0]) > 0)
            assertEquals(-1L, db.txDao().insertIfNew(pair[1]))
        }
        assertEquals(2, db.txDao().allOnce().size)
    }

    @Test fun conflictingOrderAliasesMustNotSilentlyChooseOneExistingRow() = runBlocking {
        val dao = db.txDao()
        dao.insertIfNew(first.copy(rawText = "订单号 SYNTHETIC0001"))
        dao.insertIfNew(first.copy(rawText = "支付宝交易号 SYNTHETIC0002"))
        val conflicting = first.copy(rawText = "订单号 SYNTHETIC0001 / 支付宝交易号 SYNTHETIC0002")
        assertTrue(dao.insertIfNew(conflicting, eventId = "conflicting-event") > 0)
        assertEquals(3, dao.allOnce().size)
    }

    @Test fun replayCanRegisterLateOrderEvidenceWithoutInsertingAgain() = runBlocking {
        val dao = db.txDao()
        dao.insertIfNew(first, eventId = "event-A")
        assertEquals(-1L, dao.insertIfNew(first.copy(rawText = "订单号 SYNTHETIC0001"), eventId = "event-A"))
        assertEquals(-1L, dao.insertIfNew(first.copy(rawText = "订单号 SYNTHETIC0001"), eventId = "event-B"))
        assertEquals(1, dao.allOnce().size)
    }

    @Test fun sharedLocalOrderCannotOverrideConflictingPaymentProviderId() = runBlocking {
        val a = first.copy(rawText = "订单号 SYNTHETIC0001 / 支付宝交易号 SYNTHETIC0002")
        val b = first.copy(rawText = "订单号 SYNTHETIC0001 / 支付宝交易号 SYNTHETIC0003")
        assertTrue(db.txDao().insertIfNew(a, eventId = "event-A") > 0)
        assertTrue(db.txDao().insertIfNew(b, eventId = "event-B") > 0)
        assertEquals(2, db.txDao().allOnce().size)
    }

    @Test fun reusedEventWithExplicitlyDifferentOrderDoesNotSwallowNewPaymentOrItsReplays() = runBlocking {
        val a = first.copy(rawText = "订单号 SYNTHETIC0001")
        val b = first.copy(rawText = "订单号 SYNTHETIC0002")
        assertTrue(db.txDao().insertIfNew(a, eventId = "reused-event") > 0)
        assertTrue(db.txDao().insertIfNew(b, eventId = "reused-event") > 0)
        assertEquals(-1L, db.txDao().insertIfNew(b, eventId = "reused-event"))
        assertEquals(2, db.txDao().allOnce().size)
    }

    @Test fun lateOrderCanReconcileTwoAlreadyCommittedCapturesAtomically() = runBlocking {
        val dao = db.txDao()
        dao.insertIfNew(first, eventId = "event-A")
        dao.insertIfNew(first.copy(rawText = "订单号 SYNTHETIC0001", note = "支付方式"), eventId = "event-B")
        assertEquals(2, dao.allOnce().size)
        assertEquals(-1L, dao.insertIfNew(first.copy(rawText = "订单号 SYNTHETIC0001"), eventId = "event-A"))
        assertEquals(1, dao.allOnce().size)
        assertEquals("支付方式", dao.allOnce().single().note)
        assertEquals(-1L, dao.insertIfNew(first, eventId = "event-A"))
        assertEquals(-1L, dao.insertIfNew(first, eventId = "event-B"))
    }

}
