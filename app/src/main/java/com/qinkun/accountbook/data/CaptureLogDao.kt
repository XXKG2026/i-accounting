package com.qinkun.accountbook.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface CaptureLogDao {

    @Insert
    suspend fun insert(log: CaptureLog): Long

    @Query("SELECT * FROM capture_logs ORDER BY at DESC LIMIT :limit")
    fun recent(limit: Int = 100): Flow<List<CaptureLog>>

    /** 只保留最近 N 天，避免无限增长 */
    @Query("DELETE FROM capture_logs WHERE at < :before")
    suspend fun prune(before: Long): Int

    @Query("DELETE FROM capture_logs")
    suspend fun clear()

    // ---- v4.6：采集健康检查 ----

    /** 最近一次收到支持 App 的通知（不论认没认出） */
    @Query(
        """SELECT MAX(at) FROM capture_logs
           WHERE sourceApp != '手动操作' AND title != '付款页（无障碍）' AND title != '支付宝通道关联'"""
    )
    suspend fun lastNotificationAt(): Long?

    /** 最近一次无障碍读到像付款页的页面 */
    @Query("SELECT MAX(at) FROM capture_logs WHERE title = '付款页（无障碍）'")
    suspend fun lastPageAt(): Long?

    /** 最近一次自动记上账 */
    @Query("SELECT MAX(at) FROM capture_logs WHERE success = 1 AND sourceApp != '手动操作'")
    suspend fun lastRecordedAt(): Long?

    @Query("SELECT COUNT(*) FROM capture_logs WHERE at >= :since AND success = 1 AND sourceApp != '手动操作'")
    suspend fun countRecordedSince(since: Long): Int

    /** 收到了但没记账的（不含「重复已处理」和合并诊断） */
    @Query(
        """SELECT COUNT(*) FROM capture_logs
           WHERE at >= :since AND success = 0 AND sourceApp != '手动操作'
             AND title != '支付宝通道关联' AND reason NOT LIKE '同一采集事件%'"""
    )
    suspend fun countSkippedSince(since: Long): Int

    @Query("SELECT COUNT(*) FROM capture_logs WHERE at >= :since AND success = 1")
    suspend fun countSuccessSince(since: Long): Int

    /**
     * 「支付迹象」：某 App 在 :since 之后有过**不是纯聊天**的通知记录。
     * 用来给付款提醒加闸门 —— 纯聊天（reason 含"疑似聊天"）不算迹象，
     * 否则每次聊完天退出微信都会弹「好像有一笔没记上」。
     */
    @Query(
        """SELECT COUNT(*) FROM capture_logs
           WHERE at >= :since AND sourceApp = :app AND success = 0
             AND COALESCE(reason, '') NOT LIKE '%疑似聊天%'"""
    )
    suspend fun countPaymentSignalsSince(app: String, since: Long): Int
}
