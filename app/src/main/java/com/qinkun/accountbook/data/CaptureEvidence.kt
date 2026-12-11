package com.qinkun.accountbook.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一次自动采集留下的证据（v4.6）。
 *
 * 为什么单独一张表：以前合并两次采集后，只剩一条账目和拼在一起的原文，
 * 事后说不清「这笔是哪几次采集合成的、为什么合」，误合并了也拆不开。
 * 每次采集原样存一份快照，账目详情里能逐条看，拆分时按快照还原。
 *
 * 账目被删时证据跟着删（CASCADE）。
 */
@Entity(
    tableName = "capture_evidence",
    foreignKeys = [ForeignKey(entity = Transaction::class, parentColumns = ["id"],
        childColumns = ["transactionId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("transactionId"), Index("eventDigest")],
)
data class CaptureEvidence(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val transactionId: Long,
    /** 采集事件 ID 的摘要；同一事件重放时用来认出自己。无事件 ID 时为空串 */
    val eventDigest: String,
    /** [CaptureChannel] 名或通用通道标记 */
    val channel: String,
    /** 证据被观测到的时间（通知发布时间 / 页面扫描时间） */
    val observedAt: Long,
    val amountCents: Long,
    val type: TxType,
    val merchant: String,
    val category: String,
    val note: String,
    val sourceApp: String,
    val rawText: String,
    /** INSERTED / MERGED / SPLIT */
    val decision: String,
    /** 人能读懂的处理原因 */
    val reason: String,
    /** 这次采集新登记的身份（换行分隔），拆分时原样搬走 */
    val identities: String,
) {
    companion object {
        const val INSERTED = "INSERTED"
        const val MERGED = "MERGED"
        const val SPLIT = "SPLIT"
    }
}
