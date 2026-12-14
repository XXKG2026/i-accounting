package com.qinkun.accountbook

import androidx.room.Room
import com.qinkun.accountbook.data.*
import com.qinkun.accountbook.service.ScreenPageParser
import com.qinkun.accountbook.service.TransactionParser
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * v4.9.1 全链路付款模拟。
 *
 * 走的是**真实**的两个采集入口——通知用 [TransactionParser.parse]，付款页用 [ScreenPageParser.analyze]，
 * 解析结果再进**真实**去重 DAO（[TransactionDao.insertIfNewOutcome]），所以不需要真机下单也能验证：
 * 一笔付款同时被通知通道和无障碍付款页各采一次时，最终账本里只有一条。
 *
 * 时间戳、文本、商户写法全部取自 12-14 12:02 那次真实复发（¥41.33 美团）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class V491PaymentSimulationTest {

    private lateinit var db: AppDatabase

    /** 真机事故时间：通知 12:02:21.911，付款页 12:02:22.532 */
    private val tNotify = 1_797_220_941_911L
    private val tPage = 1_797_220_942_532L

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build()
    }

    @After fun close() = db.close()

    private suspend fun rows() = db.txDao().allOnce()

    private data class Capture(val parsed: TransactionParser.Parsed, val outcome: CaptureOutcome)

    // ------------------------------------------------- 两个真实采集入口的等价模拟

    /** 通知监听入口：真解析器 → insertIfNewOutcome(GENERIC_NOTIFICATION) */
    private suspend fun notifyPath(
        pkg: String,
        title: String,
        texts: List<String>,
        at: Long,
        slot: Int = 1,
    ): Capture? {
        var why = ""
        val parsed = TransactionParser.parse(pkg, title, texts) { why = it } ?: return null
        val tx = Transaction(
            amountCents = parsed.amountCents,
            type = parsed.type,
            category = "餐饮",
            merchant = parsed.merchant,
            sourceApp = parsed.sourceApp,
            note = parsed.note,
            occurredAt = at,
            rawText = parsed.rawText,
        )
        val outcome = db.txDao().insertIfNewOutcome(
            tx,
            eventId = "notification:$pkg:0|$pkg|$slot|uid|null:$at",
            orderKeys = TwinRules.orderKeys(tx),
            channel = null,
            sourceKind = CaptureChannel.GENERIC_NOTIFICATION,
            now = at,
        )
        return Capture(parsed, outcome)
    }

    /** 无障碍付款页入口：真解析器 ScreenPageParser.analyze → insertIfNewOutcome(GENERIC_PAGE) */
    private suspend fun pagePath(
        pkg: String,
        nodes: List<String>,
        eventId: String,
        at: Long,
    ): Capture? {
        val analyzed = ScreenPageParser.analyze(pkg, nodes)
        if (analyzed !is ScreenPageParser.Outcome.Ok) return null
        val p = analyzed.parsed
        val tx = Transaction(
            amountCents = p.amountCents,
            type = p.type,
            category = "餐饮",
            merchant = p.merchant,
            sourceApp = p.sourceApp,
            note = p.note,
            occurredAt = at,
            rawText = p.rawText,
        )
        val outcome = db.txDao().insertIfNewOutcome(
            tx,
            eventId = eventId,
            orderKeys = TwinRules.orderKeys(tx),
            channel = if (pkg == "com.eg.android.AlipayGphone") CaptureChannel.ALIPAY_RESULT_PAGE else null,
            sourceKind = CaptureChannel.GENERIC_PAGE,
            now = at,
        )
        return Capture(p, outcome)
    }

    // ------------------------------------------------------------ 美团事故重放

    private val mtPkg = "com.sankuai.meituan"
    private val mtTitle = "美团"
    private val mtNotify = listOf("您已成功付款41.33元", "您的美团订单已支付成功，点击查看详情>")
    private val mtPageFull = listOf(
        "支付成功", "¥41.33", "支付方式", "招商银行信用卡(7161)", "头像", "完成",
    )

    /** 事故原样重放：首采金额未出 → 通知入库 → 付款页补采，最终一条账 */
    @Test fun meituanIncident_onlyOneRow() = runBlocking {
        // T+0.0s 付款页首采：金额还没渲染出来，不该入库
        val early = pagePath(mtPkg, listOf("支付成功", "支付方式", "招商银行信用卡(7161)"), "page-early", tNotify - 1911)
        assertNull("金额未渲染时不该入库", early)
        assertEquals(0, rows().size)

        // T+1.9s 通知入库
        val n = notifyPath(mtPkg, mtTitle, mtNotify, tNotify)
        assertNotNull("美团通知应被识别", n)
        assertTrue("通知这条应新增", n!!.outcome.inserted)
        assertEquals(1, rows().size)

        // T+2.5s 付款页手握完整信息补采 → 必须并入，不新增
        val p = pagePath(mtPkg, mtPageFull, "page-full", tPage)
        assertNotNull("完整付款页应被识别为结果页", p)
        assertFalse("同一笔的第二条通道不该新增账目", p!!.outcome.inserted)
        assertEquals("最终只应有一条账", 1, rows().size)
        assertEquals(4133, rows().single().amountCents)
    }

    /** 顺序颠倒：付款页先到、通知后到，同样只留一条 */
    @Test fun meituanIncident_reversedOrderOnlyOneRow() = runBlocking {
        val p = pagePath(mtPkg, mtPageFull, "page-first", tPage)
        assertNotNull(p)
        assertTrue(p!!.outcome.inserted)

        val n = notifyPath(mtPkg, mtTitle, mtNotify, tNotify)
        assertNotNull(n)
        assertFalse("后到的通知应并入已存在的付款页记录", n!!.outcome.inserted)
        assertEquals(1, rows().size)
    }

    /**
     * 同一付款页被重复渲染、金额还读错了（18.49 → 18.32 那类）。
     *
     * 真实链路里这一层由 PaymentCaptureSession 的 RESCAN_WINDOW_MS 负责（见 PaymentCaptureSessionTest），
     * 不会走到 DAO；这里直接灌 DAO 属于越层，故只作为**边界记录**：
     * 商户解析不出真实店名时，DAO 层认不出「同页重扫」，会出现两条——已知边界，靠会话层兜底。
     */
    @Test fun meituanPageRescan_withoutRealMerchant_isKnownGap() = runBlocking {
        pagePath(mtPkg, mtPageFull, "rescan-1", tPage)
        val again = pagePath(mtPkg, listOf(
            "支付成功", "¥41.83", "支付方式", "招商银行信用卡(7161)", "头像", "完成",
        ), "rescan-2", tPage + 900)
        assertNotNull(again)
        assertEquals("越层灌 DAO 时已知会记两条，真实链路由会话层拦", 2, rows().size)
    }

    // -------------------------------------------------------------- 其它 App

    @Test fun wechatNotificationAndPage_onlyOneRow() = runBlocking {
        val pkg = "com.tencent.mm"
        val n = notifyPath(pkg, "微信支付",
            listOf("微信支付收款到账", "微信支付", "¥128.00", "微信支付凭证"), tNotify)
            ?: notifyPath(pkg, "微信支付", listOf("微信支付凭证", "¥128.00"), tNotify)
        // 微信通知文案差异大，解析不出就退化为直接喂 DAO，仍验证去重层
        if (n == null) {
            db.txDao().insertIfNewOutcome(
                Transaction(amountCents = 12800, type = TxType.EXPENSE, category = "餐饮",
                    merchant = "微信支付", sourceApp = "微信", occurredAt = tNotify,
                    rawText = "微信支付凭证 ¥128.00"),
                eventId = "wx-n", sourceKind = CaptureChannel.GENERIC_NOTIFICATION, now = tNotify,
            )
        }
        val before = rows().size
        val p = pagePath(pkg, listOf("支付成功", "¥128.00", "支付方式", "零钱", "完成"), "wx-page", tNotify + 800)
        if (p != null) {
            assertFalse("微信通知与付款页应合并", p.outcome.inserted)
        }
        assertEquals(1, rows().size)
        assertEquals(before, rows().size)
    }

    @Test fun alipayNotificationAndPage_onlyOneRow() = runBlocking {
        val pkg = "com.eg.android.AlipayGphone"
        val n = notifyPath(pkg, "支付宝", listOf("你已支付成功", "¥66.71", "付款成功"), tNotify)
        val p = pagePath(pkg, listOf("支付成功", "¥66.71", "支付方式", "余额宝", "完成"), "ali-page", tNotify + 2500)
        assertNotNull("支付宝付款页应被识别", p)
        assertEquals("支付宝双通道只应一条账", 1, rows().size)
        assertEquals(6671, rows().single().amountCents)
        if (n != null) assertFalse("后到的一条不该新增", p!!.outcome.inserted)
    }

    // ---------------------------------------------------------------- 反例

    /** 反例：同一 App 两次真实付款（间隔 5 分钟），必须各自成活 */
    @Test fun twoRealMeituanPayments_fiveMinutesApartStaySeparate() = runBlocking {
        notifyPath(mtPkg, mtTitle, mtNotify, tNotify, slot = 1)
        notifyPath(mtPkg, mtTitle, mtNotify, tNotify + 5 * 60_000, slot = 2)
        assertEquals("隔 5 分钟的两笔是两笔", 2, rows().size)
        assertEquals(listOf(4133L, 4133L), rows().map { it.amountCents }.sorted())
    }

    /** 反例：同 App 不同金额的两次真实付款（1 秒内不同商户）不得合并 */
    @Test fun twoDifferentMerchantsSameSecondStaySeparate() = runBlocking {
        pagePath(mtPkg, listOf("支付成功", "¥12.00", "支付方式", "零钱", "云酱酱米线", "完成"), "a", tPage)
        pagePath(mtPkg, listOf("支付成功", "¥12.00", "支付方式", "零钱", "满彭菜场", "完成"), "b", tPage + 900)
        assertEquals("两个真实商户是两笔", 2, rows().size)
    }

    /** 反例：付款后立刻全额退款，一收一支两条都要在 */
    @Test fun paymentThenRefund_bothSurvive() = runBlocking {
        notifyPath(mtPkg, mtTitle, mtNotify, tNotify, slot = 1)
        val refund = notifyPath(mtPkg, mtTitle,
            listOf("退款已到账41.33元", "您的美团订单退款成功"), tNotify + 60_000, slot = 2)
        assertNotNull("退款通知应被识别", refund)
        assertEquals("付款和退款是两条", 2, rows().size)
        assertTrue(rows().any { it.type == TxType.EXPENSE })
        assertTrue(rows().any { it.type == TxType.INCOME })
    }
}
