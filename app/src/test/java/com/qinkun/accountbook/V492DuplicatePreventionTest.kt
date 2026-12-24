package com.qinkun.accountbook

import androidx.room.Room
import com.qinkun.accountbook.data.*
import com.qinkun.accountbook.service.TransactionParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** v4.9.2：真机手动删除记录回放——跨时段通知+付款页、重看旧页、自动缴费结算回执。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class V492DuplicatePreventionTest {
    private lateinit var db: AppDatabase
    private val base = 1_797_500_000_000L
    private val pkg = "com.eg.android.AlipayGphone"

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build()
    }
    @After fun close() = db.close()

    private suspend fun notice(at: Long, cents: Long, event: String) =
        db.txDao().insertIfNewOutcome(
            Transaction(amountCents = cents, type = TxType.EXPENSE, category = "经营",
                merchant = "支付宝（未识别商户）", sourceApp = "支付宝", occurredAt = at,
                rawText = "交易提醒 / 你有一笔${cents / 100.0}元的支出，点击领取积分"),
            eventId = event, channel = CaptureChannel.ALIPAY_TRADE_NOTIFICATION,
            sourceKind = CaptureChannel.GENERIC_NOTIFICATION, now = at,
        )

    private suspend fun page(at: Long, cents: Long, merchant: String, event: String, tail: String = "回首页") =
        db.txDao().insertIfNewOutcome(
            Transaction(amountCents = cents, type = TxType.EXPENSE, category = "经营",
                merchant = merchant, sourceApp = "支付宝", note = "扫码/付款码 · 账户余额",
                occurredAt = at, rawText = "[支付宝 付款页] 支付成功￥${cents / 100.0} / 支付成功 / ${cents / 100.0} / $merchant / 付款方式 / 账户余额 / $tail"),
            eventId = event, channel = CaptureChannel.ALIPAY_RESULT_PAGE,
            sourceKind = CaptureChannel.GENERIC_PAGE, now = at,
        )

    private suspend fun rows() = db.txDao().allOnce()

    @Test fun real106_pageFourMinutesLaterMergesIntoNotification() = runBlocking {
        notice(base, 10_600, "n106")
        val p = page(base + 288_000L, 10_600, "天外山", "p106")
        assertFalse(p.inserted)
        assertEquals(1, rows().size)
        assertEquals("天外山", rows().single().merchant)
        assertTrue(db.txDao().openReviewsFor(rows().single().id).any { it.kind == ReviewItem.AUTO_MERGED })
    }

    @Test fun real191_pageThreeHoursLaterMerges() = runBlocking {
        notice(base, 19_100, "n191")
        page(base + 174 * 60_000L, 19_100, "天外山", "p191")
        assertEquals(1, rows().size)
        assertEquals("天外山", rows().single().merchant)
    }

    @Test fun real205_notificationArrivesAfterPageFiftyEightMinutes() = runBlocking {
        // 通知晚到/乱序：已有一页，通知在 57 分钟后补配也只需一条
        page(base, 20_500, "全球购", "p205-first")
        notice(base + 57 * 60_000L, 20_500, "n205-late")
        assertEquals(1, rows().size)
    }

    @Test fun real21yuan_notificationAndTwoOldPageVisitsStayOneRow() = runBlocking {
        notice(base, 2_114, "n2114") // 20:11 通知
        page(base + 225 * 60_000L, 2_114, "玖味串串", "p2114-a", tail = "回首页") // 23:57 页面
        val again = page(base + 399 * 60_000L, 2_114, "玖味串串", "p2114-b", tail = "完成 / 回首页") // 次日 02:50 重看
        assertFalse(again.inserted)
        assertEquals(1, rows().size)
        assertEquals("玖味串串", rows().single().merchant)
    }

    @Test fun sameShopSameAmountTwoIndependentNotificationsStaySeparate() = runBlocking {
        notice(base, 5_000, "n-a")
        notice(base + 2 * 60 * 60_000L, 5_000, "n-b")
        assertEquals(2, rows().size)
    }

    @Test fun twoRealMerchantsSameAmountDoNotCrossMerge() = runBlocking {
        notice(base, 6_000, "n-x")
        page(base + 60 * 60_000L, 6_000, "真实商户甲", "p-x")
        // 两小时后另一家真商户同额页：已有行已配过付款页，不应再吸收
        page(base + 3 * 60 * 60_000L, 6_000, "真实商户乙", "p-y")
        assertEquals(2, rows().size)
    }

    @Test fun ambiguousLateCrossCandidatesAreNotAutoMerged() = runBlocking {
        notice(base, 7_000, "n-amb-1")
        notice(base + 30 * 60_000L, 7_000, "n-amb-2")
        page(base + 60 * 60_000L, 7_000, "某店", "p-amb")
        assertEquals(3, rows().size)
    }

    @Test fun beyondTwelveHoursNotAutoMergedByLateCross() = runBlocking {
        notice(base, 8_000, "n-far")
        page(base + 13 * 60 * 60_000L, 8_000, "远处商店", "p-far")
        assertEquals(2, rows().size)
    }

    @Test fun autopaySettlementReceiptIsSkippedInsteadOfBecomingIncome() {
        var why = ""
        val parsed = TransactionParser.parse(
            pkg, "自动缴费到账通知",
            listOf("你的国网天府新区供电公司（户号：SYNTHETIC-1）自动缴费成功，缴费金额200.00元，机构已到账"),
        ) { why = it }
        assertNull(parsed)
        assertTrue(why.contains("自动缴费"))

        val debit = TransactionParser.parse(
            pkg, "自动缴费进度通知",
            listOf("你的国网天府新区供电公司（户号：SYNTHETIC-1）电费自动缴费扣款成功（金额200.00元），已发送机构处理，预计次日24点前到账"),
        )
        assertNotNull(debit)
        assertEquals(TxType.EXPENSE, debit!!.type)
    }
}
