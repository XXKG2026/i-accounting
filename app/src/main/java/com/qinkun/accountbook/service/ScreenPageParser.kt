package com.qinkun.accountbook.service

import com.qinkun.accountbook.data.TxType
import com.qinkun.accountbook.data.TwinRules

/**
 * 付款结果页解析（v4.2，纯函数，方便单测）。
 *
 * 为什么从 TransactionParser 里拆出来：
 *   v4.1 之前，无障碍读到的整页文字直接喂给「通知解析器」。
 *   通知解析器有一道「超过 120 字就不是支付通知」的闸 —— 真机上的付款结果页
 *   随便就有 20~40 个节点、两三百字，于是**几乎每一页都被这道闸丢掉**，而且
 *   丢的时候一条日志都不留。这就是「扫码付款一直采集不到，只能手动补」的主因。
 *
 * 页面和通知是两种东西：页面是一堆平铺的短节点（「支付成功」「瑞幸咖啡」「￥14.90」「完成」），
 * 没有句子，按节点逐个看比拼成一句话再用正则抠准得多。
 */
object ScreenPageParser {

    private const val MEITUAN_PACKAGE_PREFIX = "com.sankuai.meituan"

    /** 允许读取页面文字的 App；其他 App 只观察窗口切换来结束付款会话 */
    val SCREEN_APPS: Map<String, String> = linkedMapOf(
        "com.tencent.mm" to "微信",
        "com.eg.android.AlipayGphone" to "支付宝",
        "com.sankuai.meituan" to "美团",
        "com.sankuai.meituan.takeoutnew" to "美团外卖",
        "com.taobao.taobao" to "淘宝",
        "com.tmall.wireless" to "天猫",
        "me.ele" to "饿了么",
        "com.jingdong.app.mall" to "京东",
        "com.xunmeng.pinduoduo" to "拼多多",
    )

    /** 纯支付通道：别的 App 下单时也会经过它们（淘宝闪购走支付宝、美团可走微信） */
    val PAY_CHANNELS = TwinRules.PAY_CHANNELS

    sealed class Outcome {
        /** 根本不是结果页（绝大多数页面）：静默忽略，不写日志 */
        object NotResultPage : Outcome()

        /** 像结果页但没记上：要写进「抓取记录」，方便排查 */
        data class Rejected(val reason: String, val rawText: String) : Outcome()

        data class Ok(val parsed: TransactionParser.Parsed) : Outcome()
    }

    // ------------------------------------------------------------------ 闸门

    private val ANCHORS_COMMON = listOf("支付成功", "付款成功", "交易成功", "下单成功", "订单支付成功")

    /**
     * 美团付款页必须同时含有回执字段，否则很可能是「首页/推荐流」被当成付款页。
     *
     * 「付款成功」不在此列 —— 它本身就在 ANCHORS_COMMON 里，放进来等于把闸门架空。
     * 补充通道：页面上有「¥12.34」这种显式金额节点也算回执特征（极简付款页只有金额没有支付方式）。
     */
    private val MEITUAN_RECEIPT_FEATURES = listOf("支付方式", "实付", "本单", "交易单号", "订单号")

    /**
     * 推荐流特征。命中越多越像「付款页 + 首页推荐流」的混合页。
     *
     * 阈值取 3：单店名里带「团购」、订单页里带「预计 18:30 送达」这类正常文案只算 1–2 条，
     * 不能因此把真实回执页丢掉（漏记）。
     */
    private val MEITUAN_FEED_FEATURES = listOf(
        Regex("团购"), Regex("闪购"), Regex("月售"), Regex("半年售"), Regex("回头客"),
        Regex("热销"), Regex("第.*件价"), Regex("预计.*送达"),
        Regex("^<?\\d+(?:\\.\\d+)?\\s*(?:m|km)$", RegexOption.IGNORE_CASE),
        Regex("首页"), Regex("外卖福利"),
    )
    private const val MEITUAN_FEED_THRESHOLD = 3

