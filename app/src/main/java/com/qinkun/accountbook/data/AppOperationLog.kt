package com.qinkun.accountbook.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 一条 APP 操作日志（v4.7）。
 *
 * 为什么单独一张表：出问题时需要回答「这条通知收到了吗、解析成什么、为什么没记上、
 * 是自动合并还是被谁删了」。capture_logs 只记采集结果，看不到去重决策和用户操作；
 * 系统 logcat 又会滚动丢失。这张表把整条链路串起来。
 *
 * 和数据表的关系：同一个数据库文件，但职责独立。写日志失败不影响账目
 * （见 [com.qinkun.accountbook.service.OperationLogger]）。
 * 文本入库前已脱敏、限长，默认保留 7 天。
 */
@Entity(
    tableName = "app_operation_logs",
    indices = [Index("at"), Index("event"), Index("module")],
)
data class AppOperationLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    /** [OperationLevel] 名 */
    val level: String,
    /** [OperationModule] 名 */
    val module: String,
    /** 稳定事件名，见 [OpEvent] */
    val event: String,
    /** [OperationResult] 名 */
    val result: String,
    val transactionId: Long? = null,
    /** 采集事件 ID 的摘要，不存原始 ID */
    val eventDigest: String? = null,
    /** 脱敏、限长后的 JSON */
    val detail: String = "",
    /** 异常类名 + 脱敏后的简短消息，不含堆栈 */
    val exception: String? = null,
)

enum class OperationLevel { INFO, WARN, ERROR }

enum class OperationModule { APP, UI, NOTIFY, ACCESSIBILITY, PARSER, DATABASE, BACKUP }

enum class OperationResult { SUCCESS, REJECTED, FAILED }

/** 事件名常量：记录和查询都按这些字符串匹配，改名等于断开历史数据。 */
object OpEvent {
    // 生命周期 / 权限
    const val APP_START = "APP_START"
    const val APP_FOREGROUND = "APP_FOREGROUND"
    const val SERVICE_CONNECTED = "SERVICE_CONNECTED"
    const val SERVICE_DISCONNECTED = "SERVICE_DISCONNECTED"
    const val SERVICE_REBIND_REQUESTED = "SERVICE_REBIND_REQUESTED"

    // 通知采集
    const val NOTIFICATION_RECEIVED = "NOTIFICATION_RECEIVED"
    const val NOTIFICATION_PARSED = "NOTIFICATION_PARSED"
    const val NOTIFICATION_REJECTED = "NOTIFICATION_REJECTED"
    const val NOTIFICATION_WRITE_SUCCESS = "NOTIFICATION_WRITE_SUCCESS"
    const val NOTIFICATION_WRITE_DUPLICATE = "NOTIFICATION_WRITE_DUPLICATE"

    // 页面采集
    const val PAGE_CAPTURED = "PAGE_CAPTURED"
    const val PAGE_REJECTED = "PAGE_REJECTED"
    const val PAGE_WRITE_SUCCESS = "PAGE_WRITE_SUCCESS"
    const val PAGE_WRITE_DUPLICATE = "PAGE_WRITE_DUPLICATE"

    // 去重决策
    const val TX_INSERTED = "TX_INSERTED"
    const val TX_EVENT_REPLAY = "TX_EVENT_REPLAY"
    const val TX_ORDER_MERGED = "TX_ORDER_MERGED"
    const val TX_AUTO_MERGED = "TX_AUTO_MERGED"
    const val TX_SUSPECT_CREATED = "TX_SUSPECT_CREATED"
    const val TX_REVIEW_MERGED = "TX_REVIEW_MERGED"
    const val TX_REVIEW_KEPT_BOTH = "TX_REVIEW_KEPT_BOTH"
    const val TX_REVIEW_ACKED = "TX_REVIEW_ACKED"
    const val TX_AUTO_MERGE_SPLIT = "TX_AUTO_MERGE_SPLIT"
    const val TX_TRANSACTION_FAILED = "TX_TRANSACTION_FAILED"

    // 用户操作
    const val MANUAL_ADD = "MANUAL_ADD"
    const val MANUAL_UPDATE = "MANUAL_UPDATE"
    const val MANUAL_DELETE = "MANUAL_DELETE"

    // 导入导出
    const val IMPORT_STARTED = "IMPORT_STARTED"
    const val IMPORT_FINISHED = "IMPORT_FINISHED"
    const val IMPORT_FAILED = "IMPORT_FAILED"
    const val EXPORT_STARTED = "EXPORT_STARTED"
    const val EXPORT_FINISHED = "EXPORT_FINISHED"
    const val EXPORT_FAILED = "EXPORT_FAILED"
    const val DIAGNOSTIC_EXPORTED = "DIAGNOSTIC_EXPORTED"
}
