package com.qinkun.accountbook

import com.qinkun.accountbook.data.CaptureIdentity
import com.qinkun.accountbook.data.CategorySum
import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TransactionDao
import com.qinkun.accountbook.data.TwinRules
import com.qinkun.accountbook.data.TxType
import com.qinkun.accountbook.service.ScreenPageParser
import com.qinkun.accountbook.service.TransactionParser
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 三条线上原文对应的采集、判页、金额、商户和 DAO 查重回归。 */
class V46Test {

    private val meituan = "com.sankuai.meituan"

    private val receiptNoticeNodes = listOf(
        "您已成功付款28.00元",
        "您的美团订单已支付成功，点击查看详情>",
    )

    private val paymentReceiptNodes = listOf(
        "支付成功", "¥28.00", "支付方式", "招商银行信用卡(7161)",
        "本单使用【信用卡】支付成功", "您已达标(43/43)次", "02", "：", "59",
        "1次奶茶免单", "屏蔽", "↓", "今日下单奖励", "10", "元",
    )

    private val recommendationPageNodes = listOf(
        "支付成功", "预计011:50-12:050送达", "商家正在备餐", "订单详情", "1", "成长值+28",
        "收货后到账", "查看权益", "美团外卖", "外卖福利派送中", "团购", "<500m",
        "云酱酱·云南小锅米线【傣味酸汤】金汤百香果小锅米", "本店热销第 2 名", "回头客 490",
        "¥", "15", ".", "99", "4 折", "半年售 2 千+", "闪购", "27分钟",
        "农夫山泉 饮用天然水", "3", "50", "第 1 件价", "月售 100+", "佳佳超市（麓山店）",
        "外卖", "15分钟", "...", "首页",
    )

    @Test
    fun receiptNoticeAndPaymentPageWithoutSharedEvidenceRemainSeparate() = runBlocking {
        val notice = requireNotNull(
            TransactionParser.parse(meituan, receiptNoticeNodes[0], receiptNoticeNodes.drop(1))
        )
        val outcome = ScreenPageParser.analyze(meituan, paymentReceiptNodes)
        assertTrue("付款回执页应被识别: $outcome", outcome is ScreenPageParser.Outcome.Ok)
        val page = (outcome as ScreenPageParser.Outcome.Ok).parsed
        assertEquals(2800L, notice.amountCents)
        assertEquals(notice.amountCents, page.amountCents)

        val firstAt = 11 * 60 * 60 * 1000L + 18 * 60 * 1000L + 53_000L
        val noticeTx = Transaction(
            amountCents = notice.amountCents,
            type = notice.type,
            category = "购物",
            merchant = notice.merchant,
            sourceApp = notice.sourceApp,
            note = notice.note,
            occurredAt = firstAt,
            rawText = receiptNoticeNodes.joinToString(" / "),
        )
        val pageTx = Transaction(
            amountCents = page.amountCents,
            type = page.type,
            category = "餐饮",
            merchant = page.merchant,
            sourceApp = page.sourceApp,
            note = page.note,
            occurredAt = firstAt + 9_800L,
            rawText = paymentReceiptNodes.joinToString(" / "),
        )
        val dao = InMemoryTwinDao()

        assertEquals(1L, dao.insertIfNew(noticeTx))
        assertFalse("同额、近时、占位商户均不是共享订单证据", TwinRules.isTwin(noticeTx, pageTx))
        assertEquals(2L, dao.insertIfNew(pageTx))
        assertEquals(2, dao.rows.size)
        assertEquals(page.merchant, dao.rows.last().merchant)
        assertEquals(page.note, dao.rows.last().note)
    }

    @Test
    fun recommendationFeedPage_isNotAResultPage() {
        assertTrue(
            ScreenPageParser.analyze(meituan, recommendationPageNodes) is
                ScreenPageParser.Outcome.NotResultPage
        )
    }

    @Test
    fun distanceTag_isNeverChosenAsMerchant() {
        val merchant = ScreenPageParser.extractMerchant(
            recommendationPageNodes, anchorIdx = 0, preferBackward = true
        )
        assertNotEquals("<500m", merchant)
    }

    @Test
    fun recommendationIntegersAndSplitDecimal_areNotAmounts() {
        assertNull(ScreenPageParser.extractAmount(recommendationPageNodes, anchorIdx = 0))
    }

