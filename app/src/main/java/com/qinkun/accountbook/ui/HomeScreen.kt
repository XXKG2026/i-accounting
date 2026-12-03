package com.qinkun.accountbook.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.repeatOnLifecycle
import com.qinkun.accountbook.service.PaymentWatcher
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import com.qinkun.accountbook.MainViewModel
import com.qinkun.accountbook.data.Period
import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TxType
import com.qinkun.accountbook.util.parseYuanInput

@Composable
fun HomeScreen(vm: MainViewModel, modifier: Modifier = Modifier, openAdd: androidx.compose.runtime.MutableState<Boolean>? = null) {
    val ps by vm.periodState.collectAsState()
    val title by vm.rangeTitle.collectAsState()
    val tx by vm.transactions.collectAsState()
    val transactionsLoading by vm.transactionsLoading.collectAsState()
    val expense by vm.expense.collectAsState()
    val income by vm.income.collectAsState()
    var showAdd by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()

    // 从「付款提醒」通知点进来时，自动弹出记一笔
    LaunchedEffect(openAdd?.value) {
        if (openAdd?.value == true) {
            showAdd = true
            openAdd.value = false
        }
    }
    var selectedTx by remember { mutableStateOf<Transaction?>(null) }

    val ctx = LocalContext.current
    // 自动记账是否还能工作：权限被撤、或服务断开时提醒，避免"静默失效"。
    // 只在回到前台时查一次 —— 定时轮询会在应用不可见时继续跑，白耗电。
    var autoOk by remember { mutableStateOf(true) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            // 每次回到前台先确认日期有没有变（后台过夜的情况）
            vm.onForeground()
            autoOk = runCatching {
                NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
            }.getOrDefault(true)
        }
    }

    Box(modifier.fillMaxSize().background(AppColor.paper)) {
        Column(Modifier.fillMaxSize()) {
            // ---- 失效提醒 ----
            if (!autoOk) {
                Surface(
                    Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
                    shape = RoundedCornerShape(10.dp),
                    color = AppColor.expense.copy(alpha = 0.12f)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(UiSpace.s12),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("自动记账已失效", fontSize = UiType.supporting,
                                fontWeight = FontWeight.SemiBold, color = AppColor.expense)
                            Text("通知读取权限被关了，这段时间的账没记上", fontSize = UiType.supporting,
                                color = AppColor.inkSoft)
                        }
                        TextButton(
                            modifier = Modifier.heightIn(min = UiSize.touchTarget),onClick = {
                            runCatching {
                                ctx.startActivity(
                                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }) { Text("去修复", fontSize = UiType.supporting, color = AppColor.expense) }
                    }
                }
            }

            // ---- 付款待确认（安静模式：不弹通知，只在这里提示）----
            val pendingPay by PaymentWatcher.pending.collectAsState()
            pendingPay?.takeIf { PaymentWatcher.isPendingFresh(it) }?.let { pp ->
                Surface(
                    Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
                    shape = RoundedCornerShape(10.dp),
                    color = AppColor.accent.copy(alpha = 0.12f)
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(UiSpace.s12),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("${pp.app}里好像有一笔没记上", fontSize = UiType.supporting,
                                fontWeight = FontWeight.Medium, color = AppColor.ink)
                            Text("这类付款不发通知，猜的，不是就点「没有」", fontSize = UiType.supporting,
                                color = AppColor.inkSoft)
                        }
                        TextButton(
                            modifier = Modifier.heightIn(min = UiSize.touchTarget),onClick = { PaymentWatcher.clearPending(ctx) }) {
                            Text("没有", fontSize = UiType.supporting, color = AppColor.inkSoft)
                        }
                        Spacer(Modifier.width(UiSpace.s8))
                        TextButton(
                            modifier = Modifier.heightIn(min = UiSize.touchTarget),
                            onClick = {
                                PaymentWatcher.clearPending(ctx)
                                showAdd = true
                            },
                        ) { Text("记一笔", fontSize = UiType.supporting, color = AppColor.accent) }
                    }
                }
            }

            // 周期切换
            Row(
                Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
                horizontalArrangement = Arrangement.spacedBy(UiSpace.s8)
            ) {
                Period.entries.forEach { p ->
                    AppFilterChip(
                        selected = ps.period == p,
                        onClick = { vm.setPeriod(p) },
                        label = { Text(p.label, fontSize = UiType.supporting) }
                    )
                }
                // 翻到别的日期后才有意义，平时不占地方
                if (ps.period != Period.DAY || ps.offset != 0) {
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        modifier = Modifier.heightIn(min = UiSize.touchTarget),
                        onClick = { vm.backToToday() },
                        contentPadding = PaddingValues(horizontal = UiSpace.s12, vertical = 0.dp)
                    ) {
                        Text("回今天", fontSize = UiType.supporting, color = AppColor.accent)
                    }
                }
            }

            Spacer(Modifier.height(UiSpace.s8))

            // 区间标题 + 前后翻
            Row(
                Modifier.fillMaxWidth().padding(horizontal = UiSpace.s8),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(onClick = { vm.shift(-1) }, modifier = Modifier.size(UiSize.touchTarget)) {
                    Icon(Icons.Filled.ChevronLeft, "上一期", tint = AppColor.inkSoft)
                }
                Text(title, fontSize = UiType.body, fontWeight = FontWeight.SemiBold, color = AppColor.ink, style = UiTextStyle.tabularNumbers)
                IconButton(onClick = { vm.shift(1) }, modifier = Modifier.size(UiSize.touchTarget)) {
                    Icon(Icons.Filled.ChevronRight, "下一期", tint = AppColor.inkSoft)
                }
            }

            Spacer(Modifier.height(UiSpace.s8))

            // 三张汇总卡
            Row(
                Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
                horizontalArrangement = Arrangement.spacedBy(UiSpace.s12)
            ) {
                SummaryCard("支出", expense, AppColor.expense, Modifier.weight(1f))
                SummaryCard("收入", income, AppColor.income, Modifier.weight(1f))
                // 赤字标红：负数结余和正数一个颜色，扫一眼分不出来
                SummaryCard(
                    "结余", income - expense,
                    BalanceStyle.onLight(income - expense),
                    Modifier.weight(1f),
                )
            }

            if (!transactionsLoading) {
                Text(
                    "共 ${tx.size} 笔 · 点开可修改删除，长按复制金额和备注",
                    Modifier.padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
                    fontSize = UiType.supporting,
                    color = AppColor.inkSoft,
                    style = UiTextStyle.tabularNumbers,
                )
            }

            if (transactionsLoading) {
                TransactionLoadingState(Modifier.weight(1f))
            } else if (tx.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("这段时间没有记录", color = AppColor.inkSoft, fontSize = UiType.body)
                        Spacer(Modifier.height(UiSpace.s8))
                        Text("授权通知读取后会自动记账", color = AppColor.inkSoft, fontSize = UiType.supporting)
                        Spacer(Modifier.height(UiSpace.s16))
                        Button(onClick = { showAdd = true }, modifier = Modifier.heightIn(min = UiSize.touchTarget)) {
                            Text("记一笔", fontSize = UiType.supporting)
                        }
                    }
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize().padding(horizontal = UiSpace.s16),
                    verticalArrangement = Arrangement.spacedBy(UiSpace.s8),
                    contentPadding = PaddingValues(bottom = UiSize.listBottomPadding)
                ) {
                    items(tx, key = { it.id }) { t ->
                        TxRow(
                            t,
                            onClick = { selectedTx = t },
                        )
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = { showAdd = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(UiSpace.s24)
                .semantics { contentDescription = "记一笔" },
            containerColor = AppColor.ink,
        ) {
            ManualPenIcon(size = 26.dp, tint = AppColor.surface)
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = UiSize.snackbarOffset),
        )
    }

    selectedTx?.let { t ->
        TxDetailDialog(
            tx = t,
            onDismiss = { selectedTx = null },
            onSave = { vm.updateTx(it) },
            onDelete = { vm.delete(t) },
        )
    }

    if (showAdd) {
        val merchants by vm.frequentMerchants.collectAsState()
        val recentCats by vm.recentCategories.collectAsState()
        LaunchedEffect(Unit) { vm.refreshAddHints(TxType.EXPENSE) }
        AddDialog(
            frequentMerchants = merchants,
            recentCategories = recentCats,
            isSaving = isSaving,
            onDismiss = { if (!isSaving) showAdd = false },
            onConfirm = { cents, type, cat, merchant, note ->
                if (!isSaving) {
                    isSaving = true
                    uiScope.launch {
                        val result = vm.addManual(cents, type, cat, merchant, note)
                        isSaving = false
                        if (result.isSuccess) showAdd = false
                        snackbarHostState.showSnackbar(
                            result.fold(
                                { "已保存记账" },
                                { "保存失败，请检查后重试" },
                            )
                        )
                    }
                }
            }
        )
    }
}

