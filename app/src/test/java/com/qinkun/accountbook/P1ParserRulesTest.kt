package com.qinkun.accountbook

import com.qinkun.accountbook.data.TxType
import com.qinkun.accountbook.service.TransactionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class P1ParserRulesTest {
    private fun p(text: String) = TransactionParser.parse("com.eg.android.AlipayGphone", "交易提醒", listOf(text))

    @Test fun grouped_amounts_parse_without_truncation() {
        assertEquals(123400L, p("消费 1,234元")!!.amountCents)
        assertEquals(100000L, p("消费1,000元")!!.amountCents)
    }

    @Test fun invalid_grouping_is_not_split() {
        assertNull(p("消费 12,34元"))
    }

    @Test fun card_tail_is_not_selected_over_real_payment() {
        assertEquals(2000L, p("已支付尾号1234银行卡，消费20元")!!.amountCents)
        assertEquals(123400L, p("消费1,234元")!!.amountCents)
    }

    @Test fun balance_only_applies_to_its_clause() {
        assertEquals(2000L, p("余额100元，消费20元")!!.amountCents)
        assertEquals(123400L, p("余额1,234元，消费20元")!!.amountCents)
    }

    @Test fun transfer_to_you_is_income_for_both_titles() {
        assertEquals(TxType.INCOME, p("张三向您转账50元")!!.type)
        assertEquals(TxType.INCOME, p("张三向你转账50元")!!.type)
    }

    @Test fun transfer_from_you_is_expense() {
        assertEquals(TxType.EXPENSE, p("您向张三转账50元")!!.type)
        assertEquals(TxType.EXPENSE, p("我向张三转账50元")!!.type)
    }

    @Test fun pure_threshold_promotion_is_dropped() {
        assertNull(p("消费满100元立减10元"))
    }

    @Test fun promotion_tail_keeps_real_payment() {
        assertEquals(9000L, p("消费立减后实付90元")!!.amountCents)
        assertEquals(1890L, p("你有一笔18.90元的支出，点击领取2个支付宝积分")!!.amountCents)
    }
}
