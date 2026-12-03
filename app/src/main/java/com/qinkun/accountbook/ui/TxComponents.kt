package com.qinkun.accountbook.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
        modifier = modifier.heightIn(min = UiSize.touchTarget),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = AppColor.accentSoft,
            selectedLabelColor = AppColor.accentDeep,
            containerColor = AppColor.surface,
            labelColor = AppColor.inkSoft,
        ),
        border = BorderStroke(1.dp, if (selected) AppColor.accent else AppColor.line),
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
        modifier = modifier.heightIn(min = UiSize.touchTarget),
        colors = AssistChipDefaults.assistChipColors(
            containerColor = AppColor.surface,
            labelColor = AppColor.inkSoft,
        ),
        border = BorderStroke(1.dp, AppColor.line),
    )
}

/** 查询首次返回前的轻量占位，不用空列表冒充“没有记录”。 */
@Composable
fun TransactionLoadingState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
        verticalArrangement = Arrangement.spacedBy(UiSpace.s8),
    ) {
        Text("正在加载记录…", fontSize = UiType.supporting, color = AppColor.inkSoft)
        repeat(3) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = AppColor.surface,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(UiSpace.s16),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(36.dp).background(AppColor.line.copy(alpha = 0.55f), CircleShape)
                    )
                    Spacer(Modifier.width(UiSpace.s12))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                        Box(Modifier.fillMaxWidth(0.5f).height(UiSpace.s12).background(AppColor.line.copy(alpha = 0.55f), RoundedCornerShape(6.dp)))
                        Box(Modifier.fillMaxWidth(0.72f).height(UiSpace.s8).background(AppColor.line.copy(alpha = 0.45f), RoundedCornerShape(6.dp)))
                    }
                    Spacer(Modifier.width(UiSpace.s12))
                    Box(Modifier.width(64.dp).height(UiSpace.s12).background(AppColor.line.copy(alpha = 0.55f), RoundedCornerShape(6.dp)))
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TxRow(
    t: Transaction,
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
) {
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.CHINA) }
    val context = LocalContext.current
    val clipboardText = buildString {
        append(if (t.type == TxType.EXPENSE) "-" else "+")
        append(t.yuanText)
        if (t.note.isNotBlank()) append("\n").append(t.note)
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = AppColor.surface,
        modifier = Modifier.fillMaxWidth().combinedClickable(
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
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s12),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // v4.0：分类图标，扫一眼就知道是吃饭还是打车
            Box(
                Modifier
                    .size(36.dp)
                    .background(
                        if (t.type == TxType.EXPENSE) AppColor.accentSoft else AppColor.income.copy(alpha = 0.12f),
                        CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                // 手动记账的那几笔用笔图标区分开：自动采集的看 emoji，手写的看笔
                if (t.sourceApp == "手动") {
                    ManualPenIcon(
                        size = 22.dp,
                        tint = if (t.type == TxType.EXPENSE) AppColor.accentDeep else AppColor.income,
                    )
                } else {
                    Text(CategoryStyle.emoji(t.category), fontSize = UiType.body)
                }
            }
            Spacer(Modifier.width(UiSpace.s12))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        t.merchant.ifBlank { t.category },
                        fontSize = UiType.body, color = AppColor.ink,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (t.sourceApp.isNotBlank()) {
                        Spacer(Modifier.width(UiSpace.s8))
                        Text(
                            t.sourceApp,
                            fontSize = UiType.supporting, color = AppColor.inkSoft,
                            modifier = Modifier
                                .background(AppColor.paper, RoundedCornerShape(4.dp))
                                .padding(horizontal = UiSpace.s4, vertical = 1.dp)
                        )
                    }
                }
                Spacer(Modifier.height(UiSpace.s4))
                Text(
                    "${t.category} · ${fmt.format(Date(t.occurredAt))}" +
                        if (t.note.isNotBlank()) " · ${t.note}" else "",
                    fontSize = UiType.supporting,
                    color = AppColor.inkSoft,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            Text(
                (if (t.type == TxType.EXPENSE) "-" else "+") + t.yuanText,
                modifier = Modifier.widthIn(min = 76.dp),
                fontSize = UiType.body,
                fontWeight = FontWeight.SemiBold,
                color = if (t.type == TxType.EXPENSE) AppColor.expense else AppColor.income,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                style = UiTextStyle.tabularNumbers,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * 详情 + 编辑 + 删除。
 * 上半部分显示原始通知，用来核对 AI 有没有认错。
 */
@Composable
fun TxDetailDialog(
    tx: Transaction,
    onDismiss: () -> Unit,
    onSave: (Transaction) -> Unit,
    onDelete: () -> Unit,
) {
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
            Column {
                // 原始通知（核对用）
                if (tx.rawText.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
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
                Column(verticalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                    cats.chunked(4).forEach { row ->
                        Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                            row.forEach { c ->
                                AppFilterChip(category == c, { category = c }, { Text(c, fontSize = UiType.supporting) })
                            }
                        }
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
                        border = androidx.compose.foundation.BorderStroke(1.dp, AppColor.expense.copy(alpha = 0.5f))
                    ) {
                        Text("删除这笔记录", fontSize = UiType.body)
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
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

