package com.qinkun.accountbook

import com.qinkun.accountbook.service.NotifyLogSummary
import com.qinkun.accountbook.util.PiiMasker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P1PiiAndLogMaskTest {

    @Test
    fun groupedPhonesAreMaskedWithoutTouchingAmounts() {
        val masked = PiiMasker.mask("备注 138-0000-0000，备用 139 1234 5678，金额 1,234 元")
        assertFalse(masked.contains("138-0000-0000"))
        assertFalse(masked.contains("0000"))
        assertFalse(masked.contains("139 1234 5678"))
        assertTrue(masked.contains("1,234"))
    }

    @Test
    fun masksPhoneAcrossFiveHundredCharacterBoundaryBeforeTruncating() {
        val full = "a".repeat(497) + "138-0000-0000" + " tail"
        val stored = PiiMasker.mask(full).take(500)
        assertFalse(stored.contains("138"))
        assertFalse(stored.contains("0000"))
    }

    @Test
    fun masksPhoneInRemarkField() {
        val remark = PiiMasker.mask("备注 138-0000-0000")
        assertTrue(remark.startsWith("备注 "))
        assertFalse(remark.contains("138-0000-0000"))
        assertFalse(remark.contains("0000"))
    }

    @Test
    fun notificationLogSummaryNeverIncludesPrivateInputs() {
        val title = "张敏 138-0000-0000"
        val rawText = "身份证 11010519491231002X 支付详情"
        val merchant = "敏感商户星河珠宝"
        val summary = NotifyLogSummary.build("SUCCESS", "RECORDED", 1234L, 2)
        assertFalse(summary.contains(title))
        assertFalse(summary.contains(rawText))
        assertFalse(summary.contains(merchant))
        assertFalse(summary.contains("138-0000-0000"))
        assertFalse(summary.contains("11010519491231002X"))
        assertTrue(summary.contains("status=SUCCESS"))
        assertTrue(summary.contains("amountCents=1234"))
    }
}
