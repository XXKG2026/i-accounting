package com.qinkun.accountbook

import com.qinkun.accountbook.service.ScreenPageParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 线上真错：2026-11-30 11:32 一笔美团 19.40 的支出，商户名记成了「屏蔽」。
 *
 * 原因：那张付款页上没有店名（连「兵哥豌豆面」那种都没有），
 * 正向扫描第一个通过「像名字」校验的节点是营销弹窗右上角的「屏蔽」按钮。
 * 下面几条用例把页面上的操作按钮钉死在排除名单里。
 */
class V45Test {

    private val MT = "com.sankuai.meituan"

    /** 真实抓到的节点（id=3689 的 rawText 原文，一个不删） */
    private val noShopPage = listOf(
        "支付成功", "¥19.40", "支付方式", "招商银行信用卡(7161)", "本单使用【信用卡】支付成功",
        "您已达标(44/44)次", "1次奶茶免单", "屏蔽", "↓", "今日下单奖励", "10", "元", "第", "42",
        "次消费奖励", "支付奖", "：", "1", "张外卖券", "消费已达标(42/42)单", "完成",
    )

    @Test
    fun memShieldButton_neverBecomesMerchant() {
        val o = ScreenPageParser.analyze(MT, noShopPage)
        assertTrue("这一页应能记账", o is ScreenPageParser.Outcome.Ok)
        val m = (o as ScreenPageParser.Outcome.Ok).parsed.merchant
        assertFalse("「屏蔽」按钮不能当商户名，实际=$m", m == "屏蔽")
        assertTrue("拿不到店名时回落到 App 名，实际=$m", m.contains("美团"))
    }

    @Test
    fun actionButtons_areNotMerchants() {
        val page = listOf("支付成功", "¥26.00", "支付方式", "信用卡", "关闭", "举报", "不感兴趣", "以后再说", "完成")
        val o = ScreenPageParser.analyze(MT, page)
        if (o is ScreenPageParser.Outcome.Ok) {
            val m = o.parsed.merchant
            assertFalse("操作按钮不能当商户名，实际=$m", m in listOf("关闭", "举报", "不感兴趣", "以后再说"))
        }
    }

    @Test
    fun realShopName_stillRecorded() {
        val page = listOf(
            "兵哥豌豆面（海昌路店）", "支付成功", "¥18.80", "支付方式", "招商银行信用卡(7161)",
            "您已达标(38/38)次", "屏蔽", "完成",
        )
        val o = ScreenPageParser.analyze(MT, page)
        assertTrue("有店名的页仍要记账", o is ScreenPageParser.Outcome.Ok)
        assertTrue(
            "店名不能被「屏蔽」抢走",
            (o as ScreenPageParser.Outcome.Ok).parsed.merchant == "兵哥豌豆面（海昌路店）",
        )
    }
}
