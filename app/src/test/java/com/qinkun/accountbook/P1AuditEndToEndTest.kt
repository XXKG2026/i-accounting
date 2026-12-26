package com.qinkun.accountbook

import androidx.room.Room
import com.qinkun.accountbook.data.AppDatabase
import com.qinkun.accountbook.data.CaptureChannel
import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TxType
import com.qinkun.accountbook.data.TwinRules
import com.qinkun.accountbook.service.ScreenPageParser
import com.qinkun.accountbook.service.TransactionParser
import com.qinkun.accountbook.util.PiiMasker
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 4.9.3 P1 跨模块黑盒审计回归。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class P1AuditEndToEndTest {
    private lateinit var db: AppDatabase

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build()
    }

    @After
    fun close() = db.close()

    @Test
    fun mixedNotifications_keepTransferIncomeAndPaidExpenseAmounts() {
        val transfer = TransactionParser.parse(
            "com.tencent.mm",
            "微信支付",
            listOf("余额1,000元，张三向您转账1,234.50元")
        )
        assertNotNull(transfer)
        assertEquals(123450L, transfer!!.amountCents)
        assertEquals(TxType.INCOME, transfer.type)

        val payment = TransactionParser.parse(
            "com.eg.android.AlipayGphone",
            "支付宝",
            listOf("已支付尾号1234银行卡，原价¥30.00，满100元立减10元，实付¥20.00")
        )
        assertNotNull(payment)
        assertEquals(2000L, payment!!.amountCents)
        assertEquals(TxType.EXPENSE, payment.type)

        val page = ScreenPageParser.analyze(
            "com.eg.android.AlipayGphone",
            listOf("支付成功", "原价 ¥30.00", "满100元立减10元", "实付 ¥20.00", "咖啡店", "付款方式", "完成")
        )
        assertTrue(page is ScreenPageParser.Outcome.Ok)
        assertEquals(2000L, (page as ScreenPageParser.Outcome.Ok).parsed.amountCents)
    }

    @Test
    fun maskedParsedTransaction_canBePreparedForDatabase() {
        val parsed = TransactionParser.parse(
            "com.eg.android.AlipayGphone",
            "支付宝",
            listOf("支付成功，实付¥20.00，咖啡店，联系电话138-0000-0000")
        )
        assertNotNull(parsed)
        assertEquals(2000L, parsed!!.amountCents)

        val maskedRaw = PiiMasker.mask(parsed.rawText).take(500)
        assertTrue(maskedRaw.length <= 500)
        assertFalse(maskedRaw.contains("138-0000-0000"))
        assertFalse(maskedRaw.contains("13800000000"))
        assertTrue(maskedRaw.contains("20.00"))

        val tx = Transaction(
            amountCents = parsed.amountCents,
            type = parsed.type,
            category = "餐饮",
            merchant = PiiMasker.mask(parsed.merchant),
            sourceApp = parsed.sourceApp,
            note = PiiMasker.mask(parsed.note),
            occurredAt = 1_800_000_000_000L,
            rawText = maskedRaw,
        )
        val outcome = runBlocking {
            db.txDao().insertIfNewOutcome(
                tx,
                eventId = "p1-audit-notification",
                orderKeys = TwinRules.orderKeys(tx),
                sourceKind = CaptureChannel.GENERIC_NOTIFICATION,
                now = tx.occurredAt,
            )
        }
        assertTrue(outcome.inserted)
        val stored = runBlocking { db.txDao().allOnce() }
        assertEquals(1, stored.size)
        assertEquals(2000L, stored.single().amountCents)
        assertFalse(stored.single().rawText.contains("138-0000-0000"))
    }
}