    /** 「已支付」太泛（订单列表里一排都是），只在微信/支付宝的结果页里认 */
    private val ANCHORS_PAY_ONLY = listOf("已支付", "已付款")

    /** 结果页一定有的东西：按钮、订单号、支付方式 */
    private val RESULT_HINTS = listOf(
        "完成", "返回商家", "返回商户", "查看订单", "订单详情", "继续逛", "返回首页",
        "订单号", "交易单号", "支付时间", "付款方式", "支付方式", "查看详情",
    )

    /** 「强按钮」：有它基本就是刚付完款的那一页，可以压过软黑名单 */
    private val STRONG_BUTTONS = setOf("完成", "返回商家", "返回商户")

    /** 硬黑名单：命中就一定不是「刚付完款」，是在翻账单、订单列表或聊天 */
    private val HARD_BLOCK = listOf(
        "全部账单", "搜索账单", "月账单", "查看全部账单", "筛选项", "收支明细", "零钱明细",
        "本月支出", "本月收入", "交易记录", "交易明细", "转账记录",
        "发消息", "按住说话", "朋友圈", "看一看", "搜一搜",
        // 购物 App 的订单列表 / 订单详情
        "全部订单", "我的订单", "待付款", "待收货", "待评价", "申请售后", "退款/售后",
        "确认收货", "再来一单", "再次购买", "订单列表",
    )

    /** Navigation evidence is evaluated even when a partial page lacks result hints. */
    internal fun hasBlockingNavigation(nodes: List<String>): Boolean =
        nodes.any { text -> HARD_BLOCK.any(text::contains) }

    /**
     * 软黑名单：单独出现多半不是结果页，但微信付款成功页常带「关注公众号」勾选框、
     * 支付宝结果页常带「账单详情」入口 —— 有强按钮时放行。
     * v4.1 之前「公众号」在硬黑名单里，微信扫码付款页**每一页都被它拦掉**。
     */
    private val SOFT_BLOCK = listOf("公众号", "账单详情")

    private fun anchorsFor(pkg: String) =
        if (pkg in PAY_PKGS) ANCHORS_COMMON + ANCHORS_PAY_ONLY else ANCHORS_COMMON

    private val PAY_PKGS = setOf("com.tencent.mm", "com.eg.android.AlipayGphone")

    private fun hasRecommendationFeed(pkg: String, nodes: List<String>): Boolean =
        pkg.startsWith(MEITUAN_PACKAGE_PREFIX) &&
            MEITUAN_FEED_FEATURES.count { feature -> nodes.any(feature::containsMatchIn) } >= MEITUAN_FEED_THRESHOLD

    /** 页面像不像结果页（不管能不能解析出金额） */
    fun isResultPage(pkg: String, nodes: List<String>): Boolean =
        !hasRecommendationFeed(pkg, nodes) && gate(pkg, nodes) == null

    /** null = 通过；否则返回没通过的原因 */
    private fun gate(pkg: String, nodes: List<String>): String? {
        if (nodes.isEmpty()) return "空页面"
        val joined = nodes.joinToString(" ")
        val anchors = anchorsFor(pkg)
        if (nodes.none { n -> anchors.any { n.contains(it) } }) return "没有支付成功字样"
        if (RESULT_HINTS.none { joined.contains(it) }) return "没有结果页特征"
        HARD_BLOCK.firstOrNull { joined.contains(it) }?.let { return "像账单/订单列表/聊天（$it）" }
        // 美团页：既没有回执字段、也没有「¥12.34」这种显式金额 → 基本是首页/推荐流，静默放过
        if (pkg.startsWith(MEITUAN_PACKAGE_PREFIX) &&
            MEITUAN_RECEIPT_FEATURES.none { marker -> nodes.any { it.contains(marker) } } &&
            nodes.none { EXPLICIT_AMOUNT_NODE.matches(it.trim()) }
        ) return "缺少美团付款回执特征"
        val strong = nodes.any { it.trim() in STRONG_BUTTONS }
        if (!strong) SOFT_BLOCK.firstOrNull { joined.contains(it) }?.let { return "像账单/文章（$it）" }
        return null
    }

