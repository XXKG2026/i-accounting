package com.qinkun.accountbook.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import kotlin.math.abs

@Dao
interface TransactionDao {

    @Query("SELECT * FROM transactions ORDER BY occurredAt DESC")
    fun all(): Flow<List<Transaction>>

    @Query("SELECT * FROM transactions WHERE occurredAt BETWEEN :from AND :to ORDER BY occurredAt DESC")
    fun between(from: Long, to: Long): Flow<List<Transaction>>

    @Query("SELECT COALESCE(SUM(amountCents), 0) FROM transactions WHERE type = :type AND occurredAt BETWEEN :from AND :to")
    fun sumByType(type: TxType, from: Long, to: Long): Flow<Long>

    @Query("SELECT category, COALESCE(SUM(amountCents), 0) AS total FROM transactions WHERE type = :type AND occurredAt BETWEEN :from AND :to GROUP BY category ORDER BY total DESC")
    fun groupByCategory(type: TxType, from: Long, to: Long): Flow<List<CategorySum>>

    /** 同金额、时间相邻的候选（不限来源 App，由 [TwinRules] 判定是不是同一笔） */
    @Query(
        """SELECT * FROM transactions
           WHERE amountCents = :amount
             AND occurredAt BETWEEN :from AND :to
           ORDER BY ABS(occurredAt - :center)"""
    )
    suspend fun findTwinCandidates(amount: Long, from: Long, to: Long, center: Long): List<Transaction>

    @Insert
    suspend fun insert(tx: Transaction): Long

    /**
     * 批量插入。导入几千条历史账单时逐条 insert 会是几千个事务，
     * 慢到用户以为卡死；一次走一个事务，几秒就完。
     */
    @Insert
    suspend fun insertAll(list: List<Transaction>): List<Long>

    @Query("SELECT t.* FROM transactions t INNER JOIN capture_identities c ON c.transactionId = t.id WHERE c.identity = :identity LIMIT 1")
    suspend fun findIdentity(identity: String): Transaction?

    @Query("SELECT identity FROM capture_identities WHERE transactionId = :id AND identity LIKE 'order:%'")
    suspend fun orderIdentities(id: Long): List<String>

