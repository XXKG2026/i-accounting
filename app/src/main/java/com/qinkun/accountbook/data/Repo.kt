package com.qinkun.accountbook.data

import android.content.Context
import com.qinkun.accountbook.service.OperationLogger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.Calendar

enum class Period(val label: String) {
    DAY("日"), WEEK("周"), MONTH("月"), YEAR("年")
}

class Repo(context: Context) {
    private val db = AppDatabase.get(context)
    private val dao = db.txDao()
    private val logDao = db.logDao()
    private val opLogDao = db.opLogDao()

    /** 统一的 APP 操作日志入口；失败只进 logcat，不影响业务 */
    val opLog = OperationLogger(opLogDao)

    fun all(): Flow<List<Transaction>> = dao.all()
    fun between(from: Long, to: Long): Flow<List<Transaction>> = dao.between(from, to)
    fun sumExpense(from: Long, to: Long): Flow<Long> = dao.sumByType(TxType.EXPENSE, from, to)
    fun sumIncome(from: Long, to: Long): Flow<Long> = dao.sumByType(TxType.INCOME, from, to)
    fun byCategory(type: TxType, from: Long, to: Long): Flow<List<CategorySum>> = dao.groupByCategory(type, from, to)

    suspend fun add(tx: Transaction) = dao.insert(tx)
    suspend fun addAll(list: List<Transaction>) = dao.insertAll(list)
    suspend fun allOnce(): List<Transaction> = dao.allOnce()
    suspend fun addIfNew(
        tx: Transaction, eventId: String? = null, orderKeys: Set<String> = TwinRules.orderKeys(tx),
        channel: CaptureChannel? = null, sourceKind: String? = null,
    ): Long = dao.insertIfNew(tx, eventId = eventId, orderKeys = orderKeys, channel = channel, sourceKind = sourceKind)

    /** 需要知道「新增 / 重放 / 订单号合并 / 自动合并」时用这个 */
    suspend fun addIfNewOutcome(
        tx: Transaction, eventId: String? = null, orderKeys: Set<String> = TwinRules.orderKeys(tx),
        channel: CaptureChannel? = null, sourceKind: String? = null,
    ): CaptureOutcome = dao.insertIfNewOutcome(
        tx, eventId = eventId, orderKeys = orderKeys, channel = channel, sourceKind = sourceKind
    )
    suspend fun remove(tx: Transaction) = dao.delete(tx)
    suspend fun update(tx: Transaction) = dao.update(tx)
    suspend fun byId(id: Long): Transaction? = dao.byId(id)

    suspend fun lastTxAt(): Long? = dao.lastTxAt()

    /**
     * v4.1 一次性修复：旧版收钱码收款被记成商户「你已成功」。
     * 用库里留着的原始通知重算商户名（老顾客/新顾客）和备注；用户手动改过的备注不动。
     * 返回修了几条。
     */
    suspend fun repairReceiptMerchants(): Int {
        var fixed = 0
        for (tx in dao.suspiciousIncomeMerchants(TxType.INCOME)) {
            val tag = com.qinkun.accountbook.service.TransactionParser.receiptTag(tx.rawText) ?: continue
            val note = tx.note.ifBlank {
                com.qinkun.accountbook.service.TransactionParser.extractNote(tx.rawText)
            }
            val category = if (tx.category == "其他" || tx.category == "转账") {
                com.qinkun.accountbook.service.TransactionParser.guessCategory(
                    tx.sourceApp, tag, tx.rawText, TxType.INCOME
                )
            } else tx.category
            dao.update(tx.copy(merchant = tag, note = note, category = category))
            fixed++
        }
        return fixed
    }

    /** 商户→分类的记忆（按收支方向分开）；null 表示这个商户在这个方向上还没被教过 */
    suspend fun learnedCategory(merchant: String, type: TxType): String? =
        if (merchant.isBlank()) null else dao.learnedCategory(merchant, type)

    // ---- 补录辅助 ----
    suspend fun frequentMerchants(limit: Int = 12): List<String> = dao.frequentMerchants(limit)
    suspend fun recentCategories(type: TxType, since: Long): List<String> = dao.recentCategories(type, since)

    // ---- 抓取日志 ----
    fun captureLogs(limit: Int = 100) = logDao.recent(limit)
    suspend fun addCaptureLog(log: CaptureLog) = logDao.insert(log)

    /**
     * 手动操作审计：用户对账目的补录/修改/删除都记进 capture_logs。
     *
     * 为什么：事后复盘时「这笔金额怎么变了」是黑盒。有了它，远程拉一次库就能看到
     * 谁在什么时候把 ¥455.05 改成了 ¥209.47。
     * 约定：sourceApp = "手动操作"、title 以「手动」开头 —— 和自动采集的记录区分开；
     * text 存人话摘要（App 里能读），reason 存结构化 JSON（供脚本分析）。
     */
    suspend fun auditManual(action: String, before: Transaction?, after: Transaction?) {
        if (after == null && before == null) return
        runCatching { logDao.insert(ManualAudit.log(action, before, after, System.currentTimeMillis())) }
    }