    // ------------------------------------------------------------------ 金额

    /** 显式金额节点：「￥14.90」「23.50元」「¥ 1,299」；裸数字另行要求靠近金额锚点 */
    private val AMOUNT_NODE = Regex("""^[-−]?\s*[¥￥]?\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)\s*元?$""")
    private val EXPLICIT_AMOUNT_NODE = Regex("""^[-−]?\s*(?:[¥￥]\s*[0-9][0-9,]*(?:\.[0-9]{1,2})?|[0-9][0-9,]*(?:\.[0-9]{1,2})?\s*元)$""")
    private val BARE_NUMBER_NODE = Regex("""^[0-9][0-9,]*(?:\.[0-9]{1,2})?$""")
    private val AMOUNT_VALUE_IN = Regex("""([0-9][0-9,]*(?:\.[0-9]{1,2})?)""")
    private val CURRENCY_IN = Regex("""[¥￥]\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""")

    /** 金额引导词：节点里有它，后面（同节点或下一节点）就是实付金额 */
    private val AMOUNT_LABELS = listOf("实付款", "实付", "支付金额", "付款金额", "实际支付", "合计", "订单金额")
    private val PAY_METHOD_LABELS = listOf("支付方式", "付款方式", "支付渠道", "扣款方式")
    private val BARE_AMOUNT_ANCHORS = PAY_METHOD_LABELS + listOf(
        "本单", "合计", "实付", "实付款", "支付金额", "付款金额", "实际支付",
    )

    /** 出现在金额前后的这些词说明它不是实付金额 */
    private val NOT_PAID = Regex("""优惠|立减|红包|原价|已省|节省|省了|积分|返现|返利|券|抵扣|余额|可用|额度|满\d|运费|配送费|打包费|共减""")

    /**
     * 配送/订单状态行（美团外卖常见：「商家正在备餐，骑手到店取货中」）。
     * 这类节点既不是商户名、也不是金额，必须整行排除 —— 曾把「商家正在备餐，骑手到店取货中」
     * 当成商户名记进账本。
     */
    private val DELIVERY_STATE = Regex(
        """骑手|配送|备餐|接单|取货|送达|派送|正在赶往|出餐|取餐|准时宝|预计.{0,6}送|订单详情|收货后|查看权益|成长值|外卖福利|订单已支付"""
    )

    /**
     * 推荐位/促销卡片的文案。「云酱酱·云南小锅米线 ¥15.96 3.9折」这种卡片上的钱不是实付金额，
     * 曾把卡片价 ¥15.96 记成一笔 15.00 的支出。
     */
    private val PROMO_CARD = Regex(
        """\d+\s*减\s*\d+|满\s*\d+\s*减|折|[券]|福利|专享|赠送|赠|热销|团购|回头客|月售|半年售|件价|km|分钟|积分|成长值|第\s*\d+\s*名|免单|奖励|达标|本店|[0-9]\s*元|补贴|到手价|已售|万人|人已|种草|回购|抽抽乐|活动规则|京豆|无门槛|加入购物车"""
    )

    /**
     * 整句支付回执：「京东支付¥209.47，共优惠¥11.03」「支付¥88.00」。
     * 这类节点里金额紧跟支付动词，是最可信的实付金额。
     * 真事：京东支付成功页下方是推荐商品流，全页兜底先命中了卡片上的
     * 「¥455.05 补贴到手价」，把实付 ¥209.47 记成了 ¥455.05。
     */
    private val PAID_INLINE = Regex("""(?:支付|付款)\s*[¥￥]\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""")

    private fun toCents(s: String): Long? {
        val d = s.replace(",", "").toDoubleOrNull() ?: return null
        if (d <= 0.0 || d > 1_000_000.0) return null
        return Math.round(d * 100)
    }

