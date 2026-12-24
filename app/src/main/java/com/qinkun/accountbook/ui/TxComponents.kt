package com.qinkun.accountbook.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TxType
import com.qinkun.accountbook.util.parseYuanInput
import java.text.SimpleDateFormat
import java.util.*

@Composable
fun AppFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
        modifier = modifier.sizeIn(minWidth = UiSize.touchTarget, minHeight = UiSize.touchTarget),
        shape = RoundedCornerShape(UiRadius.control),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = AppColor.accentSoft,
            selectedLabelColor = AppColor.accentDeep,
            containerColor = AppColor.surface,
            labelColor = AppColor.inkSoft,
        ),
        border = BorderStroke(UiSize.cardOutline, if (selected) AppColor.accent else AppColor.line),
    )
}

@Composable
fun AppAssistChip(
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    AssistChip(
        onClick = onClick,
        label = label,
        modifier = modifier.sizeIn(minWidth = UiSize.touchTarget, minHeight = UiSize.touchTarget),
        colors = AssistChipDefaults.assistChipColors(
            containerColor = AppColor.surface,
            labelColor = AppColor.inkSoft,
        ),
        border = BorderStroke(UiSize.cardOutline, AppColor.line),
    )
}

/** 查询首次返回前的轻量骨架屏，不用空列表冒充“没有记录”。 */
@Composable
fun TransactionLoadingState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
        verticalArrangement = Arrangement.spacedBy(UiSpace.s8),
    ) {
        Text("正在整理流水", fontSize = UiType.supporting, color = AppColor.inkSoft)
        repeat(3) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(UiRadius.row),
                color = AppColor.surface,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(UiSpace.s16),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(UiSize.skeletonAvatar).background(AppColor.accentSoft, CircleShape))
                    Spacer(Modifier.width(UiSpace.s12))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                        Box(Modifier.fillMaxWidth(0.52f).height(UiSpace.s12).background(AppColor.line, RoundedCornerShape(UiSpace.s4)))
                        Box(Modifier.fillMaxWidth(0.72f).height(UiSpace.s8).background(AppColor.line.copy(alpha = 0.72f), RoundedCornerShape(UiSpace.s4)))
                    }
                    Spacer(Modifier.width(UiSpace.s12))
                    Box(Modifier.width(UiSize.skeletonAmountWidth).height(UiSpace.s12).background(AppColor.line, RoundedCornerShape(UiSpace.s4)))
                }
            }
        }
    }
}

@Composable
fun TransactionErrorState(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s12),
        shape = RoundedCornerShape(UiRadius.card),
        color = AppColor.expense.copy(alpha = 0.07f),
        border = BorderStroke(UiSize.cardOutline, AppColor.expense.copy(alpha = 0.28f)),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s12),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("记录暂时没加载出来", fontSize = UiType.body, fontWeight = FontWeight.SemiBold, color = AppColor.ink)
                Spacer(Modifier.height(UiSpace.s4))
                Text(message, fontSize = UiType.supporting, color = AppColor.inkSoft)
            }
            Spacer(Modifier.width(UiSpace.s8))
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = UiSize.touchTarget)) {
                Text("重试", color = AppColor.expense, fontSize = UiType.supporting)
            }
        }
    }
}

@Composable
fun TransactionGroupHeader(
    title: String,
    netCents: Long,
    detail: String? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = UiSpace.s8, vertical = UiSpace.s12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = UiType.body, fontWeight = FontWeight.SemiBold, color = AppColor.ink)
        detail?.let {
            Spacer(Modifier.width(UiSpace.s8))
            Text(it, fontSize = UiType.supporting, color = AppColor.inkSoft)
        }
        Spacer(Modifier.weight(1f))
        Text(
            "净额 " + (if (netCents > 0) "+" else "") + BalanceStyle.text(netCents),
            fontSize = UiType.supporting,
            fontWeight = FontWeight.Medium,
            color = when {
                netCents < 0 -> AppColor.expense
                netCents > 0 -> AppColor.income
                else -> AppColor.inkSoft
            },
            style = UiTextStyle.tabularNumbers,
        )
    }
}

