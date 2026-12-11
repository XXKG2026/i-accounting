package com.qinkun.accountbook

import com.qinkun.accountbook.data.TxType
import com.qinkun.accountbook.service.TransactionParser
import org.junit.Assert.*
import org.junit.Test

class AlipayDebitDirectionTest {
    private fun parse(text: String, title: String = "自动缴费进度通知") =
        TransactionParser.parse("com.eg.android.AlipayGphone", title, listOf(text))

    @Test fun confirmedAutopayDebitWithExpectedSettlementIsExpense() {
        val parsed = requireNotNull(parse("你的示例自来水公司（户号：SYNTHETIC）水费自动缴费扣款成功（金额23.45元），已发送机构处理，预计次日23点前到账"))
        assertEquals(2345L, parsed.amountCents)
        assertEquals(TxType.EXPENSE, parsed.type)
    }
    @Test fun expectedArrivalWithoutCompletedDebitIsNotIncome() {
        assertNull(parse("水费23.45元已发送机构处理，预计次日23点前到账"))
    }
    @Test fun realRefundAndReceiptRemainIncome() {
        for (text in listOf("退款成功23.45元", "收到转账23.45元，已到账", "收款成功23.45元")) {
            assertEquals(text, TxType.INCOME, requireNotNull(parse(text, "交易提醒")).type)
        }
    }
    @Test fun completedDebitCannotBeReversedBySettlementStatus() {
        assertEquals(TxType.EXPENSE, requireNotNull(parse("水费自动缴费扣款成功（金额23.45元），机构已到账")).type)
    }
    @Test fun pendingDebitAndExpectedRefundAreNotCompletedTransactions() {
        assertNull(parse("自动缴费扣款处理中，金额23.45元，预计次日到账"))
        assertNull(parse("退款处理中，金额23.45元，预计次日到账", "交易提醒"))
    }
    @Test fun actualDepositRemainsIncome() {
        assertEquals(TxType.INCOME, requireNotNull(parse("到账23.45元", "交易提醒")).type)
    }
}