    /**
     * 节点级金额提取：
     *   1. 带引导词的（「实付 ¥28.80」「实付款」+ 下一节点「¥28.80」）
     *   2. 锚点之后第一个「整个节点就是金额」且看起来像钱（带 ¥、带小数或带「元」）的
     *   3. 锚点之后任意节点里的「¥X」
     * 前后节点含「优惠/立减/原价/运费…」的跳过。
     * 「¥」和「14.90」拆成两个节点的情况先合并。
     */
    fun extractAmount(nodes: List<String>, anchorIdx: Int): Long? {
        val ns = mergeSplitCurrency(nodes)
        val start = anchorIdx.coerceAtLeast(0)

        // 0. 整句支付回执优先（京东/银行/云闪付：「京东支付¥209.47，共优惠¥11.03」）。
        //    只看锚点后 5 个节点，避免把页面深处的其它「支付¥X」也捡回来。
        for (i in start until minOf(ns.size, start + 5)) {
            val n = ns[i]
            if (!n.contains("支付") && !n.contains("付款")) continue
            PAID_INLINE.find(n)?.let { m -> toCents(m.groupValues[1])?.let { return it } }
        }

        // 1. 引导词。先收集整页候选，再按标签优先级选择，避免「订单金额」挡住后面的「实付」。
        data class LabeledAmount(val priority: Int, val index: Int, val cents: Long)
        fun labelPriority(label: String): Int = when {
            label.contains("实付") || label.contains("实付款") ||
                label.contains("实际支付") || label.contains("支付金额") || label.contains("付款金额") -> 0
            label.contains("订单金额") || label.contains("合计") -> 1
            else -> 2
        }
        val labeled = ArrayList<LabeledAmount>()
        for (i in ns.indices) {
            val n = ns[i]
            val label = AMOUNT_LABELS.firstOrNull { n.contains(it) } ?: continue
            if (NOT_PAID.containsMatchIn(n.substringBefore(label))) continue
            val after = n.substringAfter(label)
            val cents = CURRENCY_IN.find(after)?.let { m -> toCents(m.groupValues[1]) }
                ?: AMOUNT_VALUE_IN.find(after)?.let { m -> toCents(m.groupValues[1]) }
                ?: ns.getOrNull(i + 1)?.let { nx -> explicitAmount(nx.trim()) }
            if (cents != null) labeled += LabeledAmount(labelPriority(label), i, cents)
        }
        labeled.minWithOrNull(compareBy<LabeledAmount> { it.priority }.thenBy { it.index })?.let { return it.cents }

        fun ok(i: Int): Boolean {
            val prev = ns.getOrNull(i - 1).orEmpty()
            return !NOT_PAID.containsMatchIn(ns[i]) && !NOT_PAID.containsMatchIn(prev)
        }

        /** 紧跟这个金额节点的下一行是立减/优惠时，当前节点是「立减前原价」，不是实付 */
        val DEDUCTION_NEXT = Regex("""立减|随机减|优惠|抵扣|已省|节省|红包抵扣|券""")

        /**
         * 立减对：当前金额后面紧跟「立减说明」，再后面是一条负数金额。
         * 线上现场：￥200.00 / 支付宝随机抽立减 / -￥0.01 → 200.00 是原价。
         * 只有广告（￥28.00 / 领取优惠券 / 完成）不算，不能把真金额一起否掉。
         */
        fun deductionPair(i: Int): Boolean {
            val next = ns.getOrNull(i + 1).orEmpty()
            if (!DEDUCTION_NEXT.containsMatchIn(next)) return false
            val after = ns.getOrNull(i + 2).orEmpty().trimStart()
            return after.startsWith("-") || after.startsWith("−")
        }

        /** 推荐卡/配送状态行附近的数字一律不算实付金额 */
        fun promoish(i: Int): Boolean {
            val n = ns[i]
            val prev = ns.getOrNull(i - 1).orEmpty()
            // 只看「自己」和「前一个节点」：金额节点后面常紧跟广告条（领取优惠券），不能因此否掉真金额。
            // 例外：下一行是立减说明、再下一行是负数时，当前金额是原价。
            val ownPromo = !EXPLICIT_AMOUNT_NODE.matches(n.trim()) && PROMO_CARD.containsMatchIn(n)
            return ownPromo || DELIVERY_STATE.containsMatchIn(n) ||
                PROMO_CARD.containsMatchIn(prev) || DELIVERY_STATE.containsMatchIn(prev) ||
                deductionPair(i)
        }

        // 2. 支付方式紧邻的金额（结果页固定结构：¥26.90 / 支付方式 / 招商银行信用卡）
        for (i in ns.indices) {
            val next = ns.getOrNull(i + 1) ?: continue
            if (!PAY_METHOD_LABEL.containsMatchIn(next)) continue
            // 线上事故（2026-12-11 14:49）：付款页「￥199.99 … ￥200.00 / 支付宝随机抽立减 / -￥0.01 /
            // 付款方式 / 账户余额」，立减的 0.01 紧挨「付款方式」，被当成了实付。这里必须同样过 ok()。
            if (!ok(i)) continue
            if (!EXPLICIT_AMOUNT_NODE.matches(ns[i].trim()) || promoish(i)) continue
            explicitAmount(ns[i].trim())?.let { return it }
        }

        // 3. 裸数字只允许紧邻「支付方式/本单/合计/实付」等金额锚点（距离最多两个节点）
        val amountAnchorIndexes = ns.indices.filter { index ->
            BARE_AMOUNT_ANCHORS.any { ns[index].contains(it) }
        }
        for (i in ns.indices) {
            val token = ns[i].trim()
            if (!BARE_NUMBER_NODE.matches(token) || !ok(i) || promoish(i)) continue
            if (amountAnchorIndexes.any { kotlin.math.abs(it - i) <= 2 }) {
                toCents(token)?.let { return it }
            }
        }

        // 4. 全页兜底只接受带货币、带小数或带「元」的完整金额节点
        for (i in ns.indices) {
            val t = ns[i].trim()
            if (!EXPLICIT_AMOUNT_NODE.matches(t) || !ok(i) || promoish(i)) continue
            explicitAmount(t)?.let { return it }
        }

        // 5. 节点内的 ¥X
        for (i in start until ns.size) {
            if (!ok(i) || promoish(i)) continue
            CURRENCY_IN.find(ns[i])?.let { m -> toCents(m.groupValues[1])?.let { return it } }
        }
        return null
    }

