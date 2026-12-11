package com.qinkun.accountbook.data

/** Assigned by structured service entry points, never inferred from raw transaction text. */
enum class CaptureChannel {
    ALIPAY_TRADE_NOTIFICATION,
    ALIPAY_RESULT_PAGE,
    ALIPAY_AUTOPAY_SUCCESS_NOTIFICATION;

    companion object { const val WINDOW_MS = 2_000L }
}
