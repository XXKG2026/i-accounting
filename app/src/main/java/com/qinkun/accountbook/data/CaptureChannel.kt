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

        fun labelOf(channel: String): String = when (channel) {
            GENERIC_NOTIFICATION -> "通知"
            GENERIC_PAGE -> "付款页"
            UNKNOWN -> "未知通道"
            else -> entries.firstOrNull { it.name == channel }?.label ?: channel
        }
    }
}