    // ---- v4.6：待确认 / 证据 / 健康检查 ----

    /** 一条待确认事项连同它涉及的账目、证据，给界面直接用 */
    data class ReviewEntry(
        val item: ReviewItem,
        val primary: Transaction?,
        val other: Transaction?,
        val primaryEvidence: List<CaptureEvidence>,
        val otherEvidence: List<CaptureEvidence>,
        val mergedEvidence: CaptureEvidence?,
    )

    fun openReviewEntries(): Flow<List<ReviewEntry>> =
        // 同时订阅账目表：账目被改、被后台采集更新时，待确认卡片要跟着刷新
        dao.openReviews().combine(dao.all()) { items, _ -> items }.map { items ->
        items.mapNotNull { item ->
            val primary = dao.byId(item.primaryTxId) ?: return@mapNotNull null
            val other = item.otherTxId?.let { dao.byId(it) }
            ReviewEntry(
                item = item, primary = primary, other = other,
                primaryEvidence = dao.evidenceFor(primary.id),
                otherEvidence = other?.let { dao.evidenceFor(it.id) }.orEmpty(),
                mergedEvidence = item.evidenceId?.let { dao.evidenceById(it) },
            )
        }
    }

    fun openSuspectCount(): Flow<Int> = dao.openSuspectCount()
    suspend fun evidenceFor(txId: Long): List<CaptureEvidence> = dao.evidenceFor(txId)
    suspend fun openReviewsFor(txId: Long): List<ReviewItem> = dao.openReviewsFor(txId)
    suspend fun splitAutoMerge(reviewId: Long): Long? {
        val newId = runCatching { dao.splitAutoMerge(reviewId) }.getOrNull()
        opLog.record(if (newId != null) OperationLevel.INFO else OperationLevel.WARN,
            OperationModule.DATABASE, OpEvent.TX_AUTO_MERGE_SPLIT,
            if (newId != null) OperationResult.SUCCESS else OperationResult.REJECTED,
            transactionId = newId, detail = mapOf("reviewId" to reviewId))
        return newId
    }

    suspend fun mergeSuspect(reviewId: Long): Long? {
        val kept = runCatching { dao.mergeSuspect(reviewId) }.getOrNull()
        opLog.record(if (kept != null) OperationLevel.INFO else OperationLevel.WARN,
            OperationModule.DATABASE, OpEvent.TX_REVIEW_MERGED,
            if (kept != null) OperationResult.SUCCESS else OperationResult.REJECTED,
            transactionId = kept, detail = mapOf("reviewId" to reviewId))
        return kept
    }

    suspend fun keepBoth(reviewId: Long): Boolean =
        resolveReview(reviewId, ReviewItem.KEPT_BOTH, OpEvent.TX_REVIEW_KEPT_BOTH)

    suspend fun ackAutoMerge(reviewId: Long): Boolean =
        resolveReview(reviewId, ReviewItem.ACKED, OpEvent.TX_REVIEW_ACKED)

    private suspend fun resolveReview(reviewId: Long, status: String, event: String): Boolean {
        val ok = runCatching { dao.resolveReview(reviewId, status) }.getOrDefault(false)
        opLog.record(if (ok) OperationLevel.INFO else OperationLevel.WARN, OperationModule.DATABASE,
            event, if (ok) OperationResult.SUCCESS else OperationResult.REJECTED,
            detail = mapOf("reviewId" to reviewId, "status" to status))
        return ok
    }

    data class CaptureHealth(
        val lastNotificationAt: Long?,
        val lastPageAt: Long?,
        val lastRecordedAt: Long?,
        val recorded7d: Int,
        val skipped7d: Int,
        val openSuspects: Int,
    )

    suspend fun captureHealth(now: Long = System.currentTimeMillis()): CaptureHealth {
        val since = now - 7L * 24 * 60 * 60 * 1000
        return CaptureHealth(
            lastNotificationAt = logDao.lastNotificationAt(),
            lastPageAt = logDao.lastPageAt(),
            lastRecordedAt = logDao.lastRecordedAt(),
            recorded7d = logDao.countRecordedSince(since),
            skipped7d = logDao.countSkippedSince(since),
            openSuspects = dao.openSuspectCount().first(),
        )
    }

    // ---- v4.7：APP 操作日志 ----

    fun operationLogs(limit: Int = 200): Flow<List<AppOperationLog>> = opLogDao.recent(limit)
    suspend fun operationLogsOnce(limit: Int = 500): List<AppOperationLog> = opLogDao.recentOnce(limit)
    suspend fun operationLogCount(): Int = runCatching { opLogDao.count() }.getOrDefault(0)
    suspend fun pruneOperationLogs(keepDays: Int = 7): Int = opLog.prune(keepDays)
    suspend fun clearOperationLogs(): Int = runCatching { opLogDao.clear() }.getOrDefault(0)