@Composable
fun TransactionEmptyState(
    title: String,
    detail: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s16),
        shape = RoundedCornerShape(UiRadius.card),
        color = AppColor.surface,
        border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.8f)),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s24, vertical = UiSpace.s24),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Canvas(Modifier.size(UiSize.emptyIllustration)) {
                val center = Offset(size.width / 2f, size.height / 2f)
                drawCircle(AppColor.accentSoft, radius = size.minDimension * 0.48f, center = center)
                drawRoundRect(
                    color = AppColor.accentDeep.copy(alpha = 0.55f),
                    topLeft = Offset(size.width * 0.28f, size.height * 0.34f),
                    size = Size(size.width * 0.44f, size.height * 0.32f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.width * 0.05f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = size.width * 0.035f),
                )
                drawCircle(AppColor.accentDeep, radius = size.width * 0.035f, center = Offset(size.width * 0.62f, size.height * 0.5f))
            }
            Spacer(Modifier.height(UiSpace.s12))
            Text(title, fontSize = UiType.body, fontWeight = FontWeight.SemiBold, color = AppColor.ink)
            Spacer(Modifier.height(UiSpace.s4))
            Text(detail, fontSize = UiType.supporting, color = AppColor.inkSoft)
            if (actionLabel != null && onAction != null) {
                Spacer(Modifier.height(UiSpace.s12))
                Button(onClick = onAction, modifier = Modifier.heightIn(min = UiSize.touchTarget)) {
                    Text(actionLabel, fontSize = UiType.supporting)
                }
            }
        }
    }
}

/**
 * 支出分类。
 *
 * 必须和 CategoryRules 能产出的分类一一对应 —— 少一个，自动记账抓到那一类后，
 * 点开编辑就会因为它不在可选列表里而被静默改成「餐饮」（B 那一版就这样坑过）。
 * 新增「经营」：差旅、进货、办公采购这类生意开支，不该混进个人消费统计里。
 */
val EXPENSE_CATEGORIES = listOf(
    "餐饮", "购物", "交通", "跑腿快递", "日用", "娱乐",
    "医疗", "住房", "通讯", "数码", "教育", "人情", "宠物",
    "经营", "转账", "其他"
)

