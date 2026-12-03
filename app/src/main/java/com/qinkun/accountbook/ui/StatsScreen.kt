package com.qinkun.accountbook.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.qinkun.accountbook.MainViewModel
import com.qinkun.accountbook.data.GroupSum
import com.qinkun.accountbook.data.Period
import com.qinkun.accountbook.data.Repo
import com.qinkun.accountbook.data.StatsCalc
import com.qinkun.accountbook.data.TrendPoint
import com.qinkun.accountbook.data.TxType

/** 统计维度：分类 / 来源 App / 商户 */
private enum class StatsDim(val label: String) {
    CATEGORY("分类"), SOURCE("来源 App"), MERCHANT("商户 Top10")
}

private fun fmtYuan(cents: Long): String = String.format("%.2f", cents / 100.0)

/**
 * 统计页（v4.0 重做）。
 *
 * 结构自上而下：合并周期导航 → 筛选 → 环图 → 兼作图例的紧凑排行 → 趋势 → 补充概览。
 * 整页一个 LazyColumn，先呈现主要图表，图例和排行合并以减少重复信息。
 */
@Composable
fun StatsScreen(
    vm: MainViewModel,
    modifier: Modifier = Modifier,
    onAddClick: () -> Unit = {},
) {
    val ps by vm.periodState.collectAsState()
    val title by vm.rangeTitle.collectAsState()
    val tx by vm.transactions.collectAsState()
    val transactionsLoading by vm.transactionsLoading.collectAsState()
    val transactionsError by vm.transactionsError.collectAsState()
    val summaryLoading by vm.summaryLoading.collectAsState()
    val summaryError by vm.summaryError.collectAsState()
    val totalExpense by vm.expense.collectAsState()
    val totalIncome by vm.income.collectAsState()
    val balance = totalIncome - totalExpense

    var showExpense by remember { mutableStateOf(true) }
    var dim by remember { mutableStateOf(StatsDim.CATEGORY) }
    val type = if (showExpense) TxType.EXPENSE else TxType.INCOME
    val label = if (showExpense) "支出" else "收入"
    val typeColor = if (showExpense) AppColor.expense else AppColor.income

    val groups: List<GroupSum> = remember(tx, type, dim) {
        when (dim) {
            StatsDim.CATEGORY -> StatsCalc.byCategory(tx, type)
            StatsDim.SOURCE -> StatsCalc.bySource(tx, type)
            StatsDim.MERCHANT -> StatsCalc.topMerchants(tx, type, 10)
        }
    }
    val typeTotal = remember(tx, type) { tx.filter { it.type == type }.sumOf { it.amountCents } }
    val typedCount = remember(tx, type) { tx.count { it.type == type } }
    val expCount = remember(tx) { tx.count { it.type == TxType.EXPENSE } }
    val incCount = remember(tx) { tx.count { it.type == TxType.INCOME } }
    val trend: List<TrendPoint> = remember(tx, ps) {
        val (start, _) = Repo.rangeFor(ps.period, ps.offset)
        StatsCalc.trend(ps.period, start, tx)
    }
    val days = remember(ps, tx) {
        val (from, to) = Repo.rangeForStats(ps.period, ps.offset)
        StatsCalc.elapsedDays(from, to)
    }
    val groupColors = remember(groups, dim) {
        groups.mapIndexed { index, group ->
            if (dim == StatsDim.CATEGORY) CategoryStyle.colorFor(group.key) else CategoryStyle.colorAt(index)
        }
    }

    LazyColumn(
        modifier.fillMaxSize().background(AppColor.paper),
        contentPadding = PaddingValues(bottom = UiSpace.s32),
    ) {
        item(key = "period") {
            PeriodNavigator(
                state = ps,
                title = title,
                onPeriod = vm::setPeriod,
                onShift = vm::shift,
                onToday = vm::backToToday,
            )
        }

        item(key = "filters") {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(horizontal = UiSpace.s16, vertical = UiSpace.s4),
                horizontalArrangement = Arrangement.spacedBy(UiSpace.s8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppFilterChip(showExpense, { showExpense = true }, { Text("支出", fontSize = UiType.supporting) })
                AppFilterChip(!showExpense, { showExpense = false }, { Text("收入", fontSize = UiType.supporting) })
                Box(Modifier.width(UiSize.cardOutline).height(UiSpace.s24).background(AppColor.line))
                StatsDim.entries.forEach { dimension ->
                    AppFilterChip(dim == dimension, { dim = dimension }, { Text(dimension.label, fontSize = UiType.supporting) })
                }
            }
        }

        if (transactionsLoading) {
            item(key = "loading") { TransactionLoadingState(Modifier.fillMaxWidth()) }
            return@LazyColumn
        }
        if (transactionsError != null) {
            item(key = "error") {
                TransactionErrorState(transactionsError.orEmpty(), vm::retryTransactions)
            }
            return@LazyColumn
        }
        if (groups.isEmpty()) {
            item(key = "empty") {
                TransactionEmptyState(
                    title = if (typedCount > 0 && dim == StatsDim.MERCHANT) "还没有可排行的商户" else "这段时间没有${label}记录",
                    detail = if (typedCount > 0 && dim == StatsDim.MERCHANT) "切换到分类或来源，仍可查看全部收支" else "选个有记录的周期，或先记下一笔",
                    actionLabel = "记一笔",
                    onAction = onAddClick,
                )
            }
            return@LazyColumn
        }

        if (dim != StatsDim.MERCHANT) {
            item(key = "donut") {
                Card16 {
                    Text(label + "构成 · " + dim.label, fontSize = UiType.body, fontWeight = FontWeight.SemiBold, color = AppColor.ink)
                    Spacer(Modifier.height(UiSpace.s8))
                    Box(
                        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
                            contentDescription = "本期${label}合计${fmtYuan(typeTotal)}元，${groups.size}个分组，金额及占比见下方"
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        DonutChart(
                            values = groups.map { it.total },
                            total = typeTotal,
                            colors = groupColors,
                            modifier = Modifier.size(UiSize.donutDiameter),
                        ) {
                            Column(
                                Modifier.width(UiSize.donutCenterWidth),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("本期$label", fontSize = UiType.supporting, color = AppColor.inkSoft)
                                Spacer(Modifier.height(UiSpace.s4))
                                Text(
                                    fmtYuan(typeTotal),
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    fontSize = UiType.heading,
                                    fontWeight = FontWeight.Bold,
                                    color = AppColor.ink,
                                    style = UiTextStyle.tabularNumbers,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 分类排行紧接环图，便于对照，不再被趋势图隔开。
        itemsIndexed(groups, key = { _, group -> "g_${dim.name}_${group.key}" }) { index, group ->
            val pct = if (typeTotal > 0) group.total * 100.0 / typeTotal else 0.0
            val color = groupColors[index]
            Surface(
                Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s4),
                shape = RoundedCornerShape(UiRadius.row),
                color = AppColor.surface,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s12),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(UiSize.categoryDot).background(color, CircleShape))
                    Spacer(Modifier.width(UiSpace.s12))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(group.key, fontSize = UiType.body, color = AppColor.ink, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            Spacer(Modifier.width(UiSpace.s8))
                            Text("${group.count} 笔", fontSize = UiType.supporting, color = AppColor.inkSoft, style = UiTextStyle.tabularNumbers)
                        }
                        Spacer(Modifier.height(UiSpace.s4))
                        LinearProgressIndicator(
                            progress = { (pct / 100.0).toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(0.85f).height(UiSpace.s4),
                            color = color,
                            trackColor = AppColor.line,
                        )
                    }
                    Spacer(Modifier.width(UiSpace.s12))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(fmtYuan(group.total), fontSize = UiType.body, fontWeight = FontWeight.SemiBold, color = AppColor.ink, style = UiTextStyle.tabularNumbers)
                        Text(String.format("%.1f%%", pct), fontSize = UiType.supporting, color = AppColor.inkSoft, style = UiTextStyle.tabularNumbers)
                    }
                }
            }
        }

        item(key = "trend") {
            Card16 {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label + "趋势", fontSize = UiType.body, fontWeight = FontWeight.SemiBold, color = AppColor.ink)
                    Spacer(Modifier.weight(1f))
                    val values = trend.map { if (showExpense) it.expense else it.income }
                    val peakIndex = values.indices.maxByOrNull { values[it] }
                    val peak = peakIndex?.let { values[it] } ?: 0L
                    if (peak > 0 && peakIndex != null) {
                        val peakTime = trendPointLabel(ps.period, trend[peakIndex].label)
                        Text("峰值 $peakTime · ¥${fmtYuan(peak)}", fontSize = UiType.supporting, color = typeColor, style = UiTextStyle.tabularNumbers)
                    }
                }
                Spacer(Modifier.height(UiSpace.s12))
                val values = trend.map { if (showExpense) it.expense else it.income }
                val peakIndex = values.indices.maxByOrNull { values[it] } ?: -1
                TrendBars(
                    values, typeColor, peakIndex,
                    description = trend.joinToString("；") {
                        "${trendPointLabel(ps.period, it.label)} ${fmtYuan(if (showExpense) it.expense else it.income)}元"
                    },
                )
                Spacer(Modifier.height(UiSpace.s4))
                TrendLabels(trend.map { trendPointLabel(ps.period, it.label) })
            }
        }

        item(key = "overview") {
            if (summaryLoading) {
                TransactionLoadingState()
                return@item
            }
            if (summaryError != null) {
                TransactionErrorState(summaryError.orEmpty(), vm::retryTransactions)
                return@item
            }
            Surface(
                Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s4),
                shape = RoundedCornerShape(UiRadius.card),
                color = BalanceStyle.cardBg(balance),
            ) {
                Column(Modifier.padding(UiSpace.s16)) {
                    Text("本期概览", fontSize = UiType.supporting, color = Color.White.copy(alpha = 0.92f))
                    Spacer(Modifier.height(UiSpace.s8))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                        OverviewNum("结余", BalanceStyle.text(balance), "收 ${incCount} · 支 ${expCount}", Modifier.weight(1f))
                        OverviewNum("支出", fmtYuan(totalExpense), if (days > 0) "日均 ${fmtYuan(totalExpense / days)}" else "日均 —", Modifier.weight(1f))
                        OverviewNum("收入", fmtYuan(totalIncome), "共 ${tx.size} 笔", Modifier.weight(1f))
                    }
                }
            }
        }

    }
}