    /** 某 App 在 since 之后有没有「不像聊天」的通知（付款提醒的闸门） */
    suspend fun hasPaymentSignal(app: String, since: Long): Boolean =
        runCatching { logDao.countPaymentSignalsSince(app, since) > 0 }.getOrDefault(false)
    suspend fun pruneCaptureLogs(keepDays: Int = 7) {
        logDao.prune(System.currentTimeMillis() - keepDays * 24L * 60 * 60 * 1000)
    }
    suspend fun clearCaptureLogs() = logDao.clear()

    companion object {
        /**
         * 按周期算起止毫秒。offset 为 0 表示当前周期，-1 上一个周期。
         */
        fun rangeFor(
            period: Period,
            offset: Int,
            now: Long = System.currentTimeMillis(),
        ): Pair<Long, Long> {
            val c = Calendar.getInstance().apply { timeInMillis = now }
            // 先归零到当天 0 点
            c.set(Calendar.HOUR_OF_DAY, 0)
            c.set(Calendar.MINUTE, 0)
            c.set(Calendar.SECOND, 0)
            c.set(Calendar.MILLISECOND, 0)

            return when (period) {
                Period.DAY -> {
                    c.add(Calendar.DAY_OF_YEAR, offset)
                    val from = c.timeInMillis
                    c.add(Calendar.DAY_OF_YEAR, 1)
                    from to c.timeInMillis - 1
                }
                Period.WEEK -> {
                    // 归到本周一
                    val dow = c.get(Calendar.DAY_OF_WEEK)
                    val back = if (dow == Calendar.SUNDAY) 6 else dow - Calendar.MONDAY
                    c.add(Calendar.DAY_OF_YEAR, -back + offset * 7)
                    val from = c.timeInMillis
                    c.add(Calendar.DAY_OF_YEAR, 7)
                    from to c.timeInMillis - 1
                }
                Period.MONTH -> {
                    c.set(Calendar.DAY_OF_MONTH, 1)
                    c.add(Calendar.MONTH, offset)
                    val from = c.timeInMillis
                    c.add(Calendar.MONTH, 1)
                    from to c.timeInMillis - 1
                }
                Period.YEAR -> {
                    c.set(Calendar.DAY_OF_YEAR, 1)
                    c.add(Calendar.YEAR, offset)
                    val from = c.timeInMillis
                    c.add(Calendar.YEAR, 1)
                    from to c.timeInMillis - 1
                }
            }
        }

        /** 当天最后一毫秒（23:59:59.999） */
        private fun endOfDay(now: Long): Long {
            val c = Calendar.getInstance().apply { timeInMillis = now }
            c.set(Calendar.HOUR_OF_DAY, 23)
            c.set(Calendar.MINUTE, 59)
            c.set(Calendar.SECOND, 59)
            c.set(Calendar.MILLISECOND, 999)
            return c.timeInMillis
        }

        /**
         * 统计用的区间：**没走完的周期只算到今天为止**。
         *
         * 比如现在 2026-11-19：
         *   · 2026 年 → 1 月 1 日 ~ 11 月 19 日（不是 12 月 31 日）
         *   · 本月   → 11 月 1 日 ~ 11 月 19 日
         *   · 2027 年 → 起点已经在未来，给空区间，显示 0
         *   · 2025 年 → 已经过完，整年照算
         *
         * 上界取「今天 23:59:59」而不是「此刻」：`rangeFlow` 只在切换周期
         * 或跨天时重算，上界要是定死成某一刻，那一刻之后新记的账就永远
         * 进不了统计 —— 下午记的账晚上看不见，比空页面更糟。
         * 取到当天结束，今天全天都算，跨天时 tick 会自然重算。
         */
        fun rangeForStats(
            period: Period,
            offset: Int,
            now: Long = System.currentTimeMillis(),
        ): Pair<Long, Long> {
            val (from, to) = rangeFor(period, offset, now)
            // 整段都在未来（比如 2027 年）：还没发生，就是空
            if (from > now) return now to now - 1
            // 没走完的周期：去掉「未来那段」
            return from to minOf(to, endOfDay(now))
        }

        /** 区间的人类可读标题，如「2026 年 11 月」「11 月 10 日 — 11 月 16 日」 */
        fun rangeTitle(period: Period, offset: Int): String {
            val (from, to) = rangeFor(period, offset)
            val f = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
            val c = Calendar.getInstance().apply { timeInMillis = from }
            return when (period) {
                Period.DAY -> java.text.SimpleDateFormat("yyyy 年 M 月 d 日", java.util.Locale.CHINA).format(c.time)
                Period.WEEK -> {
                    val c2 = Calendar.getInstance().apply { timeInMillis = to }
                    java.text.SimpleDateFormat("M 月 d 日", java.util.Locale.CHINA).format(c.time) + " — " +
                        java.text.SimpleDateFormat("M 月 d 日", java.util.Locale.CHINA).format(c2.time)
                }
                Period.MONTH -> java.text.SimpleDateFormat("yyyy 年 M 月", java.util.Locale.CHINA).format(c.time)
                Period.YEAR -> c.get(Calendar.YEAR).toString() + " 年"
            }
        }
    }
}