/** 收入分类 */
val INCOME_CATEGORIES = listOf(
    "经营", "转账", "工资", "红包", "退款", "理财", "报销", "其他"
)

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun TxRow(
    t: Transaction,
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
    modifier: Modifier = Modifier,
    /** 非空时开启「向右滑动删除」；向左滑不删。 */
    onSwipeDelete: (() -> Unit)? = null,
) {
    if (onSwipeDelete == null) {
        TxRowBody(t, onClick, onLongClick, modifier)
        return
    }
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.StartToEnd) {
                onSwipeDelete()
                true
            } else false
        },
    )
    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier.fillMaxWidth(),
        enableDismissFromEndToStart = false,
        backgroundContent = {
            Box(
                Modifier.fillMaxSize()
                    .background(AppColor.expense, RoundedCornerShape(UiRadius.row))
                    .padding(horizontal = UiSpace.s24),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text("删除", color = AppColor.surface, fontWeight = FontWeight.Bold)
            }
        },
    ) {
        TxRowBody(
            t, onClick, onLongClick,
            Modifier.background(AppColor.paper),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TxRowBody(
    t: Transaction,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fmt = remember { SimpleDateFormat("HH:mm", Locale.CHINA) }
    val context = LocalContext.current
    val clipboardText = buildString {
        append(if (t.type == TxType.EXPENSE) "-" else "+")
        append(t.yuanText)
        if (t.note.isNotBlank()) append("\n").append(t.note)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = UiSize.touchTarget)
            .combinedClickable(
                onClick = onClick,
                onLongClickLabel = "复制金额和备注",
                onLongClick = {
                    context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                        ClipData.newPlainText("记账金额和备注", clipboardText)
                    )
                    Toast.makeText(context, "已复制金额和备注", Toast.LENGTH_SHORT).show()
                    onLongClick()
                },
            )
            .padding(horizontal = UiSpace.s8, vertical = UiSpace.s12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(UiSize.sourceMarkWidth)
                .height(UiSize.sourceMarkHeight)
                .background(
                    SourceStyle.colorFor(t.sourceApp),
                    RoundedCornerShape(UiSpace.s4),
                )
        )
        Spacer(Modifier.width(UiSpace.s12))
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth()) {
                Text(
                    t.merchant.ifBlank { t.category },
                    modifier = Modifier.weight(1f).alignByBaseline(),
                    fontSize = UiType.body,
                    color = AppColor.ink,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(UiSpace.s12))
                Text(
                    (if (t.type == TxType.EXPENSE) "−" else "+") + t.yuanText,
                    modifier = Modifier.alignByBaseline(),
                    fontSize = UiType.transactionAmount,
                    fontWeight = FontWeight.Bold,
                    color = if (t.type == TxType.EXPENSE) AppColor.expense else AppColor.income,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    style = UiTextStyle.tabularNumbers,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Spacer(Modifier.height(UiSpace.s4))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(UiSize.categoryDot).background(CategoryStyle.colorFor(t.category), CircleShape))
                Spacer(Modifier.width(UiSpace.s8))
                Text(
                    buildString {
                        append(t.category).append(" · ").append(fmt.format(Date(t.occurredAt)))
                        append(" · ").append(t.sourceApp.ifBlank { "手动" })
                        if (t.note.isNotBlank()) append(" · ").append(t.note)
                    },
                    fontSize = UiType.supporting,
                    color = AppColor.inkSoft,
                    style = UiTextStyle.tabularNumbers,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 详情 + 编辑 + 删除。
 * 上半部分显示原始通知，用来核对 AI 有没有认错。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TxDetailDialog(
    tx: Transaction,
    onDismiss: () -> Unit,
    onSave: (Transaction) -> Unit,
    onDelete: () -> Unit,
    /** v4.6：这笔账的采集证据和未处理的自动合并；手动记账为空 */
    loadEvidence: (suspend (Long) -> Pair<List<com.qinkun.accountbook.data.CaptureEvidence>, List<com.qinkun.accountbook.data.ReviewItem>>)? = null,
    onSplit: (Long) -> Unit = {},
) {
    var evidence by remember(tx.id) { mutableStateOf(emptyList<com.qinkun.accountbook.data.CaptureEvidence>()) }
    var mergeReviews by remember(tx.id) { mutableStateOf(emptyList<com.qinkun.accountbook.data.ReviewItem>()) }
    LaunchedEffect(tx.id) {
        loadEvidence?.let { load ->
            runCatching { load(tx.id) }.onSuccess { (ev, rv) ->
                evidence = ev
                mergeReviews = rv.filter { it.kind == com.qinkun.accountbook.data.ReviewItem.AUTO_MERGED }
            }
        }
    }
    var amount by remember(tx.id) { mutableStateOf(tx.yuanText) }
    var isExpense by remember(tx.id) { mutableStateOf(tx.type == TxType.EXPENSE) }
    var category by remember(tx.id) { mutableStateOf(tx.category) }
    var merchant by remember(tx.id) { mutableStateOf(tx.merchant) }
    var note by remember(tx.id) { mutableStateOf(tx.note) }
    var confirmDelete by remember(tx.id) { mutableStateOf(false) }

    var cats = if (isExpense) EXPENSE_CATEGORIES else INCOME_CATEGORIES
    // 原分类可能不在当前列表里（老数据 / 外部导入）。
        // 以前这里直接改成第一项「餐饮」，等于用户只改个金额就把分类弄丢了。
        // 现在保留原值，并把它塞进列表，让用户看得见、能改。
        if (category !in cats && category.isNotBlank()) {
            cats = cats + category
        }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("这笔账", fontSize = UiType.heading, fontWeight = FontWeight.SemiBold)
                Text(
                    if (tx.sourceApp.isNotBlank()) tx.sourceApp else "手动",
                    fontSize = UiType.supporting, color = AppColor.inkSoft
                )
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // v4.6：有采集证据时逐条显示（来源、处理原因、原文），可拆开误合并
                if (evidence.isNotEmpty()) {
                    EvidenceSection(evidence, mergeReviews) { reviewId -> onSplit(reviewId); onDismiss() }
                    Spacer(Modifier.height(UiSpace.s12))
                }
                // 原始通知（核对用；v4.6 之前的老账目没有证据，靠它）
                if (evidence.isEmpty() && tx.rawText.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(UiRadius.tight),
                        color = AppColor.paper,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(UiSpace.s12)) {
                            Text("原始通知", fontSize = UiType.supporting, color = AppColor.inkSoft)
                            Spacer(Modifier.height(UiSpace.s4))
                            Text(tx.rawText, fontSize = UiType.supporting, color = AppColor.ink)
                        }
                    }
                    Spacer(Modifier.height(UiSpace.s12))
                }

                Row {
                    // v4.0：切换收支方向时，原分类不属于新方向就回落到「其他」。
                    // 以前切成收入后分类仍是「餐饮」，保存后收入统计里冒出一个餐饮。
                    AppFilterChip(isExpense, {
                        if (!isExpense) {
                            isExpense = true
                            if (category !in EXPENSE_CATEGORIES) category = "其他"
                        }
                    }, { Text("支出") })
                    Spacer(Modifier.width(UiSpace.s8))
                    AppFilterChip(!isExpense, {
                        if (isExpense) {
                            isExpense = false
                            if (category !in INCOME_CATEGORIES) category = "其他"
                        }
                    }, { Text("收入") })
                }
                Spacer(Modifier.height(UiSpace.s8))

                OutlinedTextField(
                    value = amount, onValueChange = { amount = it },
                    label = { Text("金额（元）") },
                    textStyle = UiTextStyle.tabularNumbers,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(), singleLine = true
                )
                Spacer(Modifier.height(UiSpace.s8))
                OutlinedTextField(
                    value = merchant, onValueChange = { merchant = it },
                    label = { Text("商户") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true
                )
                Spacer(Modifier.height(UiSpace.s12))

                Text("分类", fontSize = UiType.supporting, color = AppColor.inkSoft)
                Spacer(Modifier.height(UiSpace.s8))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(UiSpace.s8),
                    verticalArrangement = Arrangement.spacedBy(UiSpace.s8),
                ) {
                    cats.forEach { c ->
                        AppFilterChip(category == c, { category = c }, { Text(c, fontSize = UiType.supporting) })
                    }
                }

                Spacer(Modifier.height(UiSpace.s8))
                OutlinedTextField(
                    value = note, onValueChange = { note = it },
                    label = { Text("备注") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true
                )

                Spacer(Modifier.height(UiSpace.s12))

                // 删除：整行大按钮，点一次弹确认
                if (!confirmDelete) {
                    OutlinedButton(
                        onClick = { confirmDelete = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = UiSize.touchTarget),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = AppColor.expense),
                        border = androidx.compose.foundation.BorderStroke(UiSize.cardOutline, AppColor.expense.copy(alpha = 0.5f))
                    ) {
                        Text("删除这笔记录", fontSize = UiType.body)
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(UiRadius.row),
                        color = AppColor.expense.copy(alpha = 0.1f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(UiSpace.s12)) {
                            Text("删了就找不回来了，确定？", fontSize = UiType.supporting, color = AppColor.expense)
                            Spacer(Modifier.height(UiSpace.s8))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                                OutlinedButton(
                                    onClick = { confirmDelete = false },
                                    modifier = Modifier.weight(1f).heightIn(min = UiSize.touchTarget),
                                ) { Text("不了", fontSize = UiType.supporting) }
                                Button(
                                    onClick = { onDelete(); onDismiss() },
                                    modifier = Modifier.weight(1f).heightIn(min = UiSize.touchTarget),
                                    colors = ButtonDefaults.buttonColors(containerColor = AppColor.expense)
                                ) { Text("确认删除", fontSize = UiType.supporting) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (confirmDelete) return@AlertDialog
            TextButton(
                modifier = Modifier.heightIn(min = UiSize.touchTarget),
                onClick = {
                    // 允许「1,299.00」「¥35」这种从别处粘过来的写法
                    val d = parseYuanInput(amount)
                    if (d != null && d > 0) {
                        onSave(
                            tx.copy(
                                amountCents = Math.round(d * 100),
                                type = if (isExpense) TxType.EXPENSE else TxType.INCOME,
                                category = category,
                                merchant = merchant,
                                note = note,
                            )
                        )
                        onDismiss()
                    }
                },
            ) { Text("保存", fontWeight = FontWeight.SemiBold) }
        },
        dismissButton = {
            TextButton(
                modifier = Modifier.heightIn(min = UiSize.touchTarget),
                onClick = onDismiss,
            ) { Text("关闭") }
        }
    )
}