    @Query("SELECT identity FROM capture_identities WHERE transactionId = :id AND identity LIKE 'channel:%'")
    suspend fun channelIdentities(id: Long): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM capture_identities WHERE identity = :identity)")
    suspend fun hasIdentity(identity: String): Boolean

    @Query("UPDATE capture_identities SET transactionId = :targetId WHERE transactionId = :fromId")
    suspend fun moveIdentities(fromId: Long, targetId: Long)

    @Insert(onConflict = androidx.room.OnConflictStrategy.IGNORE)
    suspend fun insertIdentity(identity: CaptureIdentity): Long

    @Insert
    suspend fun insertCaptureDiagnostic(log: CaptureLog): Long

    /** Event replay and explicit order aliases are registered atomically with the business write. */
    @androidx.room.Transaction
    suspend fun insertIfNew(
        tx: Transaction,
        eventId: String? = null,
        orderKeys: Set<String> = TwinRules.orderKeys(tx),
        channel: CaptureChannel? = null,
    ): Long {
        // Text (including the empty string), merchant and time are not collection identities.
        var eventKey = eventId?.takeIf { it.isNotBlank() }?.let {
            "event:${tx.sourceApp}:${tx.type}:${tx.amountCents}:${TwinRules.digest(it)}"
        }
        // Legacy callers and captures without a durable event ID cannot use the heuristic.
        val captureChannel = channel?.takeIf { tx.sourceApp == "支付宝" && eventKey != null }
        suspend fun canAttach(existing: Transaction): Boolean = captureChannel == null ||
            channelIdentities(existing.id).none { it.split(':')[1] == captureChannel.name }
        suspend fun withinChannelWindow(existing: Transaction): Boolean {
            if (captureChannel == null) return true
            val identities = channelIdentities(existing.id)
            if (identities.isEmpty()) return true // Preserve explicit-order compatibility for legacy rows.
            val times = identities.map { it.split(':')[2].toLong() } + tx.occurredAt
            return times.max() - times.min() <= CaptureChannel.WINDOW_MS
        }
        suspend fun markChannel(id: Long) {
            if (captureChannel != null && canAttach(tx.copy(id = id))) {
                val digest = TwinRules.digest(eventId!!)
                val identity = "channel:${captureChannel.name}:${tx.occurredAt}:$digest" +
                    if (TwinRules.hasAmbiguousOrders(tx)) ":blocked" else ""
                if (!hasIdentity(identity)) insertIdentity(CaptureIdentity(identity, id))
            }
        }
        suspend fun mergeCapture(existing: Transaction, fresh: Transaction): Transaction {
            val merged = TwinRules.merge(existing, fresh)
            // There is no reliable legacy flag distinguishing an automatic category from a user's
            // choice (including “其他”). Preserve the saved category for tracked Alipay captures.
            return if (captureChannel != null || channelIdentities(existing.id).isNotEmpty())
                merged.copy(category = existing.category) else merged
        }
        val orders = orderKeys.map { "order:${tx.type}:${tx.amountCents}:$it" }
        val orderPrefix = "order:${tx.type}:${tx.amountCents}:"
        suspend fun conflictsWith(existing: Transaction): Boolean = TwinRules.conflictingOrderKeys(
            orderIdentities(existing.id).filter { it.startsWith(orderPrefix) }.map { it.removePrefix(orderPrefix) }.toSet(), orderKeys,
        )
        var previousEvent = eventKey?.let { findIdentity(it) }
        if (previousEvent != null && conflictsWith(previousEvent)) {
            // Some apps update one notification slot without changing its post time. A different
            // complete order in the same namespace is explicit evidence of another payment.
            eventKey += ":order-revision:" + TwinRules.digest(orderKeys.sorted().joinToString("|"))
            previousEvent = findIdentity(eventKey!!)
        }
        val replay = previousEvent
        if (replay != null) {
            // A repeat callback may supply an order number that was absent on first render.
            val owners = orders.mapNotNull { findIdentity(it) }
            val other = owners.filter { it.id != replay.id }.distinctBy { it.id }.singleOrNull()
            if (other != null && owners.all { it.id == other.id } &&
                TwinRules.compatibleEvidence(replay, other) && !conflictsWith(other) &&
                channelIdentities(replay.id).map { it.split(':')[1] }.intersect(
                    channelIdentities(other.id).map { it.split(':')[1] }.toSet()).isEmpty() &&
                !TwinRules.conflictingOrderKeys(
                    orderIdentities(replay.id).map { it.removePrefix(orderPrefix) }.toSet(),
                    orderIdentities(other.id).map { it.removePrefix(orderPrefix) }.toSet(),
                )) {
                // Explicit late evidence can reconcile two captures already committed in either
                // order. Move every replay alias before removing the redundant ledger row.
                update(mergeCapture(mergeCapture(replay, other), tx))
                moveIdentities(other.id, replay.id)
                deleteById(other.id)
                orders.forEach { insertIdentity(CaptureIdentity(it, replay.id)) }
            } else if (owners.all { it.id == replay.id }) {
                orders.forEach { insertIdentity(CaptureIdentity(it, replay.id)) }
                if (TwinRules.compatibleEvidence(replay, tx)) {
                    update(mergeCapture(replay, tx))
                }
            }
            markChannel(replay.id)
            return -1L
        }
        val matches = orders.mapNotNull { findIdentity(it) }.distinctBy { it.id }
        // Contradictory aliases must not silently select whichever order happened to be first.
        val candidate = matches.singleOrNull()
        val strong = candidate?.takeIf {
            TwinRules.compatibleEvidence(it, tx) && !conflictsWith(it) && canAttach(it) && withinChannelWindow(it)
        }
        val fallback = if (matches.isEmpty() && captureChannel != null &&
            !TwinRules.hasAmbiguousOrders(tx)) {
            findTwinCandidates(tx.amountCents, tx.occurredAt - CaptureChannel.WINDOW_MS,
                tx.occurredAt + CaptureChannel.WINDOW_MS, tx.occurredAt).filter { old ->
                val identities = channelIdentities(old.id)
                val times = identities.mapNotNull { it.split(':').getOrNull(2)?.toLongOrNull() } + tx.occurredAt
                old.sourceApp == "支付宝" && old.type == tx.type &&
                    TwinRules.compatibleMerchants(old, tx) && !conflictsWith(old) &&
                    identities.isNotEmpty() && identities.none { it.endsWith(":blocked") } &&
                    // 时间窗只能把「一条通知 + 一个页面」配成一对。已有两路证据的账目不再吸收第三路：
                    // 几秒内三笔同额付款各走一路时，链式合并会把真实的独立付款吞掉。
                    identities.mapNotNull { it.split(':').getOrNull(1) }.distinct().size < 2 && canAttach(old) &&
                    times.maxOrNull()!! - times.minOrNull()!! <= CaptureChannel.WINDOW_MS
            }
        } else emptyList()
        if (fallback.size > 1) insertCaptureDiagnostic(CaptureLog(
            at = tx.occurredAt, sourceApp = tx.sourceApp, title = "支付宝通道关联",
            text = "channel=${captureChannel?.name}; candidates=${fallback.map { it.id }}",
            success = false, reason = "alipay_channel_ambiguous: 保留独立账目，候选不唯一",
        ))
        val twin = strong ?: fallback.singleOrNull()
        val id = if (twin != null) {
            update(mergeCapture(twin, tx))
            twin.id
        } else insert(tx)
        markChannel(id)
        (orders + listOfNotNull(eventKey)).forEach { insertIdentity(CaptureIdentity(it, id)) }
        return if (twin != null) -1L else id
    }

    /**
     * v4.1 历史修复用：旧版把「你已成功收款」抠成「你已成功」当商户名，
     * 这里把这些收入记录捞出来重算商户名和备注。
     */
    @Query(
        """SELECT * FROM transactions
           WHERE type = :type AND sourceApp != '手动'
             AND (merchant LIKE '%成功%' OR merchant LIKE '你已%' OR merchant LIKE '已%'
                  OR merchant LIKE '%未识别%' OR merchant IN ('支付宝', '微信'))"""
    )
    suspend fun suspiciousIncomeMerchants(type: TxType): List<Transaction>

    @Query("SELECT * FROM transactions WHERE id = :id LIMIT 1")
    suspend fun byId(id: Long): Transaction?

    @Update
    suspend fun update(tx: Transaction)

    @Delete
    suspend fun delete(tx: Transaction)

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun deleteById(id: Long)

    /**
     * 常用商户 —— 手动补录时给个快捷列表。
     * 按"记过几次"排序，同次数时取最近用过的。
     */
    @Query(
        """SELECT merchant FROM transactions
           WHERE merchant != '' AND merchant != '手动记账'
           GROUP BY merchant
           ORDER BY COUNT(*) DESC, MAX(occurredAt) DESC
           LIMIT :limit"""
    )
    suspend fun frequentMerchants(limit: Int = 12): List<String>

    /**
     * 商户分类记忆：这个商户以前被分到过哪一类，就沿用哪一类。
     *
     * 为什么要它：像「天外山」这种供应商名字，词库里不可能有，只能靠
     * 主人手动改一次来教。查的是历史流水里该商户出现最多的分类，
     * 手动改过的记录本身就是"教学样本"。
     *
     * 排除「其他」：那是兜底的默认值，不是主人主动选的。
     *
     * 不排除「手动」：手动补一笔「天外山 → 餐饮」，下次自动抓到天外山就该沿用餐饮。
     * 之前排除了手动记录，导致「手动教一次」根本不管用。
     *
     * v4.0：按收支方向分开记。以前不分方向，在京东买过东西（购物）之后，
     * 京东的退款也会沿用「购物」—— 而「购物」根本不是收入分类，统计页收入侧
     * 会冒出一个不存在的分类，编辑框里也选不中。
     */
    @Query(
        """SELECT category FROM transactions
           WHERE merchant = :merchant AND type = :type
             AND category != '' AND category != '其他'
           GROUP BY category
           ORDER BY COUNT(*) DESC, MAX(occurredAt) DESC
           LIMIT 1"""
    )
    suspend fun learnedCategory(merchant: String, type: TxType): String?

    /** 导出用：一次性拿全部流水（列表页用的是 Flow，这里要快照） */
    @Query("SELECT * FROM transactions ORDER BY occurredAt")
    suspend fun allOnce(): List<Transaction>

    /** 最后一条记账的时间 —— 判断"这次离开支付 App 之后有没有已经记上" */
    @Query("SELECT MAX(occurredAt) FROM transactions")
    suspend fun lastTxAt(): Long?

    /**
     * 最近用过的分类（按笔数降序），用来把高频分类排到选择列表前面。
     */
    @Query(
        """SELECT category FROM transactions
           WHERE type = :type AND occurredAt >= :since
           GROUP BY category
           ORDER BY COUNT(*) DESC"""
    )
    suspend fun recentCategories(type: TxType, since: Long): List<String>
}

data class CategorySum(val category: String, val total: Long)
