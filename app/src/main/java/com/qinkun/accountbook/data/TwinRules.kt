package com.qinkun.accountbook.data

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

    /** 双通道合并窗口：±30 秒 */
    const val TWIN_WINDOW_MS = 30_000L

    /** 同一时刻（±2 秒）+ 同金额 → 必然是重复抓取，直接合并 */
    const val SAME_MOMENT_MS = 2_000L

    /** 两条都没有商户名时，只有「几乎同时」才敢判成同一笔 */
    const val NEAR_SIMULTANEOUS_MS = 8_000L

    /** 同 App 双通道若含平台占位名/未识别商户，可在 2 分钟内补全同一笔 */
    const val SAME_APP_PLACEHOLDER_WINDOW_MS = 120_000L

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

    private fun isPlaceholderMerchant(m: String): Boolean =
        m.contains("未识别") || m in PLATFORM_NAMES

    private fun sameMerchantFamily(a: String, b: String): Boolean {
        if (!isRealMerchant(a) || !isRealMerchant(b)) return true
        return a.contains(b) || b.contains(a)
    }

    /** 一边是支付通道、另一边是下单平台（淘宝 + 支付宝、美团 + 微信） */
    fun isCrossChannel(a: Transaction, b: Transaction): Boolean =
        a.sourceApp != b.sourceApp &&
            (a.sourceApp in PAY_CHANNELS) != (b.sourceApp in PAY_CHANNELS) &&
            a.sourceApp != "手动" && b.sourceApp != "手动"

    fun isTwin(old: Transaction, tx: Transaction): Boolean {
        if (old.amountCents != tx.amountCents) return false
        // 收支方向不同绝不是同一笔：2 秒内「付 100」和「退 100」不能合并
        if (old.type != tx.type) return false
        val gap = abs(old.occurredAt - tx.occurredAt)

        if (old.sourceApp == tx.sourceApp) {
            val oldPlaceholder = isPlaceholderMerchant(old.merchant)
            val txPlaceholder = isPlaceholderMerchant(tx.merchant)
            return when {
                gap <= SAME_MOMENT_MS -> true
                // ① 双方都是占位名（「美团」「美团（未识别商户）」）：只有同一笔的两个通道才会这样，
                //    2 分钟内一律算同一笔。这条专治「回执 11:18:53 + 付款页 11:19:02」那种 9.8 秒落两条。
                oldPlaceholder && txPlaceholder -> gap <= SAME_APP_PLACEHOLDER_WINDOW_MS
                gap > TWIN_WINDOW_MS -> false
                // ② 一方真商户、一方占位名：只在正常双通道间隔（30 秒）内合并。
                //    超过 30 秒可能是「刚在 A 店付了 28，一分钟后又给美团付 28」→ 那是两笔，不能并。
                oldPlaceholder || txPlaceholder -> true
                // ③ 两个真商户名：名字对得上才算同一笔（菜市场连买两把 5 元的菜要记两笔）
                isRealMerchant(old.merchant) && isRealMerchant(tx.merchant) ->
                    sameMerchantFamily(old.merchant, tx.merchant)
                else -> gap <= NEAR_SIMULTANEOUS_MS
            }
        }
        if (gap > TWIN_WINDOW_MS) return false
        // 跨 App：只认「通道 + 平台」这一种组合，金额一致、30 秒内即同一笔
        return isCrossChannel(old, tx)
    }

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
            cross && !isRealMerchant(old.merchant) -> platform.merchant
            !cross && preferred.merchant.isNotBlank() -> preferred.merchant
            betterMerchant -> tx.merchant
            else -> old.merchant
        }
        val category = when {
            cross && !isRealMerchant(old.merchant) -> platform.category
            !cross && preferred.category.isNotBlank() -> preferred.category
            betterMerchant -> tx.category
            else -> old.category
        }
        val note = listOf(old.note, tx.note, channel?.let { "经$it" } ?: "")
            .filter { it.isNotBlank() }.distinct().joinToString(" · ").take(80)
        val raw = listOf(old.rawText, tx.rawText).filter { it.isNotBlank() }.distinct()
            .joinToString("\n").take(1000)
        return old.copy(
            merchant = merchant,
            category = category,
            sourceApp = platform.sourceApp,
            note = note,
            rawText = raw,
        )
    }
}
