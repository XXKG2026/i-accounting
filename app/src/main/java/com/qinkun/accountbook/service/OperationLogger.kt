package com.qinkun.accountbook.service

import android.util.Log
import com.qinkun.accountbook.data.AppOperationLog
import com.qinkun.accountbook.data.AppOperationLogDao
import com.qinkun.accountbook.data.OperationLevel
import com.qinkun.accountbook.data.OperationModule
import com.qinkun.accountbook.data.OperationResult
import com.qinkun.accountbook.util.PiiMasker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 统一的 APP 操作日志入口（v4.7）。
 *
 * 三条约定，改代码时别破坏：
 *   1. **不抛异常**：日志写失败只进 logcat，绝不影响账目入库或服务存活。
 *   2. **不记录隐私原文**：detail 只放结构化字段，入库前统一脱敏、限长。
 *   3. **不放进业务事务**：调用方在业务成功后记录，避免日志失败连累流水。
 *
 * 直接存枚举名（字符串），不存序号：以后加减枚举值不会让历史日志读错。
 */
class OperationLogger(private val dao: AppOperationLogDao) {

    suspend fun record(
        level: OperationLevel,
        module: OperationModule,
        event: String,
        result: OperationResult,
        transactionId: Long? = null,
        eventDigest: String? = null,
        detail: Map<String, Any?> = emptyMap(),
        error: Throwable? = null,
        now: Long = System.currentTimeMillis(),
    ) {
        runCatching {
            dao.insert(
                AppOperationLog(
                    at = now,
                    level = level.name,
                    module = module.name,
                    event = event,
                    result = result.name,
                    transactionId = transactionId,
                    eventDigest = eventDigest?.takeIf { it.isNotBlank() },
                    detail = encodeDetail(detail),
                    exception = error?.let(::describeError),
                )
            )
        }.onFailure { Log.e(TAG, "操作日志写入失败（不影响业务）: $event", it) }
    }

    /** 非挂起场景用：在调用方的作用域里异步写，仍然吞掉异常。 */
    fun recordAsync(
        scope: CoroutineScope,
        level: OperationLevel,
        module: OperationModule,
        event: String,
        result: OperationResult,
        transactionId: Long? = null,
        eventDigest: String? = null,
        detail: Map<String, Any?> = emptyMap(),
        error: Throwable? = null,
    ) {
        scope.launch {
            record(level, module, event, result, transactionId, eventDigest, detail, error)
        }
    }

    suspend fun prune(keepDays: Int, now: Long = System.currentTimeMillis()): Int =
        runCatching { dao.prune(now - keepDays * 24L * 60 * 60 * 1000) }.getOrDefault(0)

    companion object {
        private const val TAG = "OperationLog"

        /** 单条详情上限：够复盘，又不会把库撑大 */
        const val MAX_DETAIL_CHARS = 2_000
        const val MAX_EXCEPTION_CHARS = 300

        /**
         * 结构化详情 → JSON。
         * 键排序保证同样输入产生同样输出，方便测试和肉眼比对；
         * 所有字符串先脱敏再转义，最后整体截断。
         */
        fun encodeDetail(detail: Map<String, Any?>): String {
            if (detail.isEmpty()) return "{}"
            val body = detail.toSortedMap().entries.joinToString(",") { (k, v) ->
                "\"" + escape(PiiMasker.mask(k)) + "\":" + encodeValue(v)
            }
            val json = "{$body}"
            return if (json.length > MAX_DETAIL_CHARS) json.take(MAX_DETAIL_CHARS) + "…" else json
        }

        private fun encodeValue(value: Any?): String = when (value) {
            null -> "null"
            is Number, is Boolean -> value.toString()
            is Iterable<*> -> value.joinToString(",", "[", "]") { encodeValue(it) }
            is Map<*, *> -> encodeDetail(value.entries.associate { it.key.toString() to it.value })
            else -> "\"" + escape(PiiMasker.mask(value.toString())) + "\""
        }

        private fun escape(s: String): String = buildString(s.length + 8) {
            for (c in s) when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append(" ")
                '\r' -> append(" ")
                '\t' -> append(" ")
                else -> if (c < ' ') append(' ') else append(c)
            }
        }

        /** 只留类名和一句脱敏消息，不存堆栈 —— 堆栈里常带完整原文 */
        fun describeError(error: Throwable): String {
            val message = PiiMasker.mask(error.message.orEmpty()).replace('\n', ' ')
            val text = error.javaClass.simpleName + if (message.isBlank()) "" else ": $message"
            return text.take(MAX_EXCEPTION_CHARS)
        }
    }
}
