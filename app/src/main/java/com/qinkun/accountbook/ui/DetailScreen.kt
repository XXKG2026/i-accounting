package com.qinkun.accountbook.ui

import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qinkun.accountbook.MainViewModel
import com.qinkun.accountbook.data.Period
import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TxType
import java.text.SimpleDateFormat
import java.util.*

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
    var selectedTx by remember { mutableStateOf<Transaction?>(null) }
    val dayFmt = remember { SimpleDateFormat("M 月 d 日 EEEE", Locale.CHINA) }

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

    val grouped = shown.groupBy {
        val c = Calendar.getInstance().apply { timeInMillis = it.occurredAt }
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        c.timeInMillis
    }.toSortedMap(compareByDescending { it })

    Column(modifier.fillMaxSize().background(AppColor.paper)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
            horizontalArrangement = Arrangement.spacedBy(UiSpace.s8)
        ) {
            Period.entries.forEach { p ->
                AppFilterChip(ps.period == p, { vm.setPeriod(p) }, { Text(p.label, fontSize = UiType.supporting) })
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s8),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = { vm.shift(-1) }, modifier = Modifier.size(UiSize.touchTarget)) {
                Icon(androidx.compose.material.icons.Icons.Filled.ChevronLeft, "上一期", tint = AppColor.inkSoft)
            }
            Text("$title · 明细", fontSize = UiType.body, fontWeight = FontWeight.SemiBold, color = AppColor.ink, style = UiTextStyle.tabularNumbers)
            IconButton(onClick = { vm.shift(1) }, modifier = Modifier.size(UiSize.touchTarget)) {
                Icon(androidx.compose.material.icons.Icons.Filled.ChevronRight, "下一期", tint = AppColor.inkSoft)
            }
        }

        Spacer(Modifier.height(UiSpace.s8))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
            singleLine = true,
            placeholder = { Text("搜索商户 / 备注 / 分类 / 金额", fontSize = UiType.supporting) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = AppColor.inkSoft) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }, modifier = Modifier.size(UiSize.touchTarget)) {
                        Icon(Icons.Filled.Close, "清空", tint = AppColor.inkSoft)
                    }
                }
            },
            shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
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
        if (filtering && !transactionsLoading) {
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

        if (grouped.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (filtering) "没有符合条件的记录" else "这段时间还没有记录",
                        color = AppColor.inkSoft,
                        fontSize = UiType.body,
                    )
                    Spacer(Modifier.height(UiSpace.s12))
                    Button(
                        onClick = {
                            if (filtering) {
                                query = ""
                                typeFilter = null
                                sourceFilter = null
                            } else onAddClick()
                        },
                        modifier = Modifier.heightIn(min = UiSize.touchTarget),
                    ) {
                        Text(if (filtering) "清除筛选" else "记一笔", fontSize = UiType.supporting)
                    }
                }
            }
            return@Column
        }

        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = UiSpace.s16),
            contentPadding = PaddingValues(bottom = UiSpace.s24)
        ) {
            grouped.forEach { (day, list) ->
                item(key = "h$day") {
                    Row(
                        Modifier.fillMaxWidth().padding(top = UiSpace.s12, bottom = UiSpace.s8),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(dayFmt.format(Date(day)), fontSize = UiType.supporting, color = AppColor.inkSoft, style = UiTextStyle.tabularNumbers)
                        val e = list.filter { it.type == TxType.EXPENSE }.sumOf { it.amountCents }
                        val i = list.filter { it.type == TxType.INCOME }.sumOf { it.amountCents }
                        Text(
                            buildString {
                                if (e > 0) append("支 ").append(String.format("%.2f", e / 100.0))
                                if (e > 0 && i > 0) append("  ")
                                if (i > 0) append("收 ").append(String.format("%.2f", i / 100.0))
                            },
                            fontSize = UiType.supporting, color = AppColor.inkSoft, style = UiTextStyle.tabularNumbers
                        )
                    }
                }
                items(list, key = { it.id }) { t ->
                    Box(Modifier.padding(bottom = UiSpace.s8)) {
                        TxRow(t, onClick = { selectedTx = t })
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
        )
    }
}
