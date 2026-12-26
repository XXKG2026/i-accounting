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

    /**
     * v4.9 同页面重扫候选：同一 App、同一商户、同方向，时间窗口内已记的账目。
     * 付款页重绘会把同一笔再采一次，金额还可能读错（18.49 → 18.32），按金额查不到，只能按商户查。
     */
    @Query(
        """SELECT * FROM transactions
           WHERE sourceApp = :sourceApp
             AND merchant = :merchant
             AND type = :type
             AND occurredAt BETWEEN :from AND :to
           ORDER BY ABS(occurredAt - :center)"""
    )
    suspend fun findRescanCandidates(
        sourceApp: String, merchant: String, type: TxType, from: Long, to: Long, center: Long,
    ): List<Transaction>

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

    /** v4.9 [CaptureChannel.GENERIC_NOTIFICATION] / [CaptureChannel.GENERIC_PAGE] 采集通道标记 */
    @Query("SELECT identity FROM capture_identities WHERE transactionId = :id AND identity LIKE 'kind:%' ORDER BY identity")
    suspend fun kindIdentities(id: Long): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM capture_identities WHERE identity = :identity)")
    suspend fun hasIdentity(identity: String): Boolean

    @Query("UPDATE capture_identities SET transactionId = :targetId WHERE transactionId = :fromId")
    suspend fun moveIdentities(fromId: Long, targetId: Long)

    @Insert(onConflict = androidx.room.OnConflictStrategy.IGNORE)
    suspend fun insertIdentity(identity: CaptureIdentity): Long

    @Insert
    suspend fun insertCaptureDiagnostic(log: CaptureLog): Long

    // ---------------- v4.6：采集证据 ----------------

    @Insert
    suspend fun insertEvidence(evidence: CaptureEvidence): Long

    @Update
    suspend fun updateEvidence(evidence: CaptureEvidence)

    @Query("SELECT * FROM capture_evidence WHERE id = :id LIMIT 1")
    suspend fun evidenceById(id: Long): CaptureEvidence?

    @Query("SELECT * FROM capture_evidence WHERE transactionId = :txId ORDER BY observedAt, id")
    suspend fun evidenceFor(txId: Long): List<CaptureEvidence>

    @Query("SELECT * FROM capture_evidence WHERE transactionId = :txId AND eventDigest = :digest LIMIT 1")
    suspend fun evidenceByDigest(txId: Long, digest: String): CaptureEvidence?

    @Query("UPDATE capture_evidence SET transactionId = :targetId WHERE transactionId = :fromId")
    suspend fun moveEvidence(fromId: Long, targetId: Long)

    @Query("UPDATE capture_identities SET transactionId = :targetId WHERE identity = :identity")
    suspend fun moveIdentity(identity: String, targetId: Long)

    // ---------------- v4.6：待确认事项 ----------------

    @Insert
    suspend fun insertReview(item: ReviewItem): Long

    @Update
    suspend fun updateReview(item: ReviewItem)

    @Query("SELECT * FROM review_items WHERE id = :id LIMIT 1")
    suspend fun reviewById(id: Long): ReviewItem?

    @Query("SELECT * FROM review_items WHERE status = 'OPEN' ORDER BY createdAt DESC, id DESC")
    fun openReviews(): Flow<List<ReviewItem>>

    @Query("SELECT COUNT(*) FROM review_items WHERE status = 'OPEN' AND kind = 'SUSPECT_DUPLICATE'")
    fun openSuspectCount(): Flow<Int>

    @Query("SELECT * FROM review_items WHERE status = 'OPEN' AND (primaryTxId = :txId OR otherTxId = :txId)")
    suspend fun openReviewsFor(txId: Long): List<ReviewItem>

    @Query("UPDATE review_items SET primaryTxId = :targetId WHERE primaryTxId = :fromId")
    suspend fun repointReviewPrimary(fromId: Long, targetId: Long)

    @Query("UPDATE review_items SET otherTxId = :targetId WHERE otherTxId = :fromId")
    suspend fun repointReviewOther(fromId: Long, targetId: Long)

    @Query("UPDATE review_items SET status = 'MERGED', resolvedAt = :now WHERE status = 'OPEN' AND primaryTxId = otherTxId")
    suspend fun closeSelfReviews(now: Long)

    @Query("SELECT * FROM review_items WHERE status = 'OPEN' AND kind = 'SUSPECT_DUPLICATE'")
    suspend fun openSuspectReviews(): List<ReviewItem>

    /**
     * 合并之后可能出现「同一对账目挂了两条待确认」或「主次顺序颠倒」。
     * 去重、按时间归位；重复的那条标成 SUPERSEDED，不再打扰用户。
     */
    @androidx.room.Transaction
    suspend fun normalizeSuspects(now: Long) {
        val seen = HashSet<Pair<Long, Long>>()
        for (r in openSuspectReviews()) {
            val other = r.otherTxId ?: continue
            val a = byId(r.primaryTxId) ?: continue
            val b = byId(other) ?: continue
            val older = if (a.occurredAt <= b.occurredAt) a.id else b.id
            val newer = if (older == a.id) b.id else a.id
            val key = minOf(older, newer) to maxOf(older, newer)
            if (!seen.add(key)) {
                updateReview(r.copy(status = ReviewItem.SUPERSEDED, resolvedAt = now))
            } else if (older != r.primaryTxId || newer != other) {
                updateReview(r.copy(primaryTxId = older, otherTxId = newer))
            }
        }
    }

    /** Event replay and explicit order aliases are registered atomically with the business write. */
    @androidx.room.Transaction
    suspend fun insertIfNewOutcome(
        tx: Transaction,
        eventId: String? = null,
        orderKeys: Set<String> = TwinRules.orderKeys(tx),
        channel: CaptureChannel? = null,
        /** 非支付宝通道的证据标记（[CaptureChannel.GENERIC_NOTIFICATION] / [CaptureChannel.GENERIC_PAGE]） */
        sourceKind: String? = null,
        now: Long = System.currentTimeMillis(),
    ): CaptureOutcome {
        val eventDigest = eventId?.takeIf { it.isNotBlank() }?.let { TwinRules.digest(it) } ?: ""
        val evidenceChannel = channel?.name ?: sourceKind ?: CaptureChannel.UNKNOWN
        val pageFpIdentity = if (sourceKind == CaptureChannel.GENERIC_PAGE)
            TwinRules.pageFingerprintKey(tx)?.let { "$it:${tx.occurredAt / 86_400_000L}" } else null
        // 这次采集新登记的身份：拆分时要原样搬到分出来的那笔
        val registered = mutableListOf<String>()
        suspend fun register(identity: String, id: Long) {
            if (insertIdentity(CaptureIdentity(identity, id)) != -1L) registered += identity
        }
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
                if (!hasIdentity(identity)) register(identity, id)
            }
        }
        // v4.9 采集通道标记（通知 / 付款页）：同一笔付款可被两条通道各记一次，
        // 只有「通道不同」才允许自动合并——同通道的两次采集由 PaymentCaptureSession 负责。
        suspend fun markKind(id: Long) {
            // 已被合并的行保留它原本的通道标记，不再追加本次的——一行只认一个采集通道，
            // 否则后续 kindIdentities 会返回两个值，配对时可能取错。
            if (sourceKind != null && kindIdentities(id).isEmpty()) {
                val identity = "kind:$sourceKind:$id"
                if (!hasIdentity(identity)) register(identity, id)
            }
        }
        suspend fun snapshot(txId: Long, decision: String, reason: String) = CaptureEvidence(
            transactionId = txId, eventDigest = eventDigest, channel = evidenceChannel,
            observedAt = tx.occurredAt, amountCents = tx.amountCents, type = tx.type,
            merchant = tx.merchant, category = tx.category, note = tx.note,
            sourceApp = tx.sourceApp, rawText = tx.rawText, decision = decision, reason = reason,
            identities = registered.joinToString("\n"),
        )
        /** 同一事件的后续回调补登记了身份（迟到的订单号）：并进原证据，拆分时一起搬走 */
        suspend fun appendToEvidence(txId: Long) {
            if (eventDigest.isBlank() || registered.isEmpty()) return
            val ev = evidenceByDigest(txId, eventDigest) ?: return
            val merged = (ev.identities.lines() + registered).filter { it.isNotBlank() }.distinct()
            updateEvidence(ev.copy(identities = merged.joinToString("\n")))
        }
        /**
         * 同一事件重绘（页面再次渲染、商户从「未识别」变成真名）：把新内容写回那条证据。
         * 不写回的话，用户之后拆开自动合并，重绘带来的文本和商户会两边都没有。
         */
        suspend fun refreshEvidence(txId: Long, fresh: Transaction) {
            if (eventDigest.isBlank()) return
            val ev = evidenceByDigest(txId, eventDigest) ?: return
            val raw = listOf(ev.rawText, fresh.rawText).filter { it.isNotBlank() }.distinct()
                .joinToString(System.lineSeparator())
            val merchant = if (TwinRules.isRealMerchant(fresh.merchant) && !TwinRules.isRealMerchant(ev.merchant))
                fresh.merchant else ev.merchant
            val note = listOf(ev.note, fresh.note).filter { it.isNotBlank() }.distinct().joinToString(" · ")
            updateEvidence(ev.copy(rawText = raw, merchant = merchant, note = note))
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
                // 证据和待确认事项要先挪过来，否则删行时被 CASCADE 一起删掉
                moveEvidence(other.id, replay.id)
                repointReviewPrimary(other.id, replay.id)
                repointReviewOther(other.id, replay.id)
                closeSelfReviews(now)
                deleteById(other.id)
                orders.forEach { register(it, replay.id) }
            } else if (owners.all { it.id == replay.id }) {
                orders.forEach { register(it, replay.id) }
                if (TwinRules.compatibleEvidence(replay, tx)) {
                    update(mergeCapture(replay, tx))
                }
            }
            markChannel(replay.id)
            markKind(replay.id)
            if (pageFpIdentity != null) register(pageFpIdentity, replay.id)
            appendToEvidence(replay.id)
            refreshEvidence(replay.id, tx)
            normalizeSuspects(now)
            return CaptureOutcome(-1L, CaptureOutcome.REPLAY, "同一采集事件，已处理", targetId = replay.id)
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
        // 同一张付款页被切回后台再打开/从最近任务重进：页面指纹一致时直接归到原行，不再新增。
        // 订单号冲突的候选不算；12 小时内候选不唯一也不压，避免吞掉两笔同店同额真付款。
        val pageRevisit = if (strong == null && fallback.isEmpty() &&
            sourceKind == CaptureChannel.GENERIC_PAGE && pageFpIdentity != null && !TwinRules.hasAmbiguousOrders(tx)
        ) {
            val key = pageFpIdentity.substringBeforeLast(':')
            val day = tx.occurredAt / 86_400_000L
            val found = mutableListOf<Transaction>()
            for (d in (day - 1)..(day + 1)) findIdentity("$key:$d")?.let { found += it }
            val hits = found.distinctBy { it.id }.filter { old ->
                val gap = abs(old.occurredAt - tx.occurredAt)
                val orderEvidence = TwinRules.orderKeys(old).intersect(TwinRules.orderKeys(tx)).isNotEmpty()
                val timeEvidence = TwinRules.paymentTimeKeys(old).intersect(TwinRules.paymentTimeKeys(tx)).isNotEmpty()
                // Identical merchant/amount/success chrome is a reusable template, not
                // proof of replay across sessions. Require an independent order or payment
                // time before suppressing a later page capture.
                gap in CaptureChannel.PAGE_REVISIT_MIN_GAP_MS..CaptureChannel.PAGE_REVISIT_WINDOW_MS &&
                    !conflictsWith(old) && (orderEvidence || timeEvidence ||
                        evidenceFor(old.id).any { ev ->
                            ev.channel == CaptureChannel.GENERIC_NOTIFICATION ||
                                ev.channel == CaptureChannel.ALIPAY_TRADE_NOTIFICATION.name ||
                                ev.channel == CaptureChannel.ALIPAY_AUTOPAY_SUCCESS_NOTIFICATION.name
                        })
            }
            if (hits.size > 1) insertCaptureDiagnostic(CaptureLog(
                at = tx.occurredAt, sourceApp = tx.sourceApp, title = "付款页指纹关联",
                text = "candidates=${hits.map { it.id }}",
                success = false, reason = "page_revisit_ambiguous: 候选不唯一，保留独立账目",
            ))
            hits.singleOrNull()
        } else null
        if (pageRevisit != null) {
            if (TwinRules.compatibleEvidence(pageRevisit, tx)) update(mergeCapture(pageRevisit, tx))
            (orders + listOfNotNull(eventKey)).forEach { register(it, pageRevisit.id) }
            register(pageFpIdentity!!, pageRevisit.id)
            return CaptureOutcome(-1L, CaptureOutcome.REPLAY, "同一付款页再次展示（页面指纹一致），已跳过", targetId = pageRevisit.id)
        }

        // v4.9 通用通道关联（支付宝之外）：美团/微信等同样存在「一笔付款被两路采集」，
        // 旧逻辑只在支付宝双通道内做归并，其余场景一律记两条。命中即自动合并，
        // 同时写一条 AUTO_MERGED 待确认项，用户可一键拆开。
        // 只对真实自动采集（sourceKind 非空）生效：手动记账、导入、裸调用一律不参与。
        val generic = if (strong == null && fallback.isEmpty() && sourceKind != null &&
            !TwinRules.hasAmbiguousOrders(tx)) {
            val byAmount = findTwinCandidates(
                tx.amountCents, tx.occurredAt - CaptureChannel.GENERIC_WINDOW_MS,
                tx.occurredAt + CaptureChannel.GENERIC_WINDOW_MS, tx.occurredAt,
            )
            // 付款页重绘会把同一笔再采一次，金额还可能读错，按金额查不到，得按商户查
            val byMerchant = if (TwinRules.isRealMerchant(tx.merchant))
                findRescanCandidates(
                    tx.sourceApp, tx.merchant.trim(), tx.type,
                    tx.occurredAt - CaptureChannel.RESCAN_WINDOW_MS,
                    tx.occurredAt + CaptureChannel.RESCAN_WINDOW_MS, tx.occurredAt,
                ) else emptyList()
            val candidates = (byAmount + byMerchant).distinctBy { it.id }
            val hits = mutableListOf<Transaction>()
            for (old in candidates) {
                if (old.id == tx.id || conflictsWith(old)) continue
                // 候选的采集通道（通知 / 付款页）：同 App 只有通道不同才允许合并
                val oldKind = kindIdentities(old.id).firstOrNull()?.split(':')?.getOrNull(1)
                if (TwinRules.genericRuleOf(old, tx, oldKind, sourceKind) != null) hits += old
            }
            hits
        } else emptyList()
        if (generic.size > 1) insertCaptureDiagnostic(CaptureLog(
            at = tx.occurredAt, sourceApp = tx.sourceApp, title = "通用通道关联",
            text = "candidates=${generic.map { it.id }}",
            success = false, reason = "generic_ambiguous: 候选不唯一，保留独立账目",
        ))
        val genericTwin = generic.singleOrNull()

        // 跨时段「通知 + 付款页」补配：真机上付款页可能在几十分钟、数小时后被补抓或重开，
        // 2 秒自动合并窗根本够不着。这里只把「尚未配过另一通道」的不同通道记录配对，
        // 且候选必须唯一；结果写 AUTO_MERGED 待确认项，误判可在界面一键拆开。
        suspend fun hasKindEvidence(id: Long, kind: String): Boolean = evidenceFor(id).any { ev ->
            if (kind == CaptureChannel.GENERIC_PAGE)
                ev.channel == CaptureChannel.GENERIC_PAGE || ev.channel == CaptureChannel.ALIPAY_RESULT_PAGE.name
            else
                ev.channel == CaptureChannel.GENERIC_NOTIFICATION ||
                    ev.channel == CaptureChannel.ALIPAY_TRADE_NOTIFICATION.name ||
                    ev.channel == CaptureChannel.ALIPAY_AUTOPAY_SUCCESS_NOTIFICATION.name
        }
        val lateCross = if (strong == null && fallback.isEmpty() && genericTwin == null &&
            sourceKind != null && !TwinRules.hasAmbiguousOrders(tx)
        ) {
            val candidates = findTwinCandidates(
                tx.amountCents, tx.occurredAt - CaptureChannel.LATE_CROSS_CHANNEL_WINDOW_MS,
                tx.occurredAt + CaptureChannel.LATE_CROSS_CHANNEL_WINDOW_MS, tx.occurredAt,
            ).distinctBy { it.id }
            val hits = mutableListOf<Transaction>()
            for (old in candidates) {
                if (old.id == tx.id || old.sourceApp == "手动" || old.sourceApp != tx.sourceApp) continue
                if (!TwinRules.compatibleEvidence(old, tx) || conflictsWith(old)) continue
                if (listOf(old, tx).any { it.rawText.contains("退款") || it.note.contains("退款") }) continue
                val oldKind = kindIdentities(old.id).firstOrNull()?.split(':')?.getOrNull(1) ?: continue
                if (oldKind == sourceKind || hasKindEvidence(old.id, sourceKind)) continue
                hits += old
            }
            hits
        } else emptyList()
        if (lateCross.size > 1) insertCaptureDiagnostic(CaptureLog(
            at = tx.occurredAt, sourceApp = tx.sourceApp, title = "跨时段通道关联",
            text = "candidates=${lateCross.map { it.id }}",
            success = false, reason = "late_cross_ambiguous: 候选不唯一，保留独立账目",
        ))
        val lateCrossTwin = lateCross.singleOrNull()
        val twin = strong ?: fallback.singleOrNull() ?: genericTwin ?: lateCrossTwin
        // 合并原因要在登记本次通道之前算：只看对方已有的证据
        val twinChannels = twin?.let { channelIdentities(it.id) }.orEmpty()
        val id = if (twin != null) {
            // 规则 1（一收一支）合并后必须落在「支出」上：收入那条是截止进度通知的方向误判
            val merged = if (genericTwin != null &&
                TwinRules.genericRuleOf(genericTwin, tx) == TwinRules.DIRECTION_CLASH)
                TwinRules.merge(twin, tx).copy(type = if (twin.type == TxType.EXPENSE) twin.type else tx.type)
            else mergeCapture(twin, tx)
            update(merged)
            twin.id
        } else insert(tx)
        markChannel(id)
        markKind(id)
        if (pageFpIdentity != null) register(pageFpIdentity, id)
        (orders + listOfNotNull(eventKey)).forEach { register(it, id) }

        val thisLabel = CaptureChannel.labelOf(evidenceChannel)
        if (twin != null) {
            val heuristic = strong == null
            val rule = genericTwin?.let { TwinRules.genericRuleOf(it, tx) }
            val reason = when {
                !heuristic -> "订单号一致，和 #${twin.id} 是同一笔"
                lateCrossTwin != null -> {
                    val gapMin = abs(twin.occurredAt - tx.occurredAt) / 60_000L
                    "自动合并：通知与付款页跨时段关联，相隔 ${gapMin} 分钟（无订单号，信息已合并）"
                }
                rule != null -> {
                    val gap = abs(twin.occurredAt - tx.occurredAt)
                    "自动合并：和 #${twin.id} 相隔 $gap 毫秒，" + when (rule) {
                        TwinRules.DIRECTION_CLASH -> "金额一致但方向相反，判为同一笔（保留支出）"
                        TwinRules.CROSS_APP -> "不同 App 记了同一笔，金额和方向一致"
                        TwinRules.SAME_APP_CHANNEL -> "同一笔付款被通知和付款页各记了一次"
                        TwinRules.PAGE_RESCAN -> "同一付款页被重复采集，保留先到的金额"
                        else -> "金额和方向一致"
                    }
                }
                else -> {
                    val others = twinChannels.mapNotNull { it.split(':').getOrNull(1) }.distinct()
                        .joinToString("、") { CaptureChannel.labelOf(it) }
                    val times = twinChannels.mapNotNull { it.split(':').getOrNull(2)?.toLongOrNull() }
                    val gap = times.maxOfOrNull { abs(it - tx.occurredAt) } ?: 0L
                    "自动合并：$others + $thisLabel，相隔 $gap 毫秒，金额和方向一致，没有订单号"
                }
            }
            val evidenceId = insertEvidence(snapshot(twin.id, CaptureEvidence.MERGED, reason))
            // 没有订单号的合并是推断：列进「待确认」，给用户拆开的机会
            if (heuristic) insertReview(ReviewItem(
                kind = ReviewItem.AUTO_MERGED, primaryTxId = twin.id, otherTxId = null,
                evidenceId = evidenceId, reason = reason, createdAt = now,
            ))
            return CaptureOutcome(-1L,
                if (heuristic) CaptureOutcome.AUTO_MERGED else CaptureOutcome.ORDER_MERGED,
                reason, targetId = twin.id)
        }

        insertEvidence(snapshot(id, CaptureEvidence.INSERTED,
            if (fallback.size > 1) "新记一笔：附近有 ${fallback.size} 笔同额记录，分不清是哪笔，未合并"
            else "新记一笔（$thisLabel）"))

        // 疑似重复：证据不够合并，但金额、方向一致且时间接近 —— 不合并，交给用户确认。
        // 覆盖：同一付款页离开再进入、自动合并窗口外才到的第二路采集、候选不唯一。
        var suspects = 0
        if (eventKey != null) {
            val nearby = findTwinCandidates(
                tx.amountCents, tx.occurredAt - CaptureChannel.SUSPECT_WINDOW_MS,
                tx.occurredAt + CaptureChannel.SUSPECT_WINDOW_MS, tx.occurredAt,
            ).filter { old -> old.id != id && TwinRules.compatibleEvidence(old, tx) && !conflictsWith(old) }
            val suspectPool = fallback + nearby + if (lateCross.size > 1) lateCross else emptyList()
            suspectPool.filter { it.id != id }.distinctBy { it.id }.take(CaptureChannel.MAX_SUSPECTS).forEach { old ->
                val gap = abs(old.occurredAt - tx.occurredAt)
                val older = if (old.occurredAt <= tx.occurredAt) old.id else id
                val newer = if (older == id) old.id else id
                insertReview(ReviewItem(
                    kind = ReviewItem.SUSPECT_DUPLICATE, primaryTxId = older, otherTxId = newer,
                    evidenceId = null, createdAt = now,
                    reason = "疑似重复：和 #${old.id} 金额、方向一致，相隔 ${gap / 1000} 秒，" +
                        if (fallback.any { it.id == old.id }) "附近同额记录不止一笔，没有自动合并"
                        else "证据不足以自动合并",
                ))
                suspects++
            }
        }
        if (suspects > 0) normalizeSuspects(now)
        return CaptureOutcome(id, CaptureOutcome.INSERTED,
            if (fallback.size > 1) "候选不唯一，保留独立账目" else "新记一笔",
            suspectCount = suspects, targetId = null)
    }

    /** 兼容旧调用：只要账目 id。新代码用 [insertIfNewOutcome] 拿决策结果。 */
    suspend fun insertIfNew(
        tx: Transaction,
        eventId: String? = null,
        orderKeys: Set<String> = TwinRules.orderKeys(tx),
        channel: CaptureChannel? = null,
        sourceKind: String? = null,
        now: Long = System.currentTimeMillis(),
    ): Long = insertIfNewOutcome(tx, eventId, orderKeys, channel, sourceKind, now).id

    /**
     * 把一次自动合并拆开：被并进来的那条证据按快照还原成独立的一笔，
     * 它登记过的身份一起搬走，之后它的重放回调会落到新账目上，不会再被并回去。
     * 返回新账目的 id；拆不了返回 null。
     */
    @androidx.room.Transaction
    suspend fun splitAutoMerge(reviewId: Long, now: Long = System.currentTimeMillis()): Long? {
        val review = reviewById(reviewId) ?: return null
        if (review.status != ReviewItem.OPEN || review.kind != ReviewItem.AUTO_MERGED) return null
        val ev = review.evidenceId?.let { evidenceById(it) } ?: return null
        val owner = byId(ev.transactionId) ?: return null
        val remaining = evidenceFor(owner.id).filter { it.id != ev.id }
        if (remaining.isEmpty()) return null

        val newId = insert(Transaction(
            amountCents = ev.amountCents, type = ev.type, category = ev.category,
            merchant = ev.merchant, sourceApp = ev.sourceApp, note = ev.note,
            occurredAt = ev.observedAt, rawText = ev.rawText, createdAt = now,
        ))
        ev.identities.lines().filter { it.isNotBlank() }.forEach { moveIdentity(it, newId) }
        updateEvidence(ev.copy(transactionId = newId, decision = CaptureEvidence.SPLIT,
            reason = "已拆开：从 #${owner.id} 分出（原因：${ev.reason}）"))

        // 原账目只去掉「来自被拆证据」的部分；用户改过的分类、备注保持不动
        fun onlyFromSplit(value: String, pick: (CaptureEvidence) -> String) =
            value == pick(ev) && remaining.none { pick(it) == value }
        val merchant = if (onlyFromSplit(owner.merchant) { it.merchant })
            remaining.map { it.merchant }.firstOrNull { TwinRules.isRealMerchant(it) } ?: remaining.first().merchant
        else owner.merchant
        val sourceApp = if (onlyFromSplit(owner.sourceApp) { it.sourceApp }) remaining.first().sourceApp else owner.sourceApp
        // 备注按「 · 」段落拆：只去掉确实来自被拆证据、且别的证据没有的段落
        val splitNote = ev.note.split(" · ").filter { it.isNotBlank() }.toSet()
        val remainingNote = remaining.flatMap { it.note.split(" · ") }.filter { it.isNotBlank() }.toSet()
        val note = owner.note.split(" · ").filter { it.isNotBlank() }
            .filter { it !in splitNote || it in remainingNote }.joinToString(" · ")
        // 原文：其余证据的原文 + 任何证据都解释不了的孤儿行（老数据、手动补的内容）
        val allEvidenceLines = (remaining + ev).flatMap { it.rawText.lines() }.filter { it.isNotBlank() }.toSet()
        val orphanLines = owner.rawText.lines().filter { it.isNotBlank() && it !in allEvidenceLines }
        val raw = (remaining.map { it.rawText }.filter { it.isNotBlank() } + orphanLines)
            .distinct().joinToString(System.lineSeparator())
        val before = owner
        val after = owner.copy(merchant = merchant, sourceApp = sourceApp, note = note,
            rawText = raw.ifBlank { owner.rawText })
        update(after)
        updateReview(review.copy(status = ReviewItem.SPLIT, resolvedAt = now))
        insertCaptureDiagnostic(ManualAudit.log("拆分", before, after, now,
            extra = "新账目 #$newId"))
        return newId
    }

    /** 用户确认「疑似重复」是同一笔：并成较早那笔，较新那笔的证据、身份都搬过来后删除。 */
    @androidx.room.Transaction
    suspend fun mergeSuspect(reviewId: Long, now: Long = System.currentTimeMillis()): Long? {
        val review = reviewById(reviewId) ?: return null
        if (review.status != ReviewItem.OPEN || review.kind != ReviewItem.SUSPECT_DUPLICATE) return null
        val keep = byId(review.primaryTxId) ?: return null
        val drop = review.otherTxId?.let { byId(it) } ?: return null
        if (keep.amountCents != drop.amountCents || keep.type != drop.type) return null
        // 用户确认过的合并：分类以保留那笔为准（可能是用户改过的）
        val merged = TwinRules.merge(keep, drop).copy(category = keep.category)
        update(merged)
        moveIdentities(drop.id, keep.id)
        moveEvidence(drop.id, keep.id)
        repointReviewPrimary(drop.id, keep.id)
        repointReviewOther(drop.id, keep.id)
        updateReview(review.copy(otherTxId = keep.id, status = ReviewItem.MERGED, resolvedAt = now))
        normalizeSuspects(now)
        deleteById(drop.id)
        // 审计记「保留那笔的前后状态」，被删那笔写进 extra —— 只说后半段没法复盘
        insertCaptureDiagnostic(ManualAudit.log("合并", keep, merged, now,
            extra = "并入 #${drop.id}（${drop.yuanText} ${drop.merchant}）"))
        return keep.id
    }

    /** 用户确认是两笔 / 确认自动合并没问题：只改状态，不动账目 */
    @androidx.room.Transaction
    suspend fun resolveReview(reviewId: Long, status: String, now: Long = System.currentTimeMillis()): Boolean {
        val review = reviewById(reviewId) ?: return false
        if (review.status != ReviewItem.OPEN) return false
        updateReview(review.copy(status = status, resolvedAt = now))
        return true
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
