package com.qinkun.accountbook.data

/** Assigned by structured service entry points, never inferred from raw transaction text. */
enum class CaptureChannel(val label: String) {
    ALIPAY_TRADE_NOTIFICATION("支付宝交易提醒"),
    ALIPAY_RESULT_PAGE("支付宝支付成功页"),
    ALIPAY_AUTOPAY_SUCCESS_NOTIFICATION("支付宝自动缴费通知");

    companion object {
        /** 跨通道自动合并的时间窗：只把一条通知和一个页面配成一对。 */
        const val WINDOW_MS = 2_000L

        /**
         * 疑似重复的观察窗：超出自动合并窗口、或同一通道再次出现同额事件时，
         * 不合并，只放进「待确认」让用户决定。
         */
        const val SUSPECT_WINDOW_MS = 5 * 60_000L

        /** 一次采集最多挂几条疑似重复，防止同额高频场景刷屏 */
        const val MAX_SUSPECTS = 3

        /** 证据表里非支付宝通道的标记 */
        const val GENERIC_NOTIFICATION = "NOTIFICATION"
        const val GENERIC_PAGE = "RESULT_PAGE"
        const val UNKNOWN = "UNKNOWN"

        /**
         * v4.9 通用通道关联窗：不同 App（美团通知 + 支付宝提醒）对同一笔付款各自记一条时，
         * 金额和方向一致即视为同一笔。只覆盖跨 App，不覆盖同 App 连续同额付款。
         */
        const val GENERIC_WINDOW_MS = 10_000L

        /**
         * v4.9 同页面重扫窗：同一 App、同一商户的付款页被重复采集时，
         * 后一次可能是页面重绘/金额读错。窗口内保留先到的金额，不新增账目。
         */
        const val RESCAN_WINDOW_MS = 3_000L

        /** 通知与付款页跨时段配对窗：旧付款页被延迟补抓/重开时，只把不同通道配成一对。 */
        const val LATE_CROSS_CHANNEL_WINDOW_MS = 12 * 60 * 60_000L

        /** 同一付款页指纹重现时，间隔至少 30 分钟才算「重看旧页」（短间隔离开再回交给会话层按两笔处理）。 */
        const val PAGE_REVISIT_MIN_GAP_MS = 30 * 60_000L
        const val PAGE_REVISIT_WINDOW_MS = 12 * 60 * 60_000L

        fun labelOf(channel: String): String = when (channel) {
            GENERIC_NOTIFICATION -> "通知"
            GENERIC_PAGE -> "付款页"
            UNKNOWN -> "未知通道"
            else -> entries.firstOrNull { it.name == channel }?.label ?: channel
        }
    }
}
