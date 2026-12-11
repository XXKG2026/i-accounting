package com.qinkun.accountbook.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AppOperationLogDao {

    @Insert
    suspend fun insert(log: AppOperationLog): Long

    @Query("SELECT * FROM app_operation_logs ORDER BY at DESC, id DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<AppOperationLog>>

    @Query("SELECT * FROM app_operation_logs ORDER BY at DESC, id DESC LIMIT :limit")
    suspend fun recentOnce(limit: Int): List<AppOperationLog>

    @Query("SELECT * FROM app_operation_logs WHERE level = :level ORDER BY at DESC, id DESC LIMIT :limit")
    fun byLevel(level: String, limit: Int): Flow<List<AppOperationLog>>

    @Query("SELECT COUNT(*) FROM app_operation_logs")
    suspend fun count(): Int

    @Query("DELETE FROM app_operation_logs WHERE at < :before")
    suspend fun prune(before: Long): Int

    @Query("DELETE FROM app_operation_logs")
    suspend fun clear(): Int
}