/** 白底圆角卡片，统计页里所有区块共用 */
@Composable
private fun Card16(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
        shape = RoundedCornerShape(UiRadius.card),
        color = AppColor.surface,
        border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.8f)),
    ) {
        Column(Modifier.padding(UiSpace.s16), content = content)
    }
}

@Composable
private fun OverviewNum(label: String, value: String, sub: String, modifier: Modifier) {
    Column(modifier.horizontalScroll(rememberScrollState())) {
        Text(label, fontSize = UiType.supporting, color = Color.White.copy(alpha = 0.92f))
        Spacer(Modifier.height(UiSpace.s4))
        Text(value, fontSize = UiType.body, fontWeight = FontWeight.SemiBold, color = BalanceStyle.onCard, maxLines = 1, softWrap = false, style = UiTextStyle.tabularNumbers)
        Text(sub, fontSize = UiType.supporting, color = Color.White.copy(alpha = 0.92f), maxLines = 1, softWrap = false, style = UiTextStyle.tabularNumbers)
    }
}

/** 简化柱图：只画基线与实际金额，最早一个峰值用深色柱和圆点定位。 */
@Composable
private fun TrendBars(values: List<Long>, color: Color, peakIndex: Int, description: String) {
    val maximum = values.maxOrNull() ?: 0L
    Canvas(Modifier.fillMaxWidth().height(UiSize.trendChartHeight).semantics { contentDescription = description }) {
        if (values.isEmpty()) return@Canvas
        val inset = UiSize.trendPeakRadius.toPx()
        val plotHeight = size.height - inset * 2f
        val baseline = size.height - inset
        val slot = size.width / values.size
        val barWidth = slot * 0.54f
        val radius = CornerRadius(barWidth / 2.5f, barWidth / 2.5f)
        drawLine(AppColor.line, Offset(0f, baseline), Offset(size.width, baseline), UiSize.cardOutline.toPx())
        drawLine(AppColor.line.copy(alpha = 0.45f), Offset(0f, inset + plotHeight / 2f), Offset(size.width, inset + plotHeight / 2f), UiSize.cardOutline.toPx())
        values.forEachIndexed { index, value ->
            if (value <= 0 || maximum <= 0) return@forEachIndexed
            val x = index * slot + (slot - barWidth) / 2f
            val height = (value.toFloat() / maximum * plotHeight).coerceAtLeast(UiSize.cardOutline.toPx())
            drawRoundRect(
                color = if (index == peakIndex) color else color.copy(alpha = 0.62f),
                topLeft = Offset(x, baseline - height),
                size = Size(barWidth, height),
                cornerRadius = radius,
            )
            if (index == peakIndex) {
                drawCircle(Color.White, radius = inset, center = Offset(x + barWidth / 2f, baseline - height))
                drawCircle(color, radius = UiSize.trendPeakCoreRadius.toPx(), center = Offset(x + barWidth / 2f, baseline - height))
            }
        }
    }
}

