package com.qinkun.accountbook.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.qinkun.accountbook.data.AppOperationLog
import com.qinkun.accountbook.data.OperationLevel
import com.qinkun.accountbook.data.Repo
import kotlinx.coroutines.launch

/**
 * 操作日志查看（v4.7）。
 *
 * 显示时间、级别、模块、事件、结果、账目 ID 和详情；点开一条看完整 detail。
 * 只读，不修改任何账目。
 */
@Composable
fun OperationLogDialog(repo: Repo, onDismiss: () -> Unit) {
    var level by remember { mutableStateOf<OperationLevel?>(null) }
    var logs by remember { mutableStateOf<List<AppOperationLog>?>(null) }
    var error by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun load() {
        runCatching { repo.operationLogsOnce(300) }
            .onSuccess { logs = it; error = false }
            .onFailure { error = true }
    }
    LaunchedEffect(Unit) { load() }

    val shown = logs.orEmpty().filter { level == null || it.level == level?.name }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.9f),
            shape = RoundedCornerShape(UiRadius.card),
            color = AppColor.paper,
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Text("操作日志", fontSize = UiType.heading, fontWeight = FontWeight.Bold, color = AppColor.ink)
                Spacer(Modifier.height(UiSpace.s4))
                Text(
                    "记录采集、识别、去重决策和你的改删操作。保留 7 天，不含完整原文和账号信息。",
                    fontSize = UiType.supporting, color = AppColor.inkSoft,
                )
                Spacer(Modifier.height(UiSpace.s12))
                Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                    AppFilterChip(level == null, { level = null }, { Text("全部", fontSize = UiType.supporting) })
                    listOf(OperationLevel.INFO, OperationLevel.WARN, OperationLevel.ERROR).forEach { l ->
                        AppFilterChip(level == l, { level = if (level == l) null else l },
                            { Text(levelText(l), fontSize = UiType.supporting) })
                    }
                }
                Spacer(Modifier.height(UiSpace.s8))
                when {
                    logs == null && !error -> TransactionLoadingState(Modifier.weight(1f))
                    error -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TransactionErrorState("读取操作日志失败，请重试", onRetry = { scope.launch { load() } })
                    }
                    shown.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TransactionEmptyState("还没有操作日志", "开启自动记账后，采集和识别过程会记录在这里")
                    }
                    else -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                        items(shown, key = { it.id }) { log ->
                            OperationLogRow(log, expanded == log.id) { expanded = if (expanded == log.id) null else log.id }
                        }
                    }
                }
                Spacer(Modifier.height(UiSpace.s8))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { scope.launch { load() } }, modifier = Modifier.heightIn(min = UiSize.touchTarget)) {
                        Text("刷新", fontSize = UiType.supporting, color = AppColor.accentDeep)
                    }
                    TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = UiSize.touchTarget)) {
                        Text("关闭", fontSize = UiType.supporting)
                    }
                }
            }
        }
    }
}

@Composable
private fun OperationLogRow(log: AppOperationLog, expanded: Boolean, onToggle: () -> Unit) {
    val color = when (log.level) {
        OperationLevel.ERROR.name -> AppColor.expense
        OperationLevel.WARN.name -> AppColor.accentDeep
        else -> AppColor.income
    }
    Surface(
        shape = RoundedCornerShape(UiRadius.row), color = AppColor.surface,
        border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.7f)),
        onClick = onToggle, modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(UiSpace.s12)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(timeText(log.at), fontSize = UiType.supporting, color = AppColor.inkSoft)
                Spacer(Modifier.width(UiSpace.s8))
                Text(log.level, fontSize = UiType.supporting, fontWeight = FontWeight.SemiBold, color = color)
                Spacer(Modifier.weight(1f))
                Text(log.module, fontSize = UiType.supporting, color = AppColor.inkSoft)
            }
            Text(log.event + " · " + log.result, fontSize = UiType.supporting,
                fontWeight = FontWeight.Medium, color = AppColor.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (log.transactionId != null) {
                Text("账目 #${log.transactionId}", fontSize = UiType.supporting, color = AppColor.inkSoft)
            }
            if (expanded) {
                if (log.detail.isNotBlank()) {
                    Spacer(Modifier.height(UiSpace.s4))
                    Text(log.detail, fontSize = UiType.supporting, color = AppColor.inkSoft)
                }
                log.exception?.let {
                    Spacer(Modifier.height(UiSpace.s4))
                    Text(it, fontSize = UiType.supporting, color = AppColor.expense)
                }
            }
        }
    }
}

private fun levelText(level: OperationLevel) = when (level) {
    OperationLevel.INFO -> "信息"
    OperationLevel.WARN -> "提醒"
    OperationLevel.ERROR -> "错误"
}