    private fun explicitAmount(text: String): Long? {
        // 带负号的不是「实付」，是立减、退差这类扣减项
        val t = text.trim()
        if (t.startsWith("-") || t.startsWith("−")) return null
        if (!EXPLICIT_AMOUNT_NODE.matches(t)) return null
        val match = AMOUNT_NODE.matchEntire(t) ?: return null
        return toCents(match.groupValues[1])
    }

    private fun mergeSplitCurrency(nodes: List<String>): List<String> {
        val out = ArrayList<String>(nodes.size)
        var i = 0
        while (i < nodes.size) {
            val t = nodes[i].trim()
            val next = nodes.getOrNull(i + 1)?.trim()
            if ((t == "¥" || t == "￥" || t == "-¥" || t == "-￥") && next != null && next.firstOrNull()?.isDigit() == true) {
                out.add(t + next); i += 2
            } else {
                out.add(nodes[i]); i++
            }
        }
        return out
    }

    // ------------------------------------------------------------------ 其他信息

    /** 结果页上的广告条，不进原文 */
    private val AD_NODE = Regex("""领取|立即|去使用|抽奖|开通|广告|限时|红包|点击|查看更多|升级""")

    private val TIME_NODE = Regex("""\d{4}[-/年]\d{1,2}[-/月]\d{1,2}|\d{1,2}:\d{2}""")