    @Test
    fun placeholderPaymentsAtNinetySecondsWithoutEvidenceBothSurvive() = runBlocking {
        val first = Transaction(
            amountCents = 2800, type = TxType.EXPENSE, merchant = "美团（未识别商户）",
            sourceApp = "美团", occurredAt = 1_000_000L,
            rawText = receiptNoticeNodes.joinToString(" / "),
        )
        val second = first.copy(
            id = 0, merchant = "美团", category = "餐饮", note = "美团 付款 · 招商银行信用卡(7161)",
            occurredAt = first.occurredAt + 90_000L,
            rawText = paymentReceiptNodes.joinToString(" / "),
        )
        val dao = InMemoryTwinDao()
        assertEquals(1L, dao.insertIfNew(first))
        assertEquals(2L, dao.insertIfNew(second))
        assertEquals(2, dao.rows.size)
        assertEquals(second.note, dao.rows.last().note)
    }

    @Test
    fun unprovenPlaceholderPaymentSurvivesOtherSameAmountCandidates() = runBlocking {
        val first = Transaction(
            amountCents = 2800, type = TxType.EXPENSE, merchant = "美团（未识别商户）",
            sourceApp = "美团", occurredAt = 1_000_000L,
            rawText = receiptNoticeNodes.joinToString(" / "),
        )
        val dao = InMemoryTwinDao()
        dao.insert(first)
        repeat(6) { index ->
            dao.insert(
                Transaction(
                    amountCents = 2800, type = TxType.EXPENSE, merchant = "其他商户$index",
                    sourceApp = "京东", occurredAt = first.occurredAt + 80_000L + index * 1_000L,
                )
            )
        }
        val second = first.copy(
            id = 0, merchant = "美团", note = "美团 付款 · 招商银行信用卡(7161)",
            occurredAt = first.occurredAt + 90_000L,
            rawText = paymentReceiptNodes.joinToString(" / "),
        )

        assertEquals(8L, dao.insertIfNew(second))
        assertEquals(8, dao.rows.size)
        assertEquals(second.note, dao.rows.first { it.merchant == "美团" }.note)
    }

    @Test
    fun distinctRealMerchantsAtTwentySeconds_remainTwoTransactions() = runBlocking {
        val first = Transaction(
            amountCents = 500, type = TxType.EXPENSE, merchant = "云酱酱·云南小锅米线",
            sourceApp = "美团", occurredAt = 1_000_000L, rawText = recommendationPageNodes.joinToString(" / "),
        )
        val second = first.copy(
            id = 0, merchant = "佳佳超市（麓山店）", occurredAt = first.occurredAt + 20_000L,
            rawText = paymentReceiptNodes.joinToString(" / "),
        )
        val dao = InMemoryTwinDao()
        assertFalse(TwinRules.isTwin(first, second))
        assertEquals(1L, dao.insertIfNew(first))
        assertEquals(2L, dao.insertIfNew(second))
        assertEquals(2, dao.rows.size)
    }

    /** Executes TransactionDao's real insertIfNew default method with a small in-memory DAO. */
    private class InMemoryTwinDao : TransactionDao {
        val rows = mutableListOf<Transaction>()
        private var nextId = 1L
        private val identities = mutableMapOf<String, Long>()
        override suspend fun findIdentity(identity: String): Transaction? = identities[identity]?.let { byId(it) }
        override suspend fun moveIdentities(fromId: Long, targetId: Long) {
            identities.entries.filter { it.value == fromId }.forEach { it.setValue(targetId) }
        }
        override suspend fun insertCaptureDiagnostic(log: com.qinkun.accountbook.data.CaptureLog): Long = 1L
        override suspend fun channelIdentities(id: Long): List<String> = identities.filter { it.value == id && it.key.startsWith("channel:") }.keys.toList()
        override suspend fun hasIdentity(identity: String): Boolean = identities.containsKey(identity)

