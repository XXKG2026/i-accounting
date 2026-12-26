package com.qinkun.accountbook

import com.qinkun.accountbook.service.ScreenPageParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** P1 回归：付款页完整金额节点与实付标签优先级。 */
class P1ScreenPageParserTest {

    private val wechat = "com.tencent.mm"
    private val meituan = "com.sankuai.meituan"

    @Test fun completeYuanAmountNodeIsAccepted() {
        val out = ScreenPageParser.analyze(wechat, listOf("支付成功", "23.50元", "完成"))
        assertTrue(out is ScreenPageParser.Outcome.Ok)
        assertEquals(2350L, (out as ScreenPageParser.Outcome.Ok).parsed.amountCents)
    }

    @Test fun actualPaymentAfterOrderAmountWins() {
        val out = ScreenPageParser.analyze(wechat, listOf(
            "支付成功", "订单金额 ¥100", "实付 ¥80", "完成",
        ))
        assertTrue(out is ScreenPageParser.Outcome.Ok)
        assertEquals(8000L, (out as ScreenPageParser.Outcome.Ok).parsed.amountCents)
    }

    @Test fun actualPaymentBeforeOrderAmountAlsoWins() {
        val out = ScreenPageParser.analyze(wechat, listOf(
            "支付成功", "实付 ¥80", "订单金额 ¥100", "完成",
        ))
        assertTrue(out is ScreenPageParser.Outcome.Ok)
        assertEquals(8000L, (out as ScreenPageParser.Outcome.Ok).parsed.amountCents)
    }

    @Test fun meituanRecommendationPriceIsNotTakenAsPaidAmount() {
        val out = ScreenPageParser.analyze(meituan, listOf(
            "支付成功", "¥41.33", "支付方式", "零钱",
            "云酱酱·云南小锅米线 ¥15.96 3.9折", "完成",
        ))
        assertTrue(out is ScreenPageParser.Outcome.Ok)
        assertEquals(4133L, (out as ScreenPageParser.Outcome.Ok).parsed.amountCents)
    }
}
