package com.qinkun.accountbook

import androidx.room.Room
import com.qinkun.accountbook.data.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * v4.9 通用通道去重：支付宝双通道之外，美团/微信等也不再记两笔。
 * 同时守住反方向——真实的独立付款不能被吞掉。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class V49GenericDedupTest {
    private lateinit var db: AppDatabase
    private val base = 1_766_000_000_000L

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build()
    }

    @After fun close() = db.close()

    private suspend fun save(tx: Transaction, event: String? = null): Long =
        saveKind(tx, event, CaptureChannel.GENERIC_NOTIFICATION)

    private suspend fun saveKind(tx: Transaction, event: String?, kind: String): Long =
        db.txDao().insertIfNew(tx, eventId = event, sourceKind = kind)

    private suspend fun rows() = db.txDao().allOnce()

    /** 规则 2：美团通知和支付宝提醒各记一条，合并成一笔 */
    @Test fun crossAppSameAmountMerges() = runBlocking {
        save(Transaction(amountCents = 2600, type = TxType.EXPENSE, merchant = "云酱酱米线",
            sourceApp = "美团", occurredAt = base, rawText = "您已成功付款26.00元"), "n1")
        save(Transaction(amountCents = 2600, type = TxType.EXPENSE, merchant = "云酱酱米线",
            sourceApp = "支付宝", occurredAt = base + 3000, rawText = "你有一笔26.00元的支出"), "n2")
        assertEquals(1, rows().size)
        assertEquals(2600, rows().single().amountCents)
    }

    /** 规则 1：同一笔被解析成一收一支，合并后保留支出 */
    @Test fun directionClashMergesIntoExpense() = runBlocking {
        save(Transaction(amountCents = 1972, type = TxType.INCOME, merchant = "成都市自来水有限责任公司",
            sourceApp = "支付宝", occurredAt = base, rawText = "你的成都市自来水有限责任公司水费自动缴费扣款成功（金额19.72元）"), "d1")
        save(Transaction(amountCents = 1972, type = TxType.EXPENSE, merchant = "成都市自来水有限责任公司",
            sourceApp = "支付宝", occurredAt = base + 500, rawText = "你有一笔19.72元的支出"), "d2")
        assertEquals(1, rows().size)
        assertEquals(TxType.EXPENSE, rows().single().type)
    }

    /** 规则 3：付款页被重扫、金额读错，保留先到的正确金额 */
    @Test fun pageRescanWrongAmountKeepsFirst() = runBlocking {
        save(Transaction(amountCents = 1849, type = TxType.EXPENSE, merchant = "满彭菜场",
            sourceApp = "支付宝", occurredAt = base, rawText = "您已成功付款18.49元"), "r1")
        save(Transaction(amountCents = 1832, type = TxType.EXPENSE, merchant = "满彭菜场",
            sourceApp = "支付宝", occurredAt = base + 1000, rawText = "支付成功 ¥18.32 支付方式 信用卡"), "r2")
        assertEquals(1, rows().size)
        assertEquals(1849, rows().single().amountCents)
    }

    /** 反例：付款 + 退款是两笔真实的账，不能合并 */
    @Test fun refundIsNotMergedWithPayment() = runBlocking {
        save(Transaction(amountCents = 13467, type = TxType.EXPENSE, merchant = "美团外卖",
            sourceApp = "美团", occurredAt = base, rawText = "支出 134.67 元"), "p1")
        save(Transaction(amountCents = 13467, type = TxType.INCOME, merchant = "美团外卖",
            sourceApp = "美团", occurredAt = base + 1000, rawText = "退款已受理 134.67 元"), "p2")
        assertEquals(2, rows().size)
    }

    /** 反例：同 App 同额但商户不同，是两笔独立付款 */
    @Test fun differentMerchantsSameAmountStaySeparate() = runBlocking {
        save(Transaction(amountCents = 1500, type = TxType.EXPENSE, merchant = "云酱酱米线",
            sourceApp = "美团", occurredAt = base, rawText = "付款15.00元"), "m1")
        save(Transaction(amountCents = 1500, type = TxType.EXPENSE, merchant = "满彭菜场",
            sourceApp = "美团", occurredAt = base + 1000, rawText = "付款15.00元"), "m2")
        assertEquals(2, rows().size)
    }

    /** 反例：同 App 同额同商户，但隔了 30 秒，是两次真实付款 */
    @Test fun sameMerchantOutsideWindowStaysSeparate() = runBlocking {
        save(Transaction(amountCents = 1500, type = TxType.EXPENSE, merchant = "云酱酱米线",
            sourceApp = "美团", occurredAt = base, rawText = "付款15.00元"), "w1")
        save(Transaction(amountCents = 1500, type = TxType.EXPENSE, merchant = "云酱酱米线",
            sourceApp = "美团", occurredAt = base + 30_000, rawText = "付款15.00元"), "w2")
        assertEquals(2, rows().size)
    }

    /** 反例：同 App、同商户、同额，但隔了 10 秒（超重扫窗），不合并 */
    @Test fun sameMerchantTenSecondsApartStaysSeparate() = runBlocking {
        save(Transaction(amountCents = 1500, type = TxType.EXPENSE, merchant = "云酱酱米线",
            sourceApp = "美团", occurredAt = base, rawText = "付款15.00元"), "t1")
        save(Transaction(amountCents = 1500, type = TxType.EXPENSE, merchant = "云酱酱米线",
            sourceApp = "美团", occurredAt = base + 10_000, rawText = "付款15.00元"), "t2")
        assertEquals(2, rows().size)
    }

    /** 真实事故复现：同一笔付款，通知先入库、付款页随后补采，商户写法还不同，必须合并 */
    @Test fun sameAppTwoChannelsMerge() = runBlocking {
        saveKind(Transaction(amountCents = 4133, type = TxType.EXPENSE, merchant = "美团（未识别商户）",
            sourceApp = "美团", occurredAt = base,
            rawText = "您的美团订单已支付成功，点击查看详情> / 您已成功付款41.33元"),
            "n1", CaptureChannel.GENERIC_NOTIFICATION)
        saveKind(Transaction(amountCents = 4133, type = TxType.EXPENSE, merchant = "美团",
            sourceApp = "美团", occurredAt = base + 600,
            rawText = "[美团 付款页] 支付成功 / ¥41.33 / 支付方式 / 招商银行信用卡(7161)"),
            "p1", CaptureChannel.GENERIC_PAGE)
        assertEquals(1, rows().size)
        assertEquals(4133, rows().single().amountCents)
    }

    /** 真机事故原文回放（12-14 12:02 那笔 ¥41.33）：3821 通知先入库，3820 付款页补采 */
    @Test fun realDeviceIncidentReplay() = runBlocking {
        saveKind(Transaction(amountCents = 4133, type = TxType.EXPENSE,
            merchant = "美团（未识别商户）", sourceApp = "美团", occurredAt = 1797220941911L,
            rawText = "您已成功付款41.33元\n您的美团订单已支付成功，点击查看详情>"),
            "real-n", CaptureChannel.GENERIC_NOTIFICATION)
        saveKind(Transaction(amountCents = 4133, type = TxType.EXPENSE,
            merchant = "美团", sourceApp = "美团", occurredAt = 1797220942532L,
            rawText = "[美团 付款页] 支付成功 / ¥41.33 / 支付方式 / 招商银行信用卡(7161) / 头像 / 您已达标(49/49)次"),
            "real-p", CaptureChannel.GENERIC_PAGE)
        assertEquals(1, rows().size)
        assertEquals(4133, rows().single().amountCents)
    }

    /** 反例：同 App、同通道、同额同向的两次采集各自成活（会话层职责，去重层不能吞） */
    @Test fun sameAppSameChannelStaysSeparate() = runBlocking {
        save(Transaction(amountCents = 1500, type = TxType.EXPENSE, merchant = "云酱酱米线",
            sourceApp = "美团", occurredAt = base, rawText = "付款15.00元"), "s1")
        save(Transaction(amountCents = 1500, type = TxType.EXPENSE, merchant = "云酱酱米线",
            sourceApp = "美团", occurredAt = base + 500, rawText = "付款15.00元"), "s2")
        assertEquals(2, rows().size)
    }

    /** 反例：同 App 同额同向 1 秒，但两个都是真实且不同的商户 → 两笔独立付款 */
    @Test fun twoRealMerchantsStaySeparate() = runBlocking {
        save(Transaction(amountCents = 1500, type = TxType.EXPENSE, merchant = "云酱酱米线",
            sourceApp = "美团", occurredAt = base, rawText = "付款15.00元"), "v1")
        save(Transaction(amountCents = 1500, type = TxType.EXPENSE, merchant = "满彭菜场",
            sourceApp = "美团", occurredAt = base + 800, rawText = "付款15.00元"), "v2")
        assertEquals(2, rows().size)
    }

    /** 合并要留痕：自动合并的推断必须能在「待确认」里拆开 */
    @Test fun genericMergeCreatesReview() = runBlocking {
        save(Transaction(amountCents = 2600, type = TxType.EXPENSE, merchant = "云酱酱米线",
            sourceApp = "美团", occurredAt = base, rawText = "您已成功付款26.00元"), "g1")
        save(Transaction(amountCents = 2600, type = TxType.EXPENSE, merchant = "云酱酱米线",
            sourceApp = "支付宝", occurredAt = base + 3000, rawText = "你有一笔26.00元的支出"), "g2")
        val kept = rows().single().id
        val reviews = db.txDao().openReviewsFor(kept)
        assertTrue(reviews.any { it.kind == ReviewItem.AUTO_MERGED })
    }
}
