package com.qinkun.accountbook.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 待用户确认的事项（v4.6）。
 *
 * 两种：
 *  · [SUSPECT_DUPLICATE]：两条账目可能是同一笔，但证据不够，**没有自动合并**。
 *    宁可多显示一笔让用户决定，也不静默吞掉一笔真实付款。
 *  · [AUTO_MERGED]：没有订单号、只按金额和时间自动合并的。合并是推断，
 *    列出来给用户一个「拆开」的机会。
 *
 * 相关账目被删时事项跟着删（CASCADE），用户删掉重复项就等于处理完了。
 */
@Entity(
    tableName = "review_items",
    foreignKeys = [
        ForeignKey(entity = Transaction::class, parentColumns = ["id"],
            childColumns = ["primaryTxId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = Transaction::class, parentColumns = ["id"],
            childColumns = ["otherTxId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("primaryTxId"), Index("otherTxId"), Index("status")],
)
data class ReviewItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    /** 疑似重复里较早的那笔；自动合并里合并后的那笔 */
    val primaryTxId: Long,
    /** 疑似重复里较新的那笔；自动合并为空 */
    val otherTxId: Long?,
    /** 自动合并时被并进来的那条证据 */
    val evidenceId: Long?,
    val reason: String,
    val createdAt: Long,
    val status: String = OPEN,
    val resolvedAt: Long? = null,
) {
    companion object {
        const val SUSPECT_DUPLICATE = "SUSPECT_DUPLICATE"
        const val AUTO_MERGED = "AUTO_MERGED"

        const val OPEN = "OPEN"
        /** 用户确认是两笔 */
        const val KEPT_BOTH = "KEPT_BOTH"
        /** 用户确认是同一笔并合并 */
        const val MERGED = "MERGED"
        /** 用户把自动合并拆开了 */
        const val SPLIT = "SPLIT"
        /** 用户确认自动合并没问题 */
        const val ACKED = "ACKED"
        /** 和另一条待确认是同一对账目，已被去重 */
        const val SUPERSEDED = "SUPERSEDED"
    }
}
