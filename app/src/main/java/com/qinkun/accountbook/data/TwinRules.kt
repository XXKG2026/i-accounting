package com.qinkun.accountbook.data

import java.security.MessageDigest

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
