package com.qinkun.accountbook.data

/**
 * 一次采集的决策结果（v4.7）。
 *
 * 以前 `insertIfNew` 只返回 id，-1 表示「没新增」，但说不清是重放、
 * 订单号合并还是按金额时间猜的自动合并。把决策带出来，服务层才能写清楚操作日志。
 */
data class CaptureOutcome(
    /** 新增或命中的账目 id；重放/合并且没有新增时是命中那条的 id，逻辑上仍是 -1 表示未新增 */
    val id: Long,
    /** [INSERTED] / [REPLAY] / [ORDER_MERGED] / [AUTO_MERGED] */
    val kind: String,
    /** 人能读懂的原因，直接进操作日志 */
    val reason: String,
    /** 本次新增的疑似重复条数 */
    val suspectCount: Int = 0,
    /** 重放或合并时命中的账目 */
    val targetId: Long? = null,
) {
    val inserted: Boolean get() = kind == INSERTED

    companion object {
        const val INSERTED = "INSERTED"
        const val REPLAY = "REPLAY"
        const val ORDER_MERGED = "ORDER_MERGED"
        const val AUTO_MERGED = "AUTO_MERGED"
    }
}
