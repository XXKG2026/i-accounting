package com.qinkun.accountbook

import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TwinRules
import com.qinkun.accountbook.data.TxType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TwinRulesCorrectnessTest {
    private val first = Transaction(
        amountCents = 2800, type = TxType.EXPENSE, merchant = "面馆甲",
        sourceApp = "美团", occurredAt = 1_000_000L,
    )

    private fun assertIndependent(a: Transaction, b: Transaction) {
        assertFalse(TwinRules.isTwin(a, b))
        assertFalse(TwinRules.isTwin(b, a))
    }

    @Test fun differentRealMerchantsOneSecondApartRemainIndependent() {
        assertIndependent(first, first.copy(merchant = "书店乙", occurredAt = 1_001_000L))
    }

    @Test fun differentRealMerchantsAcrossPaymentChannelRemainIndependent() {
        assertIndependent(first, first.copy(sourceApp = "支付宝", merchant = "书店乙", occurredAt = 1_020_000L))
    }

    @Test fun differentRealMerchantsAcrossPaymentChannelOneSecondApartRemainIndependent() {
        assertIndependent(first, first.copy(sourceApp = "支付宝", merchant = "书店乙", occurredAt = 1_001_000L))
    }

    @Test fun sameMerchantWithoutOrderEvidenceRemainsIndependent() {
        assertIndependent(first, first.copy(occurredAt = 1_020_000L))
    }
    @Test fun merchantSubstringDoesNotProveSameTransaction() {
        assertIndependent(first, first.copy(merchant = "面馆甲分店", occurredAt = 1_020_000L))
    }
    @Test fun placeholdersDoNotProveSameTransaction() {
        assertIndependent(first.copy(merchant = "美团"), first.copy(merchant = "美团（未识别商户）", occurredAt = 1_090_000L))
    }
    @Test fun sameExplicitOrderWithinSourceCanMerge() {
        assertTrue(TwinRules.isTwin(first.copy(rawText = "订单号 SYNTHETIC0001"), first.copy(rawText = "支付成功 / 订单号：SYNTHETIC0001")))
    }
    @Test fun differentOrdersNeverMergeEvenAtSameMerchant() {
        assertIndependent(first.copy(rawText = "订单号 SYNTHETIC0001"), first.copy(rawText = "订单号 SYNTHETIC0002"))
    }
    @Test fun genericOrderNumbersAreScopedToTheirApp() {
        assertIndependent(first.copy(rawText = "订单号 SYNTHETIC0001"), first.copy(sourceApp = "支付宝", rawText = "订单号 SYNTHETIC0001"))
    }
    @Test fun explicitPaymentProviderIdCanLinkPlatformAndPaymentChannel() {
        assertTrue(TwinRules.isTwin(first.copy(rawText = "支付宝交易号 SYNTHETIC0001"), first.copy(sourceApp = "支付宝", rawText = "支付宝交易号 SYNTHETIC0001")))
    }
    @Test fun orderLabelAndValueCanBeSeparateAccessibilityNodes() {
        assertTrue(TwinRules.isTwin(first.copy(rawText = "订单号 / SYNTHETIC0001"), first.copy(rawText = "订单号：SYNTHETIC0001")))
    }
    @Test fun ambiguousOrderListIsNotSinglePaymentEvidence() {
        assertIndependent(first.copy(rawText = "订单号 SYNTHETIC0001 / 订单号 SYNTHETIC0002"), first.copy(rawText = "订单号 SYNTHETIC0001"))
    }
    @Test fun paymentProviderLabelCannotContradictSourceChannel() {
        assertIndependent(first.copy(rawText = "支付宝交易号 SYNTHETIC0001"), first.copy(sourceApp = "微信", rawText = "支付宝交易号 SYNTHETIC0001"))
    }
    @Test fun sharedOrderDoesNotOverrideDifferentRealMerchants() {
        assertIndependent(first.copy(rawText = "订单号 SYNTHETIC0001"), first.copy(merchant = "面馆甲分店", rawText = "订单号 SYNTHETIC0001"))
    }

    @Test fun mergeRetainsRealMerchantFromPaymentChannelInEitherArrivalOrder() {
        val platform = first.copy(merchant = "美团", category = "其他", rawText = "支付宝交易号 SYNTHETIC0001")
        val channel = first.copy(sourceApp = "支付宝", merchant = "面馆甲", category = "餐饮", rawText = "支付宝交易号 SYNTHETIC0001")
        for ((a, b) in listOf(platform to channel, channel to platform)) {
            val merged = TwinRules.merge(a, b)
            org.junit.Assert.assertEquals("面馆甲", merged.merchant)
            org.junit.Assert.assertEquals("餐饮", merged.category)
            org.junit.Assert.assertEquals("美团", merged.sourceApp)
        }
    }

    @Test fun maskedOrderPrefixIsNotCompleteOrderEvidence() {
        assertIndependent(first.copy(rawText = "订单号 SYNTHETIC****0001"), first.copy(rawText = "订单号 SYNTHETIC****0002"))
    }

}

