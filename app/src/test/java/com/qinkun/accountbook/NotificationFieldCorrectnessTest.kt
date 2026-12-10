package com.qinkun.accountbook

import com.qinkun.accountbook.service.TransactionParser
import org.junit.Assert.*
import org.junit.Test

class NotificationFieldCorrectnessTest {
    private val short = "付款成功，向合成商户付款19.90元。" + "合成备注".repeat(11)
    private val expanded = short + "请查收支付凭证。"
    @Test fun containingBigTextDoesNotDoubleNotificationLength() {
        val single = requireNotNull(TransactionParser.parse("com.eg.android.AlipayGphone", "交易提醒", listOf(expanded)))
        val combined = TransactionParser.parse("com.eg.android.AlipayGphone", "交易提醒", listOf(short, expanded))
        assertNotNull(combined)
        assertEquals(single, combined)
    }
    @Test fun containingFieldsInReverseOrderParseTheSamePayment() {
        val single = requireNotNull(TransactionParser.parse("com.eg.android.AlipayGphone", "交易提醒", listOf(expanded)))
        assertEquals(single, TransactionParser.parse("com.eg.android.AlipayGphone", "交易提醒", listOf(expanded, short, expanded)))
    }
    @Test fun longChatRemainsRejected() {
        assertNull(TransactionParser.parse("com.tencent.mm", "合成联系人", listOf("支付成功只是聊天例子".repeat(20))))
    }
    @Test fun containingSummaryFieldKeepsExplicitCurrentReceiptAmount() {
        val parsed = TransactionParser.parse("com.eg.android.AlipayGphone", "交易提醒",
            listOf("成功收款19.90元", "今日第3笔收款，成功收款19.90元"))
        assertNotNull(parsed)
        assertEquals(1990L, parsed!!.amountCents)
        assertEquals(com.qinkun.accountbook.data.TxType.INCOME, parsed.type)
    }
    @Test fun cancelledOrderWithSuccessfulRefundRecordsTheRefund() {
        val parsed = TransactionParser.parse("com.eg.android.AlipayGphone", "交易提醒", listOf("订单已取消，退款成功19.90元"))
        assertNotNull(parsed)
        assertEquals(1990L, parsed!!.amountCents)
        assertEquals(com.qinkun.accountbook.data.TxType.INCOME, parsed.type)
    }

    @Test fun refundWithThousandsSeparatorKeepsFullAmount() {
        val parsed = TransactionParser.parse("com.eg.android.AlipayGphone", "交易提醒", listOf("退款成功¥1,299.00"))
        assertEquals(129900L, requireNotNull(parsed).amountCents)
    }
    @Test fun conditionalRefundStatementIsNotMoneyReceived() {
        assertNull(TransactionParser.parse("com.eg.android.AlipayGphone", "交易提醒",
            listOf("退款申请已提交，退款成功后19.90元将原路退回")))
    }
    @Test fun aggregateReceiptDoesNotOverrideExplicitCurrentDeposit() {
        val parsed = TransactionParser.parse("com.eg.android.AlipayGphone", "交易提醒",
            listOf("今日累计，已成功收款500.00元，本次到账19.90元"))
        assertEquals(1990L, requireNotNull(parsed).amountCents)
    }
    @Test fun successfulRefundAfterCancellationCanHaveSeparateAmountClause() {
        val parsed = TransactionParser.parse("com.eg.android.AlipayGphone", "交易提醒",
            listOf("订单已取消，退款成功，退款金额19.90元"))
        assertEquals(1990L, requireNotNull(parsed).amountCents)
        assertEquals(com.qinkun.accountbook.data.TxType.INCOME, parsed.type)
    }

    @Test fun failedPaymentWithUnsuccessfulRefundIsNotSuccessfulRefundIncome() {
        assertNull(TransactionParser.parse("com.eg.android.AlipayGphone", "交易提醒", listOf("支付失败，未退款成功19.90元")))
    }

}
