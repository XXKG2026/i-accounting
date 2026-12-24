package com.qinkun.accountbook.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import com.qinkun.accountbook.data.StatsCalc
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import com.qinkun.accountbook.MainViewModel
import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TxType

@Composable
fun DetailScreen(
    vm: MainViewModel,
    modifier: Modifier = Modifier,
    onAddClick: () -> Unit = {},
) {
    val ps by vm.periodState.collectAsState()
    val title by vm.rangeTitle.collectAsState()
    val tx by vm.transactions.collectAsState()
    val transactionsLoading by vm.transactionsLoading.collectAsState()
    val transactionsError by vm.transactionsError.collectAsState()
    var selectedTx by remember { mutableStateOf<Transaction?>(null) }

    // v4.0：搜索 + 收支 / 来源筛选
    var query by remember { mutableStateOf("") }
    var typeFilter by remember { mutableStateOf<TxType?>(null) }
    var sourceFilter by remember { mutableStateOf<String?>(null) }
    val sources = remember(tx) {
        tx.groupingBy { it.sourceApp.ifBlank { "手动" } }.eachCount()
            .entries.sortedByDescending { it.value }.map { it.key }
    }
    // 翻到别的周期后，原来选的来源可能已经不存在了
    LaunchedEffect(sources) {
        if (sourceFilter != null && sourceFilter !in sources) sourceFilter = null
    }
    val shown = remember(tx, query, typeFilter, sourceFilter) {
        StatsCalc.filter(tx, query, typeFilter, sourceFilter)
    }
    val filtering = query.isNotBlank() || typeFilter != null || sourceFilter != null

    val grouped = remember(shown) { groupTransactionDays(shown) }

    Column(modifier.fillMaxSize().background(AppColor.paper)) {
        PeriodNavigator(
            state = ps,
            title = title,
            onPeriod = vm::setPeriod,
            onShift = vm::shift,
            onToday = vm::backToToday,
        )

        Spacer(Modifier.height(UiSpace.s8))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
            singleLine = true,
            label = { Text("搜索流水", fontSize = UiType.supporting) },
            placeholder = { Text("搜索商户 / 备注 / 分类 / 金额", fontSize = UiType.supporting) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = AppColor.inkSoft) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }, modifier = Modifier.size(UiSize.touchTarget)) {
                        Icon(Icons.Filled.Close, "清空", tint = AppColor.inkSoft)
                    }
                }
            },
            shape = androidx.compose.foundation.shape.RoundedCornerShape(UiRadius.control),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(horizontal = UiSpace.s16, vertical = UiSpace.s4),
            horizontalArrangement = Arrangement.spacedBy(UiSpace.s8),
        ) {
            AppFilterChip(typeFilter == null, { typeFilter = null }, { Text("全部", fontSize = UiType.supporting) })
            AppFilterChip(typeFilter == TxType.EXPENSE, {
                typeFilter = if (typeFilter == TxType.EXPENSE) null else TxType.EXPENSE
            }, { Text("支出", fontSize = UiType.supporting) })
            AppFilterChip(typeFilter == TxType.INCOME, {
                typeFilter = if (typeFilter == TxType.INCOME) null else TxType.INCOME
            }, { Text("收入", fontSize = UiType.supporting) })
            sources.forEach { s ->
                AppFilterChip(sourceFilter == s, {
                    sourceFilter = if (sourceFilter == s) null else s
                }, { Text(s, fontSize = UiType.supporting) })
            }
        }
        if (filtering && !transactionsLoading && transactionsError == null) {
            val e = shown.filter { it.type == TxType.EXPENSE }.sumOf { it.amountCents }
            val i = shown.filter { it.type == TxType.INCOME }.sumOf { it.amountCents }
            Text(
                "筛选出 ${shown.size} 笔 · 支 ${String.format("%.2f", e / 100.0)} · 收 ${String.format("%.2f", i / 100.0)}",
                fontSize = UiType.supporting, color = AppColor.inkSoft,
                style = UiTextStyle.tabularNumbers,
                modifier = Modifier.padding(horizontal = UiSpace.s24, vertical = UiSpace.s4),
            )
        }

        if (transactionsLoading) {
            TransactionLoadingState(Modifier.weight(1f))
            return@Column
        }

        if (transactionsError != null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                TransactionErrorState(transactionsError.orEmpty(), vm::retryTransactions)
            }
            return@Column
        }

        if (grouped.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                TransactionEmptyState(
                    title = if (filtering) "没有符合条件的记录" else "这段时间还没有记录",
                    detail = if (filtering) "试试清除筛选，或换个关键词" else "每笔收支都会按日期整理在这里",
                    actionLabel = if (filtering) "清除筛选" else "记一笔",
                    onAction = {
                        if (filtering) {
                            query = ""
                            typeFilter = null
                            sourceFilter = null
                        } else onAddClick()
                    },
                )
            }
            return@Column
        }

        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = UiSpace.s16),
            contentPadding = PaddingValues(bottom = UiSpace.s24)
        ) {
            grouped.forEach { group ->
                val day = group.dayStart
                val list = group.transactions
                item(key = "h$day") {
                    TransactionGroupHeader(
                        title = transactionDayLabel(day),
                        netCents = group.netCents,
                        detail = "${list.size} 笔",
                    )
                }
                items(list, key = { it.id }) { t ->
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                        Canvas(Modifier.width(UiSize.timelineRailWidth).fillMaxHeight()) {
                            val x = size.width / 2f
                            drawLine(
                                color = AppColor.accent.copy(alpha = 0.42f),
                                start = Offset(x, 0f),
                                end = Offset(x, size.height),
                                strokeWidth = UiSize.timelineStroke.toPx(),
                            )
                            drawCircle(
                                color = CategoryStyle.colorFor(t.category),
                                radius = UiSize.timelineNodeRadius.toPx(),
                                center = Offset(x, size.height / 2f),
                            )
                        }
                        TxRow(t, onClick = { selectedTx = t },
                            onSwipeDelete = { vm.delete(t) }, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }

    selectedTx?.let { t ->
        TxDetailDialog(
            tx = t,
            onDismiss = { selectedTx = null },
            onSave = { vm.updateTx(it) },
            onDelete = { vm.delete(t) },
            loadEvidence = vm::evidenceAndReviews,
            onSplit = { vm.splitAutoMerge(it) },
        )
    }
}
