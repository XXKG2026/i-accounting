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
