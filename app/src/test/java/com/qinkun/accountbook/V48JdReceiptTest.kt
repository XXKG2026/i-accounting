package com.qinkun.accountbook

import com.qinkun.accountbook.data.TxType
import com.qinkun.accountbook.service.PaymentPageSession
import com.qinkun.accountbook.service.ScreenPageParser
import com.qinkun.accountbook.service.TransactionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 京东支付成功页：金额取错 + 同页重复记录 + 商户名取成抽奖活动名。
 *
 * 全部节点都取自设备 `capture_logs` 里的真实原文（按 " / " 切回去即可复原），
 * 不是手搓的假数据。
 */
class V48JdReceiptTest {

    /** 12-06 06:40:07 那条真实页面：实付 ¥209.47，页面下方是推荐商品流 */
    private val jdNodes = listOf(
        "支付成功",
        "京东支付¥209.47，共优惠¥11.03",
        "查看订单",
        "下单抽抽乐",
        "活动规则",
        "恭喜你，抽中3项奖励",
        "5京豆",
        "满1元享9折",
        "仅可购买3C配件部分商品",
        "无门槛 免费领",
        "优越者M.2 NVMe硬盘阵列盒双盘位电脑外置m2固态硬盘RAID存储对拷盒克隆拷贝盒Mac外接硬盘读取盒S1247A",
        "店铺超2万人已回购",
        "人民币455.05 补贴到手价 已售1万+",
        "¥455.05",
        "补贴到手价",
        "加入购物车按钮",
        "不感兴趣",
        "12万人已被店铺种草",
        "人民币540.55 补贴到手价 已售1000+",
        "¥540.55",
        "返回",
        "回首页",
    )

    @Test
    fun `京东实付金额取支付行，不取推荐卡到手价`() {
        val out = ScreenPageParser.analyze("com.jingdong.app.mall", jdNodes)
        assertTrue("应该识别为结果页，实际 $out", out is ScreenPageParser.Outcome.Ok)
        val parsed = (out as ScreenPageParser.Outcome.Ok).parsed
        assertEquals("实付 ¥209.47，不是推荐卡的 ¥455.05", 20_947L, parsed.amountCents)
    }

    @Test
    fun `京东商户名取不到真名时回落为京东，不拿抽奖活动名充数`() {
        val out = ScreenPageParser.analyze("com.jingdong.app.mall", jdNodes) as ScreenPageParser.Outcome.Ok
        assertEquals("京东", out.parsed.merchant)
    }

    @Test
    fun `京东这笔的分类应是购物`() {
        val parsed = (ScreenPageParser.analyze("com.jingdong.app.mall", jdNodes)
            as ScreenPageParser.Outcome.Ok).parsed
        val category = TransactionParser.guessCategory(
            parsed.sourceApp, parsed.merchant, parsed.rawText, parsed.type
        )
        assertEquals("购物", category)
    }

    @Test
    fun `只有推荐卡没有支付行时，绝不把卡片价当实付`() {
        val nodes = listOf(
            "支付成功",
            "查看订单",
            "人民币455.05 补贴到手价 已售1万+",
            "¥455.05",
            "补贴到手价",
            "加入购物车按钮",
        )
        val out = ScreenPageParser.analyze("com.jingdong.app.mall", nodes)
        val cents = (out as? ScreenPageParser.Outcome.Ok)?.parsed?.amountCents
        assertTrue("宁可不记，也不能记成推荐卡价（实际 $cents）", cents != 45_505L)
    }

    @Test
    fun `占位商户页面滚动始终属于已提交的同一个会话`() {
        val sessions = PaymentPageSession()
        val page = requireNotNull(sessions.begin("com.jingdong.app.mall", emptySet()))
        sessions.finish(page, committed = true)
        org.junit.Assert.assertNull(sessions.begin("com.jingdong.app.mall", emptySet()))
    }

    @Test
    fun `同金额新付款页面会话不受旧页面屏蔽`() {
        val sessions = PaymentPageSession()
        val page = requireNotNull(sessions.begin("com.jingdong.app.mall", emptySet()))
        sessions.finish(page, committed = true)
        sessions.leavePage("com.jingdong.app.mall")
        org.junit.Assert.assertNotNull(sessions.begin("com.jingdong.app.mall", emptySet()))
    }

    @Test
    fun `京东支付行里的共优惠金额不会被当成实付`() {
        val nodes = listOf("支付成功", "京东支付¥88.00，共优惠¥12.00", "查看订单")
        val out = ScreenPageParser.analyze("com.jingdong.app.mall", nodes) as ScreenPageParser.Outcome.Ok
        assertEquals(8_800L, out.parsed.amountCents)
    }

    @Test
    fun `原始采集文本仍完整保留，方便事后复盘`() {
        val out = ScreenPageParser.analyze("com.jingdong.app.mall", jdNodes) as ScreenPageParser.Outcome.Ok
        assertNotNull(out.parsed.rawText)
        assertTrue(out.parsed.rawText.contains("209.47"))
    }
}