@Composable
private fun SummaryCard(label: String, cents: Long, color: androidx.compose.ui.graphics.Color, modifier: Modifier) {
    Surface(modifier, shape = RoundedCornerShape(12.dp), color = AppColor.surface) {
        Column(Modifier.padding(vertical = UiSpace.s16, horizontal = UiSpace.s12)) {
            Text(label, fontSize = UiType.supporting, color = AppColor.inkSoft)
            Spacer(Modifier.height(UiSpace.s8))
            Text(
                String.format("%.2f", cents / 100.0),
                fontSize = UiType.summaryAmount,
                fontWeight = FontWeight.Bold,
                color = color,
                style = UiTextStyle.tabularNumbers,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun AddDialog(
    frequentMerchants: List<String> = emptyList(),
    recentCategories: List<String> = emptyList(),
    isSaving: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (Long, TxType, String, String, String) -> Unit,
) {
    var amount by remember { mutableStateOf("") }
    var isExpense by remember { mutableStateOf(true) }
    var category by remember { mutableStateOf("") }
    var merchant by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var amountError by remember { mutableStateOf(false) }

    // 高频分类排在前面，其余保持默认顺序 —— 少翻一半
    val cats = remember(isExpense, recentCategories) {
        val base = if (isExpense) EXPENSE_CATEGORIES else INCOME_CATEGORIES
        val front = recentCategories.filter { it in base }
        front + base.filter { it !in front }
    }
    if (category.isBlank() || category !in cats) category = cats.firstOrNull() ?: "其他"

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        // 等一帧再请求焦点：Dialog 刚创建时组件还没 attach，
        // 立刻 requestFocus 会抛异常或静默失效。
        kotlinx.coroutines.delay(180)
        runCatching { focus.requestFocus() }
    }

    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        title = { Text("记一笔", fontSize = UiType.heading, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AppFilterChip(isExpense, { isExpense = true }, { Text("支出", fontSize = UiType.supporting) })
                    Spacer(Modifier.width(UiSpace.s8))
                    AppFilterChip(!isExpense, { isExpense = false }, { Text("收入", fontSize = UiType.supporting) })
                }
                Spacer(Modifier.height(UiSpace.s8))

                OutlinedTextField(
                    value = amount,
                    onValueChange = { v ->
                        amount = v.filter { it.isDigit() || it == '.' }.take(10)
                        amountError = parseYuanInput(amount)?.let { it > 0 } != true
                    },
                    label = { Text("金额（元）") },
                    textStyle = UiTextStyle.tabularNumbers,
                    isError = amountError,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal
                    ),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true
                )
                if (amountError) {
                    Text("请输入大于 0 的有效金额", fontSize = UiType.supporting, color = AppColor.expense)
                }

                // 常用商户：点一下直接填，不用打字
                if (frequentMerchants.isNotEmpty()) {
                    Spacer(Modifier.height(UiSpace.s8))
                    Text("常用", fontSize = UiType.supporting, color = AppColor.inkSoft)
                    Spacer(Modifier.height(UiSpace.s4))
                    Column(verticalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                        frequentMerchants.take(8).chunked(4).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                                row.forEach { m ->
                                    AppAssistChip(
                                        onClick = { merchant = m },
                                        label = { Text(m.take(8), fontSize = UiType.supporting) }
                                    )
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = merchant, onValueChange = { merchant = it },
                    label = { Text("商户（可空）") },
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
                    label = { Text("备注（可空）") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true
                )
            }
        },
        confirmButton = {
            TextButton(enabled = !isSaving, onClick = {
                val d = parseYuanInput(amount)
                if (d != null && d > 0) {
                    amountError = false
                    onConfirm(
                        Math.round(d * 100),
                        if (isExpense) TxType.EXPENSE else TxType.INCOME,
                        category, merchant, note
                    )
                } else {
                    amountError = true
                }
            }, modifier = Modifier.heightIn(min = UiSize.touchTarget)) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(UiSpace.s16),
                        strokeWidth = 2.dp,
                        color = AppColor.accentDeep,
                    )
                    Spacer(Modifier.width(UiSpace.s8))
                    Text("正在保存…", fontWeight = FontWeight.SemiBold)
                } else {
                    Text("保存", fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSaving,
                modifier = Modifier.heightIn(min = UiSize.touchTarget),
            ) { Text("取消") }
        }
    )
}