/** 稀疏刻度独立排布，避免月视图的窄柱槽截掉日期。 */
@Composable
private fun TrendLabels(labels: List<String>) {
    if (labels.isEmpty()) return
    val indices = listOf(0, labels.size / 2, labels.lastIndex).distinct()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        indices.forEach { index ->
            Text(labels[index], fontSize = UiType.supporting, color = AppColor.inkSoft, style = UiTextStyle.tabularNumbers)
        }
    }
}

private fun trendPointLabel(period: Period, label: String): String = when (period) {
    Period.DAY -> "${label}时"
    Period.WEEK -> "周$label"
    Period.MONTH -> "${label}日"
    Period.YEAR -> label
}

@Composable
private fun DonutChart(values: List<Long>, total: Long, colors: List<Color>, modifier: Modifier, center: @Composable () -> Unit) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = size.minDimension * 0.16f
            val diameter = size.minDimension - stroke
            var start = -90f
            values.forEachIndexed { i, v ->
                val sweep = if (total > 0) v.toFloat() / total * 360f else 0f
                if (sweep <= 0f) return@forEachIndexed
                drawArc(
                    color = colors.getOrElse(i) { CategoryStyle.colorAt(i) },
                    startAngle = start,
                    // 只有一块时不留缝，否则 12 点方向会有一道白线
                    sweepAngle = if (values.size == 1) sweep else sweep - minOf(1.2f, sweep * 0.15f),
                    useCenter = false,
                    topLeft = Offset(stroke / 2, stroke / 2),
                    size = Size(diameter, diameter),
                    style = Stroke(width = stroke)
                )
                start += sweep
            }
        }
        center()
    }
}