        // v4.6 证据 / 待确认：这组测试只看账目行数，证据和事项落进内存列表即可
        val evidence = mutableListOf<com.qinkun.accountbook.data.CaptureEvidence>()
        val reviews = mutableListOf<com.qinkun.accountbook.data.ReviewItem>()
        override suspend fun insertEvidence(evidence: com.qinkun.accountbook.data.CaptureEvidence): Long {
            val e = evidence.copy(id = this.evidence.size + 1L); this.evidence += e; return e.id
        }
        override suspend fun updateEvidence(evidence: com.qinkun.accountbook.data.CaptureEvidence) {
            val i = this.evidence.indexOfFirst { it.id == evidence.id }; if (i >= 0) this.evidence[i] = evidence
        }
        override suspend fun evidenceById(id: Long) = evidence.firstOrNull { it.id == id }
        override suspend fun evidenceFor(txId: Long) = evidence.filter { it.transactionId == txId }
        override suspend fun evidenceByDigest(txId: Long, digest: String) =
            evidence.firstOrNull { it.transactionId == txId && it.eventDigest == digest }
        override suspend fun moveEvidence(fromId: Long, targetId: Long) {
            evidence.replaceAll { if (it.transactionId == fromId) it.copy(transactionId = targetId) else it }
        }
        override suspend fun moveIdentity(identity: String, targetId: Long) {
            if (identities.containsKey(identity)) identities[identity] = targetId
        }
        override suspend fun insertReview(item: com.qinkun.accountbook.data.ReviewItem): Long {
            val r = item.copy(id = reviews.size + 1L); reviews += r; return r.id
        }
        override suspend fun updateReview(item: com.qinkun.accountbook.data.ReviewItem) {
            val i = reviews.indexOfFirst { it.id == item.id }; if (i >= 0) reviews[i] = item
        }
        override suspend fun reviewById(id: Long) = reviews.firstOrNull { it.id == id }
        override fun openReviews(): Flow<List<com.qinkun.accountbook.data.ReviewItem>> = emptyFlow()
        override fun openSuspectCount(): Flow<Int> = emptyFlow()
        override suspend fun openReviewsFor(txId: Long) =
            reviews.filter { it.status == "OPEN" && (it.primaryTxId == txId || it.otherTxId == txId) }
        override suspend fun repointReviewPrimary(fromId: Long, targetId: Long) {
            reviews.replaceAll { if (it.primaryTxId == fromId) it.copy(primaryTxId = targetId) else it }
        }
        override suspend fun repointReviewOther(fromId: Long, targetId: Long) {
            reviews.replaceAll { if (it.otherTxId == fromId) it.copy(otherTxId = targetId) else it }
        }
        override suspend fun closeSelfReviews(now: Long) {
            reviews.replaceAll { if (it.status == "OPEN" && it.primaryTxId == it.otherTxId) it.copy(status = "MERGED", resolvedAt = now) else it }
        }
        override suspend fun openSuspectReviews(): List<com.qinkun.accountbook.data.ReviewItem> =
            reviews.filter { it.status == "OPEN" && it.kind == "SUSPECT_DUPLICATE" }
        override suspend fun orderIdentities(id: Long): List<String> = identities.filter { it.value == id && it.key.startsWith("order:") }.keys.toList()
        override suspend fun insertIdentity(identity: CaptureIdentity): Long {
            if (identities.containsKey(identity.identity)) return -1L
            identities[identity.identity] = identity.transactionId
            return identities.size.toLong()
        }

        override fun all(): Flow<List<Transaction>> = emptyFlow()
        override fun between(from: Long, to: Long): Flow<List<Transaction>> = emptyFlow()
        override fun sumByType(type: TxType, from: Long, to: Long): Flow<Long> = emptyFlow()
        override fun groupByCategory(type: TxType, from: Long, to: Long): Flow<List<CategorySum>> = emptyFlow()

        override suspend fun findTwinCandidates(
            amount: Long, from: Long, to: Long, center: Long
        ): List<Transaction> = rows
            .filter { it.amountCents == amount && it.occurredAt in from..to }
            .sortedBy { kotlin.math.abs(it.occurredAt - center) }

        // v4.9 同页面重扫候选：同来源 + 同商户 + 同方向
        override suspend fun findRescanCandidates(
            sourceApp: String, merchant: String, type: TxType, from: Long, to: Long, center: Long
        ): List<Transaction> = rows
            .filter { it.sourceApp == sourceApp && it.merchant == merchant &&
                it.type == type && it.occurredAt in from..to }
            .sortedBy { kotlin.math.abs(it.occurredAt - center) }

        // v4.9 采集通道标记：假 DAO 不模拟通道，返回空即"通道未知"，规则 4 不触发
        override suspend fun kindIdentities(id: Long): List<String> = emptyList()

        override suspend fun insert(tx: Transaction): Long {
            val id = nextId++
            rows += tx.copy(id = id)
            return id
        }

        override suspend fun insertAll(list: List<Transaction>): List<Long> = list.map { insert(it) }
        override suspend fun suspiciousIncomeMerchants(type: TxType): List<Transaction> = emptyList()
        override suspend fun byId(id: Long): Transaction? = rows.firstOrNull { it.id == id }

        override suspend fun update(tx: Transaction) {
            val i = rows.indexOfFirst { it.id == tx.id }
            if (i >= 0) rows[i] = tx
        }

        override suspend fun delete(tx: Transaction) { rows.remove(tx) }
        override suspend fun deleteById(id: Long) { rows.removeAll { it.id == id } }
        override suspend fun frequentMerchants(limit: Int): List<String> = emptyList()
        override suspend fun learnedCategory(merchant: String, type: TxType): String? = null
        override suspend fun allOnce(): List<Transaction> = rows.toList()
        override suspend fun lastTxAt(): Long? = rows.maxOfOrNull { it.occurredAt }
        override suspend fun recentCategories(type: TxType, since: Long): List<String> = emptyList()
    }
}
