package com.qinkun.accountbook.data

import java.security.MessageDigest
import kotlin.math.abs

/**
 * 「是不是同一笔」的判定（纯逻辑，方便单测）。
 *
 * 同一笔钱可能被抓到两次：
 *   · 同一个 App 的两条通道：微信付款页（无障碍）+ 微信支付凭证（通知）
 *   · **跨 App**（v4.2）：在淘宝闪购下单 → 淘宝的支付成功页（无障碍）记一次，
 *     支付宝「交易提醒」（通知）又记一次。来源 App 不同，旧逻辑按来源查重，必然记两笔。
 */
object TwinRules {

    /** 平台名只是收款/下单 App 标识，不是实际商户 */
    val PLATFORM_NAMES = setOf(
        "美团", "美团外卖", "淘宝", "淘宝闪购", "天猫", "京东", "拼多多", "饿了么",
        "云闪付", "微信", "支付宝",
    )

    /** 纯支付通道 */
    val PAY_CHANNELS = setOf("支付宝", "微信", "云闪付")

    /** 有真实商户名（不是空、平台名、「手动记账」或「未识别商户」） */
    fun isRealMerchant(m: String): Boolean =
        m.isNotBlank() && m != "手动记账" && !m.contains("未识别") && m !in PAY_CHANNELS && m !in PLATFORM_NAMES

    // Merchant names only constrain evidence; their spelling or similarity never supplies it.
    internal fun compatibleMerchants(a: Transaction, b: Transaction): Boolean =
        !isRealMerchant(a.merchant) || !isRealMerchant(b.merchant) || a.merchant.trim() == b.merchant.trim()

    private val ORDER = Regex(
        """(?<![\p{L}\p{N}])(支付宝交易号|微信支付单号|云闪付交易号|商户订单号|订单号|交易单号|交易号|支付单号)[\s:：/]*([A-Za-z0-9][A-Za-z0-9_-]{5,63})(?=$|[\s/，,。;；)）])"""
    )

    internal fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    /** Only complete, explicitly labelled identifiers; app-local numbers cannot link different apps. */
    private fun labelledOrders(tx: Transaction): List<Pair<String, String>> = ORDER.findAll(tx.rawText).mapNotNull { match ->
            val label = match.groupValues[1]
            val provider = when (label) {
                "支付宝交易号" -> "支付宝"
                "微信支付单号" -> "微信"
                "云闪付交易号" -> "云闪付"
                else -> null
            }
            if (provider != null && tx.sourceApp in PAY_CHANNELS && provider != tx.sourceApp) return@mapNotNull null
            val namespace = if (provider != null) "provider:$provider" else "app:${tx.sourceApp}:$label"
            namespace to match.groupValues[2]
        }.toList()

    private val PAGE_CHROME_LINES = setOf(
        "完成", "回首页", "返回首页", "返回商家", "返回商户", "继续逛", "关闭", "返回",
    )

    // A page template alone is not independent replay evidence. Only explicit payment-time
    // labels can distinguish a later transaction from a re-rendered page with the same text.
    private val PAYMENT_TIME = Regex(
        """(?:支付时间|付款时间|交易时间|成交时间)[\s:：/-]*(\d{4}[-/]\d{1,2}[-/]\d{1,2}(?:[\sT]+\d{1,2}:\d{2}(?::\d{2})?)?|\d{1,2}月\d{1,2}日[\s，,]*(?:\d{1,2}:\d{2}(?::\d{2})?))"""
    )

    internal fun paymentTimeKeys(tx: Transaction): Set<String> = PAYMENT_TIME.findAll(tx.rawText)
        .map { it.groupValues[0].replace(Regex("\\s+"), " ").trim() }
        .toSet()

    internal fun isPageCaptureKind(kind: String?): Boolean =
        kind == CaptureChannel.GENERIC_PAGE || kind == CaptureChannel.ALIPAY_RESULT_PAGE.name

    private fun looksLikePageText(raw: String): Boolean =
        raw.contains("支付方式") || raw.contains("付款方式") ||
            Regex("(?:支付成功|付款成功)\\s*[¥￥]").containsMatchIn(raw)

    /**
     * 付款页文本指纹：忽略「完成/回首页」等装饰按钮，保留金额、商户、支付方式等正文。
     * 同一张付款页被切回或重开时指纹一致；金额或正文不同则不同。
     */
    fun pageFingerprintKey(tx: Transaction): String? {
        val lines = tx.rawText.replace("\n", " / ").split(" / ")
            .map { it.trim() }.filter { it.isNotEmpty() && it !in PAGE_CHROME_LINES }
        if (lines.isEmpty()) return null
        val normalized = listOf(tx.sourceApp, tx.type.name, tx.amountCents.toString(), lines.joinToString("|")).joinToString("#")
        return "pagefp:" + digest(normalized)
    }

