package com.qinkun.accountbook

import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TwinRules
import com.qinkun.accountbook.data.TxType
import com.qinkun.accountbook.service.ScreenPageParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.6 复审补丁：堵住「合并口径过松」与「新闸门误杀正常页面」两类反向风险。
 *
 * 由来：V46 那批只证明了「该合并的合并了、该丢的丢了」，没证明「不该合并的没合并、
 * 该记的没被丢」。以下五条分别钉住一个边界。
 */
class V47Test {

    private val meituan = "com.sankuai.meituan"

    private fun tx(
        amount: Long,
        merchant: String,
        at: Long,
        note: String = "",
        category: String = "餐饮",
    ) = Transaction(
        amountCents = amount,
        type = TxType.EXPENSE,
        category = category,
        merchant = merchant,
        sourceApp = "美团",
        note = note,
        occurredAt = at,
        rawText = "raw@$merchant",
    )

    // ---------------------------------------------------------------- 合并口径

    @Test
    fun realMerchantPlusPlaceholderAt90Seconds_areTwoPayments() {
        // 复审指出的高危误合并：真店 + 平台占位名，间隔 90 秒，不能当成同一笔
        val shop = tx(2800, "云酱酱·云南小锅米线", 0)
        val platform = tx(2800, "美团", 90_000)
        assertFalse(
            "真商户 + 平台占位名、间隔 90 秒 → 必须是两笔（120 秒窗口只留给双方都是占位名的情况）",
            TwinRules.isTwin(shop, platform),
        )
    }

    @Test
    fun bothPlaceholdersAt90Seconds_areOnePayment() {
        // 线上那笔的形状：回执侧商户「美团（未识别商户）」、付款页侧「美团」，间隔 9.8 秒；
        // 放宽后 90 秒也应当合并（同一笔的两个通道，不会有两笔同额都缺商户名的巧合）
        val receipt = tx(2800, "美团（未识别商户）", 0, note = "")
        val page = tx(2800, "美团", 90_000, note = "美团 付款 · 招商银行信用卡(7161)")
        assertTrue("双方都是占位名 → 120 秒内算同一笔", TwinRules.isTwin(receipt, page))
    }

    @Test
    fun realMerchantsAt40Seconds_areTwoPayments() {
        // 两个真商户名、同额、间隔 40 秒（超出 30 秒窗口）：可能是连买两次，各记一笔
        val a = tx(500, "菜摊·青石桥", 0)
        val b = tx(500, "菜摊·玉林", 40_000)
        assertFalse("两个真商户、间隔 40 秒 → 两笔", TwinRules.isTwin(a, b))
    }

    // ---------------------------------------------------------------- 页面闸门反向风险

    @Test
    fun minimalReceiptPageWithExplicitAmount_isRecorded() {
        // 极简回执页：只有「支付成功 + ¥金额 + 完成」，没有任何回执字段。
        // 新闸门不能把它当推荐流丢掉（显式 ¥ 金额应当算回执证据）。
        val page = listOf("支付成功", "¥28.00", "完成")
        val outcome = ScreenPageParser.analyze(meituan, page)
        assertTrue("极简回执页必须能被记下来: $outcome", outcome is ScreenPageParser.Outcome.Ok)
        assertEquals(2800L, (outcome as ScreenPageParser.Outcome.Ok).parsed.amountCents)
    }

    @Test
    fun orderTrackingPageWithDeliveryTextAndGroupBuyShop_isStillRecorded() {
        // 正常订单跟踪页：带「预计 18:30 送达」（弱特征）+ 店名里含「团购」（弱特征）
        // 只命中 2 条弱特征，阈值是 3 → 不能被判成推荐流
        val page = listOf(
            "支付成功", "¥28.00", "支付方式", "招商银行信用卡(7161)",
            "预计 18:30 送达", "张记团购店", "订单详情", "完成",
        )
        val outcome = ScreenPageParser.analyze(meituan, page)
        assertTrue("订单跟踪页不能被误判成推荐流: $outcome", outcome is ScreenPageParser.Outcome.Ok)
        assertEquals(2800L, (outcome as ScreenPageParser.Outcome.Ok).parsed.amountCents)
    }
}
