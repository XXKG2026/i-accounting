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
import com.qinkun.accountbook.data.CaptureChannel
import com.qinkun.accountbook.data.CaptureEvidence
import com.qinkun.accountbook.data.Repo
import com.qinkun.accountbook.data.ReviewItem
import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TxType
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 待确认中心（v4.6）。
 *
 * 「疑似重复」：两笔可能是同一笔，但证据不够，App 没有替用户决定。
 * 「自动合并」：没有订单号、只按金额和时间合并的，可以一键拆开。
 */
@Composable
fun ReviewCenterDialog(repo: Repo, onDismiss: () -> Unit) {
    val entries by remember(repo) { repo.openReviewEntries() }.collectAsState(initial = null)
    var tab by remember { mutableStateOf(ReviewItem.SUSPECT_DUPLICATE) }
    var busyId by remember { mutableStateOf<Long?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun act(id: Long, done: String, refused: String = "这条已经处理过了", block: suspend () -> Boolean) {
        busyId = id
        message = null
        scope.launch {
            message = runCatching { block() }.fold(
                { ok -> if (ok) done else refused },
                { "操作失败，请重试" },
            )
            busyId = null
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.9f),
            shape = RoundedCornerShape(UiRadius.card),
            color = AppColor.paper,
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Text("待确认", fontSize = UiType.heading, fontWeight = FontWeight.Bold, color = AppColor.ink)
                Spacer(Modifier.height(UiSpace.s4))
                Text(
                    "证据不够时 App 不替你决定：是同一笔就合并，是两笔就保留。自动合并的也能拆开。",
                    fontSize = UiType.supporting, color = AppColor.inkSoft,
                )
                Spacer(Modifier.height(UiSpace.s12))
                val all = entries.orEmpty()
                val suspects = all.filter { it.item.kind == ReviewItem.SUSPECT_DUPLICATE }
                val merges = all.filter { it.item.kind == ReviewItem.AUTO_MERGED }
                Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                    AppFilterChip(tab == ReviewItem.SUSPECT_DUPLICATE, { tab = ReviewItem.SUSPECT_DUPLICATE },
                        { Text("疑似重复 ${suspects.size}", fontSize = UiType.supporting) })
                    AppFilterChip(tab == ReviewItem.AUTO_MERGED, { tab = ReviewItem.AUTO_MERGED },
                        { Text("自动合并 ${merges.size}", fontSize = UiType.supporting) })
                }
                message?.let {
                    Spacer(Modifier.height(UiSpace.s8))
                    Text(it, fontSize = UiType.supporting,
                        color = if (it.startsWith("操作失败")) AppColor.expense else AppColor.income)
                }
                Spacer(Modifier.height(UiSpace.s12))
                val shown = if (tab == ReviewItem.SUSPECT_DUPLICATE) suspects else merges
                when {
                    entries == null -> TransactionLoadingState(Modifier.weight(1f))
                    shown.isEmpty() -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TransactionEmptyState(
                            title = if (tab == ReviewItem.SUSPECT_DUPLICATE) "没有疑似重复" else "没有待核对的自动合并",
                            detail = "新出现时会在首页提醒",
                        )
                    }
                    else -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiSpace.s12)) {
                        items(shown, key = { it.item.id }) { e ->
                            val busy = busyId == e.item.id
                            if (e.item.kind == ReviewItem.SUSPECT_DUPLICATE) {
                                SuspectCard(e, busy,
                                    onMerge = { act(e.item.id, "已合并成一笔",
                                        "两笔的金额或方向已经不一致，无法合并；可以选「是两笔，都保留」"
                                    ) { repo.mergeSuspect(e.item.id) != null } },
                                    onKeep = { act(e.item.id, "已确认是两笔") { repo.keepBoth(e.item.id) } },
                                )
                            } else {
                                AutoMergeCard(e, busy,
                                    onSplit = { act(e.item.id, "已拆成两笔",
                                        "这条已经处理过，或只剩一路证据，无法再拆"
                                    ) { repo.splitAutoMerge(e.item.id) != null } },
                                    onAck = { act(e.item.id, "已确认合并无误") { repo.ackAutoMerge(e.item.id) } },
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(UiSpace.s8))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = UiSize.touchTarget)) {
                        Text("关闭", fontSize = UiType.supporting)
                    }
                }
            }
        }
    }
}

@Composable
private fun SuspectCard(e: Repo.ReviewEntry, busy: Boolean, onMerge: () -> Unit, onKeep: () -> Unit) {
    ReviewCardFrame(e.item.reason) {
        e.primary?.let { TxSummary("较早", it, e.primaryEvidence) }
        Spacer(Modifier.height(UiSpace.s8))
        e.other?.let { TxSummary("较新", it, e.otherEvidence) }
        Spacer(Modifier.height(UiSpace.s12))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
            OutlinedButton(onClick = onKeep, enabled = !busy,
                modifier = Modifier.weight(1f).heightIn(min = UiSize.touchTarget)) {
                Text("是两笔，都保留", fontSize = UiType.supporting)
            }
            Button(onClick = onMerge, enabled = !busy,
                modifier = Modifier.weight(1f).heightIn(min = UiSize.touchTarget),
                colors = ButtonDefaults.buttonColors(containerColor = AppColor.accentDeep)) {
                Text(if (busy) "处理中…" else "同一笔，合并", fontSize = UiType.supporting)
            }
        }
    }
}