    fun hasAmbiguousOrders(tx: Transaction): Boolean = labelledOrders(tx).groupBy { it.first }
        .values.any { group -> group.map { it.second }.distinct().size > 1 }

    fun orderKeys(tx: Transaction): Set<String> {
        val labelled = labelledOrders(tx)
        // A list of different orders is not evidence for one payment. Never select the first.
        if (labelled.groupBy { it.first }.values.any { group -> group.map { it.second }.distinct().size > 1 }) return emptySet()
        return labelled.map { (namespace, value) -> namespace + ":" + digest(value) }.toSet()
    }

    internal fun conflictingOrderKeys(a: Set<String>, b: Set<String>): Boolean = a.any { old ->
        b.any { fresh -> old.substringBeforeLast(':') == fresh.substringBeforeLast(':') && old != fresh }
    }

    /** 一边是支付通道、另一边是下单平台（淘宝 + 支付宝、美团 + 微信） */
    fun isCrossChannel(a: Transaction, b: Transaction): Boolean =
        a.sourceApp != b.sourceApp &&
            (a.sourceApp in PAY_CHANNELS) != (b.sourceApp in PAY_CHANNELS) &&
            a.sourceApp != "手动" && b.sourceApp != "手动"

    fun isTwin(old: Transaction, tx: Transaction): Boolean =
        compatibleEvidence(old, tx) && !conflictingOrderKeys(orderKeys(old), orderKeys(tx)) &&
            orderKeys(old).intersect(orderKeys(tx)).isNotEmpty()

    internal fun compatibleEvidence(old: Transaction, tx: Transaction): Boolean =
        old.amountCents == tx.amountCents && old.type == tx.type &&
            old.sourceApp != "手动" && tx.sourceApp != "手动" &&
            (old.sourceApp == tx.sourceApp || isCrossChannel(old, tx)) &&
            compatibleMerchants(old, tx)

    /**
     * v4.9 非支付宝通道的通用去重判定：返回合并理由，null 表示不该合并。
     *
     * 支付宝走通道身份那条确定性链路；其他 App 没有通道身份，只能靠「金额/商户 + 极短间隔」，
     * 因此每条规则都收得很紧，宁可漏合并也不吞掉真实的独立付款。
     *
     *  1. 方向冲突：同一笔被解析成一收一支（自动缴费进度通知 + 交易提醒），同额同秒，且都不含「退款」
     *  2. 跨 App：美团通知 + 支付宝提醒各记一条，同额同向，10 秒内
     *  3. 页面重扫：同一 App 同一商户的付款页被重复采集（后一次金额可能读错），3 秒内
     */
    fun genericRuleOf(
        old: Transaction, tx: Transaction,
        oldKind: String? = null, newKind: String? = null,
    ): String? {
        if (old.id == tx.id && old.id != 0L) return null
        if (old.sourceApp == "手动" || tx.sourceApp == "手动") return null
        val gap = abs(old.occurredAt - tx.occurredAt)
        val touchesRefund = (listOf(old, tx).any { it.rawText.contains("退款") || it.note.contains("退款") })

        // 规则 1：一收一支同额同秒 —— 同一次缴费事件被两路解析成两个方向
        if (!touchesRefund && old.amountCents == tx.amountCents && old.type != tx.type &&
            gap <= CaptureChannel.WINDOW_MS &&
            (old.sourceApp == tx.sourceApp || isCrossChannel(old, tx))
        ) return DIRECTION_CLASH

        // 规则 2：不同 App 各自记了同一笔（只认跨 App，同 App 同额交给规则 3 的商户约束）
        if (old.sourceApp != tx.sourceApp && compatibleEvidence(old, tx) &&
            gap <= CaptureChannel.GENERIC_WINDOW_MS
        ) return CROSS_APP

        // 规则 3：同一付款页被重复采集，金额可能读错一位（18.49 → 18.32），保留先到的那条。
        // 同额同通道的两次采集不算重扫——那是 PaymentCaptureSession 的职责，去重层吞了会丢真账。
        if (old.sourceApp == tx.sourceApp && old.type == tx.type &&
            isRealMerchant(old.merchant) && old.merchant.trim() == tx.merchant.trim() &&
            gap <= CaptureChannel.RESCAN_WINDOW_MS &&
            // A different amount is only a page re-scan when at least one capture is
            // explicitly from the result page. Two notifications have no page evidence
            // and must remain separate even when they arrive one second apart.
            (old.amountCents != tx.amountCents ||
                (oldKind != null && newKind != null && oldKind != newKind)) &&
            (isPageCaptureKind(oldKind) || isPageCaptureKind(newKind) ||
                looksLikePageText(old.rawText) || looksLikePageText(tx.rawText))
        ) return PAGE_RESCAN

        // 规则 4：同一 App 的两条采集通道（通知 / 付款页）各记了一次同一笔付款。
        // 这是美团这类 App 最常见的重复源：通知先到入库，付款页随后补采又建一条，
        // 两条商户写法还不一样（「未识别商户」vs 平台名），按商户根本配不上。
        // 同通道的两次采集不在此列——那是 PaymentCaptureSession 的职责，不能吞。
        if (old.sourceApp == tx.sourceApp && old.amountCents == tx.amountCents &&
            old.type == tx.type && oldKind != null && newKind != null && oldKind != newKind &&
            gap <= CaptureChannel.GENERIC_WINDOW_MS
        ) return SAME_APP_CHANNEL

        return null
    }

