package com.qinkun.accountbook

import androidx.room.Room
import com.qinkun.accountbook.data.*
import com.qinkun.accountbook.service.TransactionParser
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.Ignore
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class AlipayDualChannelRoomTest {
    private lateinit var db: AppDatabase
    private val reminder = CaptureChannel.ALIPAY_TRADE_NOTIFICATION
    private val page = CaptureChannel.ALIPAY_RESULT_PAGE
    private val progress = CaptureChannel.ALIPAY_AUTOPAY_SUCCESS_NOTIFICATION
    private val first = Transaction(amountCents = 2345, type = TxType.EXPENSE,
        sourceApp = "支付宝", merchant = "支付宝", occurredAt = 1_000_000, rawText = "交易提醒 你有一笔23.45元的支出")
    @Before fun setup() { db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build() }
    @After fun close() { db.close() }
    private suspend fun save(event: String?, channel: CaptureChannel?, tx: Transaction = first): Long =
        db.txDao().insertIfNew(tx, eventId = event, channel = channel)
    private suspend fun rows(n: Int) = assertEquals(n, db.txDao().allOnce().size)

    @Test fun phoneEvidenceA_mergesNotificationAndDelayedResultPageKeepingMerchant() = runBlocking {
        val notification = TransactionParser.parse(
            "com.eg.android.AlipayGphone", "交易提醒",
            listOf("你有一笔28.00元的支出，点击领1元话费券。"))!!
        val pageResult = TransactionParser.parse(
            "com.eg.android.AlipayGphone", "支付宝 付款页",
            listOf("支付成功￥28.00", "支付成功", "28.00", "天外山", "付款方式", "账户余额"))!!
        save("A-notification", reminder, Transaction(amountCents = notification.amountCents, type = notification.type,
            merchant = notification.merchant, sourceApp = notification.sourceApp,
            occurredAt = 1_765_377_291_778, rawText = notification.rawText))
        save("A-page", page, Transaction(amountCents = pageResult.amountCents, type = pageResult.type,
            merchant = "天外山", sourceApp = pageResult.sourceApp,
            occurredAt = 1_765_377_293_134, rawText = pageResult.rawText))
        rows(1)
        assertEquals("天外山", db.txDao().allOnce().single().merchant)
    }

    @Test fun phoneEvidenceB_autopayAndTradeReminderAreOneExpense() = runBlocking {
        val autopay = TransactionParser.parse(
            "com.eg.android.AlipayGphone", "自动缴费进度通知",
            listOf("你的成都市自来水有限责任公司（户号：SYNTHETIC）水费自动缴费扣款成功（金额19.72元），已发送机构处理，预计次日24点前到账"))!!
        val reminderTx = TransactionParser.parse(
            "com.eg.android.AlipayGphone", "交易提醒",
            listOf("你有一笔19.72元的支出，点此查看详情。"))!!
        assertEquals(TxType.EXPENSE, autopay.type)
        save("B-auto", progress, Transaction(amountCents = autopay.amountCents, type = autopay.type,
            merchant = autopay.merchant, sourceApp = autopay.sourceApp,
            occurredAt = 1_765_429_241_710, rawText = autopay.rawText))
        save("B-reminder", reminder, Transaction(amountCents = reminderTx.amountCents, type = reminderTx.type,
            merchant = reminderTx.merchant, sourceApp = reminderTx.sourceApp,
            occurredAt = 1_765_429_241_735, rawText = reminderTx.rawText))
        rows(1)
        assertEquals(TxType.EXPENSE, db.txDao().allOnce().single().type)
    }

    @Test fun phoneEvidenceC_pageWithoutNotificationStillRecords() = runBlocking {
        save("C-page", page, first.copy(amountCents = 11400, merchant = "天外山",
            occurredAt = 1_764_965_662_000L))
        rows(1)
    }

    @Test fun notificationAndPageMergeInBothArrivalOrdersAtInclusiveTwoSeconds() = runBlocking {
        for ((a, b) in listOf(reminder to page, page to reminder)) {
            val at = if (a == reminder) 1_000_000L else 2_000_000L
            save("first-$a", a, first.copy(occurredAt = at))
            assertEquals(-1L, save("second-$b", b, first.copy(occurredAt = at + 2000)))
        }
        rows(2)
    }
    @Test fun progressAndReminderMergeInBothArrivalOrdersAt25Millis() = runBlocking {
        for ((a, b) in listOf(progress to reminder, reminder to progress)) {
            val at = if (a == progress) 1_000_000L else 2_000_000L
            save("first-$a", a, first.copy(occurredAt = at))
            assertEquals(-1L, save("second-$b", b, first.copy(occurredAt = at + 25)))
        }
        rows(2)
    }
    @Test fun sameChannelIndependentEventsNeverMergeByAmount() = runBlocking {
        for ((i, channel) in listOf(reminder, page, progress).withIndex()) {
            save("$i-a", channel, first.copy(occurredAt = 1_000_000L + i * 10_000))
            save("$i-b", channel, first.copy(occurredAt = 1_000_001L + i * 10_000))
        }
        rows(6)
    }
    @Test fun twoSuccessiveSameAmountPairsProduceTwoRows() = runBlocking {
        save("n1", reminder)
        save("p1", page, first.copy(occurredAt = 1_000_025))
        save("n2", reminder, first.copy(occurredAt = 1_000_050))
        save("p2", page, first.copy(occurredAt = 1_000_075))
        rows(2)
        assertTrue(db.txDao().allOnce().all { db.txDao().channelIdentities(it.id).size == 2 })
    }
    @Test fun allThreeChannelsChainStopsAtTwoEvidenceChannels() = runBlocking {
        save("n1", reminder); save("p1", page); save("a1", progress)
        rows(2)
        // 同一时刻再来三路同额事件：a2 与 a1 同通道不能合并；n2、p2 各有多个可配对的候选，
        // 无法判断属于哪一笔，宁可多记（用户可删）也不吞掉真实付款。
        save("a2", progress); save("n2", reminder); save("p2", page)
        rows(5)
    }
    @Test fun ambiguousCandidatesStaySeparateAndPersistDiagnostic() = runBlocking {
        save("n1", reminder); save("n2", reminder, first.copy(occurredAt = 1_000_010))
        save("p1", page, first.copy(occurredAt = 1_000_025)); rows(3)
        db.openHelper.writableDatabase.query("SELECT reason FROM capture_logs WHERE reason LIKE '%ambiguous%'").use {
            assertTrue("Ambiguity must be observable in persisted diagnostics", it.moveToFirst())
        }
    }
    @Test fun differentRealMerchantsDoNotMerge() = runBlocking {
        save("n1", reminder, first.copy(merchant = "合成面馆"))
        save("p1", page, first.copy(merchant = "合成书店")); rows(2)
    }
    @Test fun differentExplicitOrdersDoNotMerge() = runBlocking {
        save("n1", reminder, first.copy(rawText = "订单号 SYNTHETIC0001"))
        save("p1", page, first.copy(rawText = "订单号 SYNTHETIC0002")); rows(2)
    }
    @Test fun conflictingOrderListCannotFallBackToAmount() = runBlocking {
        save("n1", reminder, first.copy(rawText = "订单号 SYNTHETIC0001 / 订单号 SYNTHETIC0002"))
        save("p1", page); rows(2)
    }
    @Test fun explicitOrderCannotOverrideAlipayChannelTimeWindow() = runBlocking {
        save("n1", reminder, first.copy(rawText = "订单号 SYNTHETIC0001"))
        save("p1", page, first.copy(occurredAt = 1_002_001, rawText = "订单号 SYNTHETIC0001"))
        rows(2)
    }
    @Test fun differentDirectionDoesNotMerge() = runBlocking {
        save("n1", reminder); save("p1", page, first.copy(type = TxType.INCOME)); rows(2)
    }
    @Test fun differentSourceDoesNotMerge() = runBlocking {
        save("n1", reminder); save("p1", page, first.copy(sourceApp = "微信")); rows(2)
    }
    @Test fun differentAmountDoesNotMerge() = runBlocking {
        save("n1", reminder); save("p1", page, first.copy(amountCents = 2346)); rows(2)
    }
    @Test fun beyondWindowInEitherTemporalDirectionDoesNotMerge() = runBlocking {
        save("n1", reminder)
        save("p1", page, first.copy(occurredAt = 1_002_001))
        save("p2", page, first.copy(occurredAt = 997_999)); rows(3)
    }
    @Test fun threeChannelChainCannotExtendOverallWindow() = runBlocking {
        save("n1", reminder); save("p1", page, first.copy(occurredAt = 1_002_000))
        save("a1", progress, first.copy(occurredAt = 1_004_000)); rows(2)
    }
    @Test fun earlierArrivingThirdChannelAlsoRespectsAllObservationTimes() = runBlocking {
        save("n1", reminder); save("p1", page, first.copy(occurredAt = 1_002_000))
        save("a1", progress, first.copy(occurredAt = 999_999)); rows(2)
    }
    @Test fun absentEventOrChannelNeverEnablesHeuristicAndSingleChannelsSurvive() = runBlocking {
        save("n1", reminder)
        save(null, page); save("p1", null)
        save("p2", page, first.copy(occurredAt = 2_000_000))
        save("a1", progress, first.copy(occurredAt = 3_000_000)); rows(5)
    }
    @Test fun explicitOrderWinsOverNearbyHeuristicCandidates() = runBlocking {
        save("n1", reminder, first.copy(rawText = "订单号 SYNTHETIC0001", occurredAt = 100_000))
        save("n2", reminder)
        save("p1", page, first.copy(rawText = "订单号 SYNTHETIC0001")); rows(3)
        val target = db.txDao().allOnce().first { it.occurredAt == 100_000L }
        assertEquals(1, db.txDao().channelIdentities(target.id).size)
    }
    @Test fun explicitOrderCannotAttachTwoIndependentEventsOfSameChannel() = runBlocking {
        val order = first.copy(rawText = "订单号 SYNTHETIC0001")
        save("n1", reminder, order); save("n2", reminder, order); rows(2)
    }
    @Test fun mergeRetainsEntireRawEvidenceAndUserCategory() = runBlocking {
        val raw1 = "提醒" + "甲".repeat(1200)
        val raw2 = "付款页面" + "乙".repeat(1200)
        val id = save("n1", reminder, first.copy(rawText = raw1))
        db.txDao().update(db.txDao().byId(id)!!.copy(category = "用户自定义", note = "用户备注"))
        save("p1", page, first.copy(merchant = "合成面馆", category = "餐饮", rawText = raw2))
        val pair = db.txDao().allOnce().single()
        assertEquals("用户自定义", pair.category)
        assertTrue(pair.note.contains("用户备注"))
        assertTrue(pair.rawText.contains(raw1)); assertTrue(pair.rawText.contains(raw2))
        db.txDao().update(pair.copy(category = "其他", note = "用户改成其他"))
        save("p1", page, first.copy(merchant = "合成面馆", category = "餐饮", rawText = "页面重绘新证据"))
        val row = db.txDao().allOnce().single()
        assertEquals("其他", row.category)
        assertTrue(row.note.contains("用户改成其他"))
        assertTrue(row.rawText.contains(raw1)); assertTrue(row.rawText.contains(raw2))
        assertTrue(row.rawText.contains("页面重绘新证据"))
    }
    @Test fun replaysAfterCloseAndReopenRemainIdempotent() = runBlocking {
        db.close()
        val file = File("build/synthetic-dual-channel", "reopen-${System.nanoTime()}.sqlite").absoluteFile
        file.parentFile!!.mkdirs()
        fun open() = Room.databaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java, file.absolutePath).build()
        db = open()
        save("n1", reminder); save("p1", page); save("a1", progress); rows(2)
        db.close(); db = open()
        for ((event, channel) in listOf("n1" to reminder, "p1" to page, "a1" to progress)) {
            assertEquals(-1L, save(event, channel, first.copy(rawText = "重启后的回调", occurredAt = 9_000_000)))
        }
        rows(2)
        save("n2", reminder); rows(2)
    }
    @Test fun concurrentCrossChannelCapturesAndReplaysAreAtomic() = runBlocking {
        coroutineScope { (1..12).map { index -> async(Dispatchers.IO) {
            if (index % 2 == 0) save("n1", reminder) else save("p1", page)
        } }.awaitAll() }
        rows(1)
        assertEquals(2, db.txDao().channelIdentities(db.txDao().allOnce().single().id).size)
    }
    @Test fun channelAliasFailureRollsBackInsertAndRetryWorks() = runBlocking {
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER channel_failure BEFORE INSERT ON capture_identities WHEN NEW.identity LIKE 'channel:%' BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END")
        assertTrue(runCatching { save("n1", reminder) }.isFailure); rows(0)
        sql.query("SELECT COUNT(*) FROM capture_identities").use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        sql.execSQL("DROP TRIGGER channel_failure")
        assertTrue(save("n1", reminder) > 0); save("p1", page); rows(1)
    }
    @Test fun channelAliasFailureRollsBackMergeAndRetryWorks() = runBlocking {
        save("n1", reminder)
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER channel_failure BEFORE INSERT ON capture_identities WHEN NEW.identity LIKE 'channel:%' BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END")
        assertTrue(runCatching { save("p1", page, first.copy(rawText = "新页面原文")) }.isFailure)
        assertEquals(first.rawText, db.txDao().allOnce().single().rawText)
        assertEquals(1, db.txDao().channelIdentities(db.txDao().allOnce().single().id).size)
        sql.execSQL("DROP TRIGGER channel_failure")
        assertEquals(-1L, save("p1", page, first.copy(rawText = "新页面原文"))); rows(1)
        assertTrue(db.txDao().allOnce().single().rawText.contains("新页面原文"))
    }
}
