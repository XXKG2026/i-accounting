package com.qinkun.accountbook

import android.util.Log
import com.qinkun.accountbook.data.AppOperationLog
import com.qinkun.accountbook.data.AppOperationLogDao
import com.qinkun.accountbook.data.OperationLevel
import com.qinkun.accountbook.data.OperationModule
import com.qinkun.accountbook.data.OperationResult
import com.qinkun.accountbook.service.OperationLogger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class OperationLoggerTest {

    private class FakeDao(private val fail: Boolean = false) : AppOperationLogDao {
        val rows = mutableListOf<AppOperationLog>()
        override suspend fun insert(log: AppOperationLog): Long {
            if (fail) error("synthetic write failure")
            val row = log.copy(id = rows.size + 1L); rows += row; return row.id
        }
        override fun recent(limit: Int): Flow<List<AppOperationLog>> = emptyFlow()
        override suspend fun recentOnce(limit: Int): List<AppOperationLog> = rows.take(limit)
        override fun byLevel(level: String, limit: Int): Flow<List<AppOperationLog>> = emptyFlow()
        override suspend fun count(): Int = rows.size
        override suspend fun prune(before: Long): Int {
            val before2 = rows.size
            rows.removeAll { it.at < before }
            return before2 - rows.size
        }
        override suspend fun clear(): Int { val n = rows.size; rows.clear(); return n }
    }

    @Test fun detailIsMaskedAndBounded() = runBlocking {
        val dao = FakeDao()
        OperationLogger(dao).record(
            OperationLevel.INFO, OperationModule.PARSER, "NOTIFICATION_PARSED", OperationResult.SUCCESS,
            detail = mapOf(
                "phone" to "13800138000",
                "card" to "6222 0212 3456 7890",
                "idCard" to "110101199003071234",
                "message" to "甲".repeat(5_000),
            ),
            now = 1_000,
        )
        val detail = dao.rows.single().detail
        assertFalse(detail.contains("13800138000"))
        assertFalse(detail.contains("6222 0212 3456 7890"))
        assertFalse(detail.contains("110101199003071234"))
        assertTrue(detail.length <= OperationLogger.MAX_DETAIL_CHARS + 1)
    }

    @Test fun writeFailureNeverEscapes() = runBlocking {
        val logger = OperationLogger(FakeDao(fail = true))
        // 不抛异常就是通过；业务可以继续
        logger.record(OperationLevel.INFO, OperationModule.NOTIFY, "NOTIFICATION_RECEIVED",
            OperationResult.SUCCESS, now = 1_000)
        assertEquals(0, runCatching { logger.prune(7, now = 2_000) }.getOrThrow())
    }

    @Test fun exceptionKeepsClassNameAndDropsStack() = runBlocking {
        val dao = FakeDao()
        val error = IllegalStateException("账号 13800138000 写入失败")
        OperationLogger(dao).record(OperationLevel.ERROR, OperationModule.DATABASE,
            "TX_TRANSACTION_FAILED", OperationResult.FAILED, error = error, now = 1_000)
        val exception = dao.rows.single().exception.orEmpty()
        assertTrue(exception.startsWith("IllegalStateException"))
        assertFalse(exception.contains("13800138000"))
        assertFalse(exception.contains("at com.qinkun"))
    }

    @Test fun detailKeysAreStableAndEnumsStoredAsNames() = runBlocking {
        val dao = FakeDao()
        OperationLogger(dao).record(OperationLevel.WARN, OperationModule.BACKUP, "IMPORT_FINISHED",
            OperationResult.REJECTED, transactionId = 7, eventDigest = "abc",
            detail = mapOf("b" to 2, "a" to 1), now = 5)
        val row = dao.rows.single()
        assertEquals("""{"a":1,"b":2}""", row.detail)
        assertEquals("WARN", row.level)
        assertEquals("BACKUP", row.module)
        assertEquals("REJECTED", row.result)
        assertEquals(7L, row.transactionId)
        assertEquals("abc", row.eventDigest)
    }

    @Test fun pruneRemovesOnlyOldRows() = runBlocking {
        val dao = FakeDao()
        val logger = OperationLogger(dao)
        val day = 24L * 60 * 60 * 1000
        val now = 10 * day
        logger.record(OperationLevel.INFO, OperationModule.APP, "A", OperationResult.SUCCESS, now = now - 8 * day)
        logger.record(OperationLevel.INFO, OperationModule.APP, "B", OperationResult.SUCCESS, now = now - 1 * day)
        assertEquals(1, logger.prune(7, now = now))
        assertEquals(listOf("B"), dao.rows.map { it.event })
    }
}