    const val DIRECTION_CLASH = "方向冲突"
    const val CROSS_APP = "跨 App"
    const val PAGE_RESCAN = "页面重扫"
    const val SAME_APP_CHANNEL = "同 App 两路采集"

    val PAYMENT_METHOD_MARKERS = listOf(
        "零钱通", "零钱", "余额宝", "账户余额", "花呗", "信用卡", "储蓄卡", "银行卡", "亲情卡",
        "数字人民币", "美团月付", "白条",
    )

    private fun informationRank(tx: Transaction): List<Int> = listOf(
        if (isRealMerchant(tx.merchant)) 1 else 0,
        if (tx.note.isNotBlank()) 1 else 0,
        if (PAYMENT_METHOD_MARKERS.any { tx.note.contains(it) }) 1 else 0,
        if (tx.merchant in PLATFORM_NAMES) 1 else 0,
    )

    private fun isMoreInformative(candidate: Transaction, current: Transaction): Boolean {
        val a = informationRank(candidate)
        val b = informationRank(current)
        for (i in a.indices) {
            if (a[i] != b[i]) return a[i] > b[i]
        }
        return false
    }

    /** 合并：信息取更全的那份，来源记成下单平台（淘宝/美团），备注里注明走的哪个通道 */
    fun merge(old: Transaction, tx: Transaction): Transaction {
        val cross = isCrossChannel(old, tx)
        val platform = if (cross) (if (old.sourceApp in PAY_CHANNELS) tx else old) else old
        val channel = if (cross) (if (old.sourceApp in PAY_CHANNELS) old else tx).sourceApp else null
        val preferred = if (!cross && isMoreInformative(tx, old)) tx else old

        val betterMerchant = isRealMerchant(tx.merchant) && !isRealMerchant(old.merchant)
        val merchant = when {
            cross && isRealMerchant(old.merchant) -> old.merchant
            cross && isRealMerchant(tx.merchant) -> tx.merchant
            !cross && isRealMerchant(old.merchant) && !isRealMerchant(tx.merchant) -> old.merchant
            !cross && isRealMerchant(tx.merchant) && !isRealMerchant(old.merchant) -> tx.merchant
            cross -> platform.merchant
            !cross && preferred.merchant.isNotBlank() -> preferred.merchant
            betterMerchant -> tx.merchant
            else -> old.merchant
        }
        val category = when {
            cross && isRealMerchant(old.merchant) -> old.category
            cross && isRealMerchant(tx.merchant) -> tx.category
            !cross && isRealMerchant(old.merchant) && !isRealMerchant(tx.merchant) -> old.category
            !cross && isRealMerchant(tx.merchant) && !isRealMerchant(old.merchant) -> tx.category
            cross -> platform.category
            !cross && preferred.category.isNotBlank() -> preferred.category
            betterMerchant -> tx.category
            else -> old.category
        }
        val raw = listOf(old.rawText, tx.rawText).filter { it.isNotBlank() }.distinct().joinToString(System.lineSeparator())
        val note = listOf(old.note, tx.note, channel?.let { "经$it" } ?: "")
            .filter { it.isNotBlank() }.distinct().joinToString(" · ").take(80)
        return old.copy(
            merchant = merchant,
            category = category,
            sourceApp = platform.sourceApp,
            note = note,
            rawText = raw,
        )
    }
}
