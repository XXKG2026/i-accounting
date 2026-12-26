package com.qinkun.accountbook.service

import android.app.Notification
import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.qinkun.accountbook.data.CaptureChannel
import com.qinkun.accountbook.data.CaptureLog
import com.qinkun.accountbook.data.OpEvent
import com.qinkun.accountbook.data.OperationLevel
import com.qinkun.accountbook.data.OperationModule
import com.qinkun.accountbook.data.OperationResult
import com.qinkun.accountbook.data.Repo
import com.qinkun.accountbook.data.TwinRules
import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.util.PiiMasker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class NotifyListener : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var repo: Repo

    override fun onCreate() {
        super.onCreate()
        repo = Repo(this)
    }

    override fun onListenerConnected() {
        Log.i(TAG, NotifyLogSummary.build("CONNECTED", "SERVICE_CONNECTED"))
        repo.opLog.recordAsync(scope, OperationLevel.INFO, OperationModule.NOTIFY,
            OpEvent.SERVICE_CONNECTED, OperationResult.SUCCESS)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        val appName = TransactionParser.APP_NAMES[pkg] ?: return

        val n: Notification = sbn.notification ?: return
        // v4.0：分组摘要通知（「微信 · 3 条新消息」那一条）只是子通知的复述，
        // 内容和子通知重复，又经常把几笔交易拼在一起，金额会取错 —— 只认子通知。
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        // 常驻/进度类通知（外卖骑手进度、下载进度、音乐播放）会每隔几秒刷新一次，
        // 文案里带「实付 ¥35」也不代表又付了一次钱
        if (sbn.isOngoing) return
        val e = n.extras ?: return

        fun str(key: String): String = e.getCharSequence(key)?.toString()?.trim() ?: ""
        val title = str(Notification.EXTRA_TITLE)

        // 微信多条消息被折叠时，真正的交易文字在 EXTRA_TEXT_LINES 里，
        // 只读 text/bigText 会漏掉 —— 例如「[2条] 微信支付: ¥18.00」
        val textLines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim() }
            .orEmpty()

        val texts = (listOf(
            str(Notification.EXTRA_TEXT),
            str(Notification.EXTRA_BIG_TEXT),
            str(Notification.EXTRA_SUB_TEXT),
            str(Notification.EXTRA_INFO_TEXT),
        ) + textLines).filter { it.isNotBlank() }.distinct()

        if (texts.isEmpty() && title.isBlank()) return

        // v4.1：完整采集。解析仍只用上面几个核心字段（避免长度门槛被撑爆），
        // 但入库的「原始通知」把通知里所有带字的字段都留下：
        // 展开标题、摘要、对话标题、滚动提示 —— 支付宝收钱码的「今日第 N 笔，共计 X 元」
        // 有时只出现在摘要里。
        val extraFields = listOf(
            str(Notification.EXTRA_TITLE_BIG),
            str(Notification.EXTRA_SUMMARY_TEXT),
            str(Notification.EXTRA_CONVERSATION_TITLE),
            n.tickerText?.toString()?.trim().orEmpty(),
        )
        val fullText = listOf(title).filter { it.isNotBlank() } +
            TransactionParser.mergeFields(texts + extraFields).filter { it != title }

        var failReason: String? = null
        val parsed = TransactionParser.parse(pkg, title, texts) { failReason = it }
        val channel = if (pkg == "com.eg.android.AlipayGphone") when (title) {
            "交易提醒" -> CaptureChannel.ALIPAY_TRADE_NOTIFICATION
            "自动缴费进度通知" -> if (texts.any { it.contains("扣款成功") })
                CaptureChannel.ALIPAY_AUTOPAY_SUCCESS_NOTIFICATION else null
            else -> null
        } else null
        val at = if (sbn.postTime > 0) sbn.postTime else System.currentTimeMillis()
        // 采集事件摘要：操作日志里只存摘要，不存原始 key 和包名细节
        val eventDigest = if (sbn.postTime > 0)
            TwinRules.digest("notification:$pkg:${sbn.key}:${sbn.postTime}") else null

        // 日志用的原文（脱敏后），失败时也要留下，方便事后排查
        val logTitle = PiiMasker.mask(title)
        val logText = PiiMasker.mask(TransactionParser.mergeFields(texts + extraFields).joinToString(" / "))

        scope.launch {
            repo.opLog.record(OperationLevel.INFO, OperationModule.NOTIFY,
                OpEvent.NOTIFICATION_RECEIVED, OperationResult.SUCCESS,
                eventDigest = eventDigest,
                detail = mapOf("app" to appName, "title" to logTitle,
                    "channel" to (channel?.name ?: "NONE"), "fieldCount" to texts.size))
            try {
                if (parsed == null) {
                    Log.d(TAG, NotifyLogSummary.build("REJECTED", "UNRECOGNIZED", fieldCount = texts.size))
                    repo.opLog.record(OperationLevel.INFO, OperationModule.NOTIFY,
                        OpEvent.NOTIFICATION_REJECTED, OperationResult.REJECTED,
                        eventDigest = eventDigest,
                        detail = mapOf("app" to appName, "reason" to (failReason ?: "未识别")))
                    repo.addCaptureLog(
                        CaptureLog(
                            at = at, sourceApp = appName,
                            title = logTitle, text = logText,
                            success = false, reason = failReason ?: "未识别",
                        )
                    )
                    return@launch
                }

                // 先看这个商户以前被教过什么分类，没教过才走规则猜。
                // 「天外山」这种供应商名字，词库永远猜不对，靠主人改一次记住。
                // 入库存的是脱敏后的商户名，查「记忆」也必须用脱敏后的，否则永远对不上
                val maskedMerchant = PiiMasker.mask(
                    if (channel == CaptureChannel.ALIPAY_AUTOPAY_SUCCESS_NOTIFICATION && parsed.merchant == title)
                        appName else parsed.merchant)
                val category = repo.learnedCategory(maskedMerchant, parsed.type)
                    ?: TransactionParser.guessCategory(
                        parsed.sourceApp, parsed.merchant, parsed.rawText, parsed.type
                    )
                repo.opLog.record(OperationLevel.INFO, OperationModule.PARSER,
                    OpEvent.NOTIFICATION_PARSED, OperationResult.SUCCESS,
                    eventDigest = eventDigest,
                    detail = mapOf("amountCents" to parsed.amountCents, "type" to parsed.type.name,
                        "merchant" to maskedMerchant, "category" to category))
                val outcome = repo.addIfNewOutcome(
                    Transaction(
                        amountCents = parsed.amountCents,
                        type = parsed.type,
                        category = category,
                        merchant = maskedMerchant,
                        sourceApp = parsed.sourceApp,
                        // 「老顾客消费，今日第3笔收款，共计500.00元」这类附加信息
                        note = PiiMasker.mask(parsed.note),
                        occurredAt = at,
                        rawText = PiiMasker.mask(fullText.joinToString(" / ")).take(MAX_RAW_CHARS),
                    ),
                    // Notification slots may be reused. The post time distinguishes a new posting
                    // from another callback for the same posting; direction/source/amount are
                    // additionally scoped by the DAO. No identity is guessed for invalid times.
                    channel = channel,
                    sourceKind = CaptureChannel.GENERIC_NOTIFICATION,
                    eventId = if (sbn.postTime > 0) "notification:$pkg:${sbn.key}:${sbn.postTime}" else null,
                    orderKeys = TwinRules.orderKeys(Transaction(
                        amountCents = parsed.amountCents, type = parsed.type,
                        sourceApp = parsed.sourceApp, rawText = fullText.joinToString(" / "),
                    )),
                )

                val isDup = !outcome.inserted
                val yuan = String.format("%.2f", parsed.amountCents / 100.0)
                val dir = if (parsed.type.name == "EXPENSE") "支出" else "收入"
                repo.opLog.record(OperationLevel.INFO, OperationModule.DATABASE,
                    if (isDup) OpEvent.NOTIFICATION_WRITE_DUPLICATE else OpEvent.NOTIFICATION_WRITE_SUCCESS,
                    if (isDup) OperationResult.REJECTED else OperationResult.SUCCESS,
                    transactionId = outcome.targetId ?: outcome.id.takeIf { it > 0 },
                    eventDigest = eventDigest,
                    detail = mapOf("decision" to outcome.kind, "reason" to outcome.reason,
                        "amountCents" to parsed.amountCents, "type" to parsed.type.name,
                        "suspects" to outcome.suspectCount))
                repo.addCaptureLog(
                    CaptureLog(
                        at = at, sourceApp = appName,
                        title = logTitle, text = logText,
                        success = !isDup,
                        reason = if (isDup) "同一采集事件或明确订单证据，已处理"
                                 else "$dir ¥$yuan · $category",
                        amountCents = if (isDup) 0 else parsed.amountCents,
                    )
                )

                if (isDup) {
                    Log.d(TAG, NotifyLogSummary.build("DUPLICATE", "DUPLICATE_EVENT", parsed.amountCents, texts.size))
                } else {
                    Log.i(TAG, NotifyLogSummary.build("SUCCESS", "RECORDED", parsed.amountCents, texts.size))
                }
            } catch (ex: Exception) {
                Log.e(TAG, NotifyLogSummary.build("FAILED", "STORAGE_ERROR", fieldCount = texts.size))
                repo.opLog.record(OperationLevel.ERROR, OperationModule.DATABASE,
                    OpEvent.TX_TRANSACTION_FAILED, OperationResult.FAILED,
                    eventDigest = eventDigest, error = ex,
                    detail = mapOf("from" to "NOTIFICATION"))
                runCatching {
                    repo.addCaptureLog(
                        CaptureLog(
                            at = at, sourceApp = appName,
                            title = logTitle, text = logText,
                            success = false, reason = "入库失败：${ex.javaClass.simpleName}",
                        )
                    )
                }
            }
            // 清理 7 天前的日志 —— 节流：最多每 6 小时一次。
            // 每条通知都跑 DELETE 会造成写放大和数据库锁竞争。
            val now = System.currentTimeMillis()
            if (now - lastPruneAt > 6L * 60 * 60 * 1000) {
                lastPruneAt = now
                runCatching { repo.pruneCaptureLogs(7) }
            }
        }
    }

    override fun onDestroy() {
        // Service 被系统重建时会 new 一个新实例；旧实例的 scope 不取消就是纯泄漏，
        // 每次重启攒一条，久了进程里躺一堆死协程。
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val TAG = "NotifyListener"

        /** 原文最长留多少字：够看全一条通知，又不至于让聊天类长文把库撑大 */
        const val MAX_RAW_CHARS = 500

        @Volatile private var lastPruneAt = 0L
    }
}

/** 仅含固定结构化字段的通知日志摘要，不接受任何自由文本。 */
internal object NotifyLogSummary {
    fun build(status: String, reasonCode: String, amountCents: Long? = null, fieldCount: Int = 0): String {
        val safeStatus = status.takeIf { it in setOf("CONNECTED", "REJECTED", "DUPLICATE", "SUCCESS", "FAILED") } ?: "EVENT"
        val safeReason = reasonCode.takeIf { it in setOf("SERVICE_CONNECTED", "UNRECOGNIZED", "DUPLICATE_EVENT", "RECORDED", "STORAGE_ERROR") } ?: "OTHER"
        val amount = amountCents?.takeIf { it >= 0 }?.let { " amountCents=$it" }.orEmpty()
        return "notification status=$safeStatus reason=$safeReason fieldCount=${fieldCount.coerceAtLeast(0)}$amount"
    }
}
