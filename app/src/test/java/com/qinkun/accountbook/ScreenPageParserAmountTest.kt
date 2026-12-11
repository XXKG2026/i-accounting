package com.qinkun.accountbook

import com.qinkun.accountbook.service.ScreenPageParser
import org.junit.Assert.*
import org.junit.Test

/** 付款页金额识别的真实回归：2026-12-11 14:49 国网汇通 ¥199.99 被记成 ¥0.01 的现场。 */
class ScreenPageParserAmountTest {

    private val alipay = "com.eg.android.AlipayGphone"

    /** 真机节点顺序（脱敏只删了头像之类的无关节点，金额和文案原样） */
    private val realNodes = listOf(
        "[支付宝 付款页] 支付成功￥199.99",
        "支付成功",
        "199.99",
        "国网汇通金财（北京）信息科技有限公司",
        "￥200.00",
        "支付宝随机抽立减",
        "-￥0.01",
        "付款方式",
        "账户余额",
        "完成",
        "回首页",
    )

    @Test fun discountNextToPaymentMethodIsNotThePaidAmount() {
        val out = ScreenPageParser.analyze(alipay, realNodes)
        assertTrue("应当识别为结果页", out is ScreenPageParser.Outcome.Ok)
        assertEquals(19999L, (out as ScreenPageParser.Outcome.Ok).parsed.amountCents)
        assertEquals("国网汇通金财（北京）信息科技有限公司", out.parsed.merchant)
    }

    @Test fun negativeAmountNodeIsNeverTreatedAsPaid() {
        val out = ScreenPageParser.analyze(alipay, listOf(
            "支付成功", "支付宝随机抽立减", "-￥0.01", "付款方式", "账户余额", "完成",
        ))
        assertTrue(out is ScreenPageParser.Outcome.Rejected)
    }

    @Test fun normalPaymentNearPaymentMethodStillWorks() {
        val out = ScreenPageParser.analyze(alipay, listOf(
            "支付成功", "￥28.00", "天外山", "付款方式", "账户余额", "完成",
        ))
        assertEquals(2800L, (out as ScreenPageParser.Outcome.Ok).parsed.amountCents)
    }

    @Test fun discountBeforeRealAmountDoesNotWin() {
        val out = ScreenPageParser.analyze(alipay, listOf(
            "支付成功", "随机立减 -￥0.01", "实付 ￥88.00", "天外山", "付款方式", "账户余额", "完成",
        ))
        assertEquals(8800L, (out as ScreenPageParser.Outcome.Ok).parsed.amountCents)
    }
}