    /** 商户名候选里额外要排除的（App 名、页面标题） */
    private val MERCHANT_NOISE = (SCREEN_APPS.values + TwinRules.PLATFORM_NAMES + listOf(
        "淘宝闪购", "淘宝特价版", "京东金融", "首页", "外卖", "团购", "闪购",
        "关注公众号", "订单详情", "查看订单", "继续逛逛", "返回首页", "返回商家", "返回商户",
        "支付金额", "付款金额", "实付", "实付款", "订单号", "交易单号", "支付时间", "收银台",
        // UI 控件文本，不是商户名（Kotlin isLetter() 对 CJK 返回 true，"头像" 能绕过该过滤）
        "头像", "用户头像", "商家头像", "商户头像", "店铺头像", "图标", "图片",
    )).distinct()

    private val DISTANCE_LABEL = Regex("""^<?\d+(?:\.\d+)?\s*(?:m|km)$""", RegexOption.IGNORE_CASE)
    private val MERCHANT_FEED_NOISE = Regex("""月售|半年售|热销|回头客|折|第.*名|件价|成长值|收货后|仅可购买|部分商品""")

    /** 锚点前面常见的页面标题 / 导航按钮 */
    private val BACKWARD_NOISE = Regex("""支付|付款|返回|关闭|结果|收银|订单|完成|详情""")

    /** 页面导航按钮（精确匹配）——「回首页」曾被当成京东这笔的商户名 */
    private val PAGE_NAV = Regex(
        """^(返回|回首页|返回首页|返回商家|返回商户|完成|查看订单|继续逛逛|再来一单|去逛逛|关闭|确定|取消)$"""
    )

    /**
     * 页面上的操作按钮，不是商户名。
     * 真事：美团付款页没有店名时，正向扫描第一个「像名字」的节点是「屏蔽」
     * （营销弹窗右上角的「屏蔽」按钮），于是账本里出现一笔商户名叫「屏蔽」的支出。
     */
    private val UI_ACTION = Regex("""屏蔽|关闭|举报|投诉|不感兴趣|退订|拒收|免打扰|我知道了|以后再说|残忍拒绝|跳过""")

    /** 按节点挑商户名：美团类页面优先往锚点前面找（店名在「支付成功」上面），其余 App 先往后找 */
    fun extractMerchant(nodes: List<String>, anchorIdx: Int, preferBackward: Boolean = false): String? {
        fun scanBackward(): String? {
            for (i in (anchorIdx - 1) downTo 0) {
                val raw = nodes[i].trim()
                if (!usableMerchant(raw)) continue
                return raw
            }
            return null
        }

        // 正向：从锚点后面第一个「可用」节点起，配送状态/推荐卡/按钮一律跳过
        fun scanForward(): String? {
            val from = (anchorIdx + 1).coerceAtLeast(0)
            for (i in from until nodes.size) {
                val raw = nodes[i].trim()
                if (!usableMerchant(raw)) continue
                return raw
            }
            return null
        }

        return if (preferBackward) scanBackward() ?: scanForward() else scanForward() ?: scanBackward()
    }

    /** 商户名候选是否可用（配送状态、推荐卡、按钮、金额、括号标签一律不可用） */
    private fun usableMerchant(raw: String): Boolean {
        if (raw.length !in 2..24) return false
        if (MERCHANT_NOISE.any { raw == it }) return false
        if (DISTANCE_LABEL.matches(raw) || MERCHANT_FEED_NOISE.containsMatchIn(raw)) return false
        if (AD_NODE.containsMatchIn(raw) || TIME_NODE.containsMatchIn(raw)) return false
        if (TwinRules.PAYMENT_METHOD_MARKERS.any { raw.contains(it) }) return false
        // 配送/订单状态行不是商户名：「商家正在备餐，骑手到店取货中」
        if (DELIVERY_STATE.containsMatchIn(raw)) return false
        // 推荐卡文案不是商户名：「双流区川渝火锅热销榜第 5 名」「150 减 6」
        if (PROMO_CARD.containsMatchIn(raw)) return false
        if (raw.any { it == '¥' || it == '￥' }) return false
        if (raw.none { it.isLetter() }) return false
        if (AMOUNT_NODE.matches(raw)) return false
        if (BACKWARD_NOISE.containsMatchIn(raw)) return false
        if (PAGE_NAV.matches(raw)) return false
        if (raw.startsWith("[") || raw.startsWith("【")) return false
        if (raw == "回复" || raw.startsWith("邀您")) return false
        // 「屏蔽」「关闭」「不感兴趣」这类按钮不是店名
        if (UI_ACTION.containsMatchIn(raw)) return false
        // 带感叹号的营销长句（「10元专属福利！送酒通用」）不是店名
        if (raw.contains('！') || raw.contains('!')) return false
        return true
    }

