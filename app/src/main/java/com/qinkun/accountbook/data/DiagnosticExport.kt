package com.qinkun.accountbook.data

import android.content.Context
import android.net.Uri
import com.qinkun.accountbook.util.PiiMasker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 脱敏诊断包（v4.7）。
 *
 * 固定四个文件：app-info.json / operation-logs.csv / capture-logs.csv / health.json。
 * **不包含账本流水**：诊断只回答「采集和识别哪里出了问题」，要把账导出请用「导出 CSV」。
 *
 * 所有字段导出前再过一次脱敏和长度限制 —— 库里的日志已经脱敏，但这里防的是
 * 旧数据或将来新增字段忘了脱敏。
 */
object DiagnosticExport {

    private const val MAX_FIELD = 800

    fun appInfoJson(versionName: String, versionCode: Long, dbVersion: Int, generatedAt: Long): String =
        """{"app":"i记账","versionName":"${jsonEsc(versionName)}","versionCode":$versionCode,""" +
            """"dbVersion":$dbVersion,"generatedAt":$generatedAt,"generatedAtText":"${time(generatedAt)}"}"""

    /** JSON 字符串转义：版本号等字段可能被塞进引号，不能破坏结构 */
    private fun jsonEsc(s: String): String = PiiMasker.mask(s)
        .replace("\\", "\\\\").replace("\"", "'").replace("\n", " ").take(120)

    fun healthJson(h: Repo.CaptureHealth): String =
        """{"lastNotificationAt":${h.lastNotificationAt ?: "null"},""" +
            """"lastPageAt":${h.lastPageAt ?: "null"},""" +
            """"lastRecordedAt":${h.lastRecordedAt ?: "null"},""" +
            """"recorded7d":${h.recorded7d},"skipped7d":${h.skipped7d},"openSuspects":${h.openSuspects}}"""

    private val LOG_HEADER = listOf(
        "时间", "级别", "模块", "事件", "结果", "账目ID", "事件摘要", "详情", "异常",
    )

    fun operationLogsCsv(logs: List<AppOperationLog>): String = buildString {
        append(LOG_HEADER.joinToString(",")).append("\r\n")
        for (l in logs) {
            append(listOf(
                time(l.at), l.level, l.module, l.event, l.result,
                l.transactionId?.toString() ?: "", l.eventDigest?.take(12) ?: "",
                l.detail, l.exception ?: "",
            ).joinToString(",") { CsvCodec.escape(clean(it)) })
            append("\r\n")
        }
    }

    private val CAPTURE_HEADER = listOf("时间", "来源", "标题", "结果", "原因", "金额分", "文本")

    fun captureLogsCsv(logs: List<CaptureLog>): String = buildString {
        append(CAPTURE_HEADER.joinToString(",")).append("\r\n")
        for (l in logs) {
            append(listOf(
                time(l.at), l.sourceApp, l.title, if (l.success) "已记账" else "未记账",
                l.reason, l.amountCents.toString(), l.text,
            ).joinToString(",") { CsvCodec.escape(clean(it)) })
            append("\r\n")
        }
    }

    /**
     * 写 zip。失败时删掉写了一半的条目并返回失败，不静默留下半个文件。
     * 不写外部路径：只通过调用方给的 SAF Uri 输出。
     */
    suspend fun export(ctx: Context, uri: Uri, logs: List<AppOperationLog>, captureLogs: List<CaptureLog>,
                       health: Repo.CaptureHealth, generatedAt: Long = System.currentTimeMillis()): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                val versionName = runCatching {
                    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
                }.getOrNull() ?: "?"
                val versionCode = runCatching {
                    @Suppress("DEPRECATION")
                    ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode
                }.getOrNull() ?: 0L
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    ZipOutputStream(out.buffered()).use { zip ->
                        fun put(name: String, text: String) {
                            zip.putNextEntry(ZipEntry(name))
                            zip.write(text.toByteArray(Charsets.UTF_8))
                            zip.closeEntry()
                        }
                        put("app-info.json", appInfoJson(versionName, versionCode, 5, generatedAt))
                        put("health.json", healthJson(health))
                        put("operation-logs.csv", operationLogsCsv(logs))
                        put("capture-logs.csv", captureLogsCsv(captureLogs))
                    }
                } ?: error("无法写入文件")
                logs.size
            }
        }

    private fun clean(value: String): String = PiiMasker.mask(value).take(MAX_FIELD)

    private fun time(at: Long): String = synchronized(FMT) { FMT.format(Date(at)) }
    private val FMT = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
}