@Composable
private fun AutoMergeCard(e: Repo.ReviewEntry, busy: Boolean, onSplit: () -> Unit, onAck: () -> Unit) {
    ReviewCardFrame(e.item.reason) {
        e.primary?.let { TxSummary("合并后", it, e.primaryEvidence) }
        e.mergedEvidence?.let { ev ->
            Spacer(Modifier.height(UiSpace.s8))
            Text("并进来的那次采集：${CaptureChannel.labelOf(ev.channel)} · ${timeText(ev.observedAt)} · " +
                (ev.merchant.ifBlank { "无商户" }), fontSize = UiType.supporting, color = AppColor.inkSoft)
        }
        Spacer(Modifier.height(UiSpace.s12))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
            OutlinedButton(onClick = onSplit, enabled = !busy,
                modifier = Modifier.weight(1f).heightIn(min = UiSize.touchTarget),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = AppColor.expense)) {
                Text(if (busy) "处理中…" else "是两笔，拆开", fontSize = UiType.supporting)
            }
            Button(onClick = onAck, enabled = !busy,
                modifier = Modifier.weight(1f).heightIn(min = UiSize.touchTarget),
                colors = ButtonDefaults.buttonColors(containerColor = AppColor.accentDeep)) {
                Text("合并没问题", fontSize = UiType.supporting)
            }
        }
    }
}

@Composable
private fun ReviewCardFrame(reason: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        shape = RoundedCornerShape(UiRadius.row), color = AppColor.surface,
        border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.8f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(UiSpace.s12)) {
            Text(reason, fontSize = UiType.supporting, color = AppColor.ink, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(UiSpace.s8))
            content()
        }
    }
}

@Composable
private fun TxSummary(label: String, tx: Transaction, evidence: List<CaptureEvidence>) {
    Surface(shape = RoundedCornerShape(UiRadius.tight), color = AppColor.paper, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(UiSpace.s8)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("$label #${tx.id}", fontSize = UiType.supporting, color = AppColor.inkSoft)
                Spacer(Modifier.weight(1f))
                Text(
                    (if (tx.type == TxType.EXPENSE) "−" else "+") + tx.yuanText,
                    fontSize = UiType.body, fontWeight = FontWeight.SemiBold, style = UiTextStyle.tabularNumbers,
                    color = if (tx.type == TxType.EXPENSE) AppColor.expense else AppColor.income,
                )
            }
            Text("${tx.merchant.ifBlank { "无商户" }} · ${tx.category} · ${timeText(tx.occurredAt)} · ${tx.sourceApp.ifBlank { "手动" }}",
                fontSize = UiType.supporting, color = AppColor.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (evidence.isNotEmpty()) {
                Text("来源：" + evidence.joinToString("、") { CaptureChannel.labelOf(it.channel) },
                    fontSize = UiType.supporting, color = AppColor.inkSoft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * 账目详情里的「采集证据」：这笔是哪几次采集合成的、每次是怎么处理的。
 * 手动记的账没有证据，不显示。
 */
@Composable
fun EvidenceSection(evidence: List<CaptureEvidence>, autoMergeReviews: List<ReviewItem>, onSplit: (Long) -> Unit) {
    if (evidence.isEmpty()) return
    Surface(shape = RoundedCornerShape(UiRadius.tight), color = AppColor.paper, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(UiSpace.s12)) {
            Text("采集证据（${evidence.size} 次）", fontSize = UiType.supporting, color = AppColor.inkSoft,
                fontWeight = FontWeight.SemiBold)
            evidence.forEach { ev ->
                Spacer(Modifier.height(UiSpace.s8))
                Text("${CaptureChannel.labelOf(ev.channel)} · ${timeText(ev.observedAt)} · ${decisionText(ev.decision)}",
                    fontSize = UiType.supporting, color = AppColor.ink, fontWeight = FontWeight.Medium)
                Text(ev.reason, fontSize = UiType.supporting, color = AppColor.inkSoft)
                if (ev.rawText.isNotBlank()) {
                    Text(ev.rawText, fontSize = UiType.supporting, color = AppColor.ink, maxLines = 4,
                        overflow = TextOverflow.Ellipsis)
                }
                autoMergeReviews.firstOrNull { it.evidenceId == ev.id }?.let { review ->
                    TextButton(onClick = { onSplit(review.id) }, modifier = Modifier.heightIn(min = UiSize.touchTarget)) {
                        Text("这次采集是另一笔？拆开", fontSize = UiType.supporting, color = AppColor.expense)
                    }
                }
            }
        }
    }
}

private fun decisionText(decision: String) = when (decision) {
    CaptureEvidence.INSERTED -> "新记一笔"
    CaptureEvidence.MERGED -> "并入这笔"
    CaptureEvidence.SPLIT -> "拆出来的"
    else -> decision
}

private val TIME_FMT = SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)
internal fun timeText(at: Long): String = synchronized(TIME_FMT) { TIME_FMT.format(Date(at)) }
