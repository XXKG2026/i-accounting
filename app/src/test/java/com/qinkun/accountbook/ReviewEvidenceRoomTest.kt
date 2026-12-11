package com.qinkun.accountbook

import androidx.room.Room
import com.qinkun.accountbook.data.*
import com.qinkun.accountbook.ui.healthChecks
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** v4.6：采集证据、疑似重复、自动合并拆分、手动合并、迁移。全部走真实 Room。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class ReviewEvidenceRoomTest {
    private lateinit var db: AppDatabase
    private val dao get() = db.txDao()
    private val reminder = CaptureChannel.ALIPAY_TRADE_NOTIFICATION
    private val page = CaptureChannel.ALIPAY_RESULT_PAGE
    private val notice = Transaction(amountCents = 2800, type = TxType.EXPENSE, category = "经营",
        merchant = "支付宝（未识别商户）", sourceApp = "支付宝", occurredAt = 1_765_377_291_805,
        rawText = "交易提醒 / 你有一笔28.00元的支出")
    private val pageTx = notice.copy(merchant = "天外山", occurredAt = 1_765_377_293_134,
        note = "扫码/付款码 · 账户余额", rawText = "[支付宝 付款页] 支付成功￥28.00 / 天外山 / 完成")

    @Before fun setup() { db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build() }
    @After fun close() { db.close() }

    private suspend fun save(event: String?, channel: CaptureChannel?, tx: Transaction) =
        dao.insertIfNew(tx, eventId = event, channel = channel, now = 9_000_000)
    private suspend fun rows() = dao.allOnce()
    private suspend fun open() = dao.openReviews().first()
    private fun auditTitles(): List<String> = db.openHelper.writableDatabase
        .query("SELECT title FROM capture_logs WHERE sourceApp = '手动操作'").use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }

    @Test fun autoMergeRecordsBothEvidenceAndAReviewableMerge() = runBlocking {
        val id = save("A-notice", reminder, notice)
        assertEquals(-1L, save("A-page", page, pageTx))
        assertEquals(1, rows().size)
        val ev = dao.evidenceFor(id)
        assertEquals(listOf(CaptureEvidence.INSERTED, CaptureEvidence.MERGED), ev.map { it.decision })
        assertTrue(ev[1].reason, ev[1].reason.contains("相隔 1329 毫秒"))
        val review = open().single()
        assertEquals(ReviewItem.AUTO_MERGED, review.kind)
        assertEquals(ev[1].id, review.evidenceId)
        // 自动合并不算「疑似重复」，首页不提醒
        assertEquals(0, dao.openSuspectCount().first())
    }

    @Test fun splittingRestoresTwoRowsAndKeepsReplaysOnTheirOwnRow() = runBlocking {
        val id = save("A-notice", reminder, notice)
        save("A-page", page, pageTx)
        val newId = dao.splitAutoMerge(open().single().id, now = 9_100_000)!!
        val all = rows().associateBy { it.id }
        assertEquals(2, all.size)
        assertEquals("支付宝（未识别商户）", all.getValue(id).merchant)
        assertFalse(all.getValue(id).rawText.contains("天外山"))
        assertEquals("天外山", all.getValue(newId).merchant)
        assertEquals(pageTx.occurredAt, all.getValue(newId).occurredAt)
        assertEquals(CaptureEvidence.SPLIT, dao.evidenceFor(newId).single().decision)
        assertTrue(open().isEmpty())
        assertTrue(auditTitles().any { it.startsWith("手动拆分") })
        // 页面同一事件的重放回调：落到拆出来的那笔，不会并回原账，也不会新增
        assertEquals(-1L, save("A-page", page, pageTx.copy(rawText = "重绘")))
        assertEquals(2, rows().size)
        assertTrue(rows().first { it.id == newId }.rawText.contains("重绘"))
        assertFalse(rows().first { it.id == id }.rawText.contains("重绘"))
    }

    @Test fun samePageSeenAgainAfterLeavingBecomesASuspectNotASilentDuplicate() = runBlocking {
        save("page-visit-1", page, pageTx)
        save("page-visit-2", page, pageTx.copy(occurredAt = pageTx.occurredAt + 40_000))
        assertEquals(2, rows().size)
        val suspect = open().single()
        assertEquals(ReviewItem.SUSPECT_DUPLICATE, suspect.kind)
        assertTrue(suspect.reason.contains("相隔 40 秒"))
        assertEquals(1, dao.openSuspectCount().first())
    }

    @Test fun confirmingSameMergesIntoEarlierRowAndMovesIdentities() = runBlocking {
        val first = save("page-visit-1", page, pageTx)
        save("page-visit-2", page, pageTx.copy(occurredAt = pageTx.occurredAt + 40_000))
        assertEquals(first, dao.mergeSuspect(open().single().id, now = 9_200_000))
        assertEquals(listOf(first), rows().map { it.id })
        assertEquals(2, dao.evidenceFor(first).size)
        assertTrue(open().isEmpty())
        assertTrue(auditTitles().any { it.startsWith("手动合并") })
        assertEquals(-1L, save("page-visit-2", page, pageTx.copy(occurredAt = pageTx.occurredAt + 40_000)))
        assertEquals(1, rows().size)
    }

    @Test fun confirmingTwoPaymentsKeepsBothAndClearsTheBanner() = runBlocking {
        save("p1", page, pageTx)
        save("p2", page, pageTx.copy(occurredAt = pageTx.occurredAt + 30_000))
        assertTrue(dao.resolveReview(open().single().id, ReviewItem.KEPT_BOTH))
        assertEquals(2, rows().size)
        assertEquals(0, dao.openSuspectCount().first())
    }

    @Test fun secondChannelArrivingOutsideMergeWindowIsSuspected() = runBlocking {
        save("n", reminder, notice)
        save("p", page, pageTx.copy(occurredAt = notice.occurredAt + 10_000))
        assertEquals(2, rows().size)
        assertEquals(ReviewItem.SUSPECT_DUPLICATE, open().single().kind)
    }

    @Test fun ambiguousCandidatesEachBecomeSuspects() = runBlocking {
        save("n1", reminder, notice)
        save("n2", reminder, notice.copy(occurredAt = notice.occurredAt + 10))
        open().forEach { dao.resolveReview(it.id, ReviewItem.KEPT_BOTH) }
        save("p1", page, pageTx.copy(occurredAt = notice.occurredAt + 25))
        assertEquals(3, rows().size)
        assertEquals(2, open().count { it.kind == ReviewItem.SUSPECT_DUPLICATE })
    }

    @Test fun suspectsAreCappedPerCapture() = runBlocking {
        for (i in 0 until 6) save("p$i", page, pageTx.copy(occurredAt = pageTx.occurredAt + i * 1_000L))
        val perNewRow = open().groupBy { it.otherTxId }.values.maxOf { it.size }
        assertTrue(perNewRow <= CaptureChannel.MAX_SUSPECTS)
    }

    @Test fun explicitOrderMergeIsNotPutUpForReview() = runBlocking {
        val id = save("n", reminder, notice.copy(rawText = "支付宝交易号 2026121122001400001"))
        save("p", page, pageTx.copy(rawText = "支付宝交易号 2026121122001400001"))
        assertEquals(1, rows().size)
        assertTrue(dao.evidenceFor(id).last().reason.contains("订单号一致"))
        assertTrue(open().isEmpty())
    }

    @Test fun deletingTheDuplicateResolvesItsSuspect() = runBlocking {
        save("p1", page, pageTx)
        val second = save("p2", page, pageTx.copy(occurredAt = pageTx.occurredAt + 30_000))
        dao.deleteById(second)
        assertTrue(open().isEmpty())
        assertTrue(dao.evidenceFor(second).isEmpty())
    }

    @Test fun capturesWithoutEventIdentityAndManualEntriesNeverCreateSuspects() = runBlocking {
        save(null, null, pageTx)
        save(null, null, pageTx.copy(occurredAt = pageTx.occurredAt + 1_000))
        dao.insert(pageTx.copy(sourceApp = "手动", occurredAt = pageTx.occurredAt + 2_000))
        save("p", page, pageTx.copy(occurredAt = pageTx.occurredAt + 3_000))
        // 只有带事件身份的那次会去找疑似；手动那笔不算候选
        assertTrue(open().all { r -> rows().first { it.id == r.primaryTxId }.sourceApp != "手动" })
        assertTrue(open().all { it.otherTxId == rows().maxOf { r -> r.id } })
    }

    @Test fun splitIsRefusedTwiceAndForUnknownItems() = runBlocking {
        save("A-notice", reminder, notice)
        save("A-page", page, pageTx)
        val review = open().single().id
        assertNotNull(dao.splitAutoMerge(review))
        assertNull(dao.splitAutoMerge(review))
        assertNull(dao.mergeSuspect(review))
        assertNull(dao.splitAutoMerge(12345))
        assertEquals(2, rows().size)
    }

    @Test fun migrationFromVersion3KeepsLedgerAndAddsTables() = runBlocking {
        db.close()
        val file = File("build/synthetic-migration", "v3-${System.nanoTime()}.sqlite").absoluteFile
        file.parentFile!!.mkdirs()
        fun build() = Room.databaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java, file.absolutePath)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5).build()
        db = build()
        val kept = dao.insert(notice)
        // 退回 v3：删掉 v4 新表，版本号写回 3
        db.openHelper.writableDatabase.apply {
            execSQL("DROP TABLE review_items"); execSQL("DROP TABLE capture_evidence"); execSQL("PRAGMA user_version = 3")
        }
        db.close()
        db = build()
        assertEquals(kept, rows().single().id)
        save("after-notice", reminder, notice)
        assertEquals(-1L, save("after-migration", page, pageTx))
        assertEquals(2, rows().size)
        assertEquals(1, open().count { it.kind == ReviewItem.AUTO_MERGED })
    }

    @Test fun replayBeforeSplitDoesNotLoseTheRedrawnMerchantOrText() = runBlocking {
        val id = save("A-notice", reminder, notice)
        save("A-page", page, pageTx)
        // 页面重绘：同一事件补上真商户和更多原文
        assertEquals(-1L, save("A-page", page, pageTx.copy(
            merchant = "天外山", rawText = "[支付宝 付款页] 支付成功￥28.00 / 天外山 / 完成 / 订单详情")))
        val newId = dao.splitAutoMerge(open().single().id, now = 9_300_000)!!
        val all = rows().associateBy { it.id }
        assertEquals("天外山", all.getValue(newId).merchant)
        assertTrue(all.getValue(newId).rawText.contains("订单详情"))
        assertEquals("支付宝（未识别商户）", all.getValue(id).merchant)
    }

    @Test fun splitDoesNotLeaveThePageNoteOnTheNoticeRow() = runBlocking {
        val id = save("A-notice", reminder, notice)
        save("A-page", page, pageTx)
        val newId = dao.splitAutoMerge(open().single().id, now = 9_400_000)!!
        val all = rows().associateBy { it.id }
        assertEquals("扫码/付款码 · 账户余额", all.getValue(newId).note)
        assertFalse(all.getValue(id).note.contains("扫码"))
    }

    @Test fun mergingPairsLeavesNoDuplicateOpenSuspects() = runBlocking {
        val a = save("p-a", page, pageTx)
        val b = save("p-b", page, pageTx.copy(occurredAt = pageTx.occurredAt + 60_000))
        val c = save("p-c", page, pageTx.copy(occurredAt = pageTx.occurredAt + 120_000))
        val pair = open().first { it.primaryTxId == b && it.otherTxId == c }.id
        assertEquals(b, dao.mergeSuspect(pair, now = 9_500_000))
        val openForA = open().filter { it.primaryTxId == a || it.otherTxId == a }
        assertEquals("每对账目只保留一条待确认", 1, openForA.size)
        assertEquals(a, openForA.single().primaryTxId)
        assertEquals(b, openForA.single().otherTxId)
    }

    @Test fun mergingRefusedWhenAmountsDifferLeavesTheItemOpen() = runBlocking {
        save("p1", page, pageTx)
        val second = save("p2", page, pageTx.copy(occurredAt = pageTx.occurredAt + 30_000))
        val review = open().single()
        dao.update(rows().first { it.id == second }.copy(amountCents = 9900))
        assertNull(dao.mergeSuspect(review.id))
        assertEquals(ReviewItem.OPEN, dao.reviewById(review.id)!!.status)
    }

    @Test fun healthChecksFlagMissingPermissionsAndPendingSuspects() {
        val now = 10_000_000L
        val health = Repo.CaptureHealth(now - 120_000, null, now - 3 * 3_600_000, 12, 4, 2)
        val checks = healthChecks(listener = false, accessibility = true, keepAlive = true,
            batteryUnrestricted = false, health = health, now = now)
        assertEquals(setOf("通知读取", "电池优化", "待确认"), checks.filterNot { it.ok }.map { it.label }.toSet())
        assertEquals("2 分钟前", checks.first { it.label == "最近收到通知" }.detail)
        assertEquals("还没有记录", checks.first { it.label == "最近读到付款页" }.detail)
        assertEquals("3 小时前", checks.first { it.label == "最近自动记账" }.detail)
        assertTrue(healthChecks(true, true, true, true, health.copy(openSuspects = 0), now).all { it.ok })
    }
}