    /** 支付方式标签 */
    private val PAY_METHOD_LABEL = Regex(PAY_METHOD_LABELS.joinToString("|"))

    /** 支付方式：「零钱」「花呗」「招商银行信用卡(1234)」 */
    fun extractPayMethod(nodes: List<String>): String? =
        nodes.map { it.trim() }.firstOrNull { n ->
            n.length in 2..24 && TwinRules.PAYMENT_METHOD_MARKERS.any { n.contains(it) } && !AD_NODE.containsMatchIn(n)
        }

    /**
     * 原文：整页节点去掉广告条和重复项，按顺序拼起来，最长 500 字。
     * 尽量完整，方便事后点开核对是哪一页、哪一笔。
     */
    fun buildRawText(appName: String, nodes: List<String>): String {
        val kept = nodes.map { it.trim() }
            .filter { it.isNotEmpty() && it.length <= 60 && !AD_NODE.containsMatchIn(it) }
            .distinct()
        return ("[$appName 付款页] " + kept.joinToString(" / ")).take(500)
    }

    // ------------------------------------------------------------------ 主入口

    fun analyze(pkg: String, nodes: List<String>): Outcome {
        val appName = SCREEN_APPS[pkg] ?: return Outcome.NotResultPage
        val clean = nodes.map { it.trim() }.filter { it.isNotEmpty() }

        // 没有成功锚点的页面占 99%：直接静默返回，不浪费日志
        val anchors = anchorsFor(pkg)
        val anchorIdx = clean.indexOfFirst { n -> anchors.any { n.contains(it) } }
        if (anchorIdx < 0) return Outcome.NotResultPage

        if (hasRecommendationFeed(pkg, clean)) return Outcome.NotResultPage

        val raw = buildRawText(appName, clean)
        gate(pkg, clean)?.let { return Outcome.Rejected(it, raw) }

        val cents = extractAmount(clean, anchorIdx) ?: return Outcome.Rejected("结果页上没找到金额", raw)

        val merchant = extractMerchant(clean, anchorIdx, preferBackward = pkg.startsWith(MEITUAN_PACKAGE_PREFIX))
            ?: if (pkg == "com.taobao.taobao" && clean.any { it.contains("闪购") }) "淘宝闪购" else appName

        val isMeituan = pkg.startsWith(MEITUAN_PACKAGE_PREFIX)
        val payMethod = extractPayMethod(clean)
        val scene = when {
            pkg == "com.taobao.taobao" && clean.any { it.contains("闪购") } -> "淘宝闪购"
            pkg in PAY_PKGS -> "扫码/付款码"
            // 有支付方式的页是付款回执，不是下单页 —— 记「付款」，别写成「下单」
            isMeituan && payMethod != null -> "$appName 付款"
            else -> "$appName 下单"
        }
        val note = listOfNotNull(scene, payMethod).distinct().joinToString(" · ")

        return Outcome.Ok(
            TransactionParser.Parsed(
                amountCents = cents,
                type = TxType.EXPENSE,
                sourceApp = appName,
                merchant = merchant,
                rawText = raw,
                note = note,
            )
        )
    }
}
