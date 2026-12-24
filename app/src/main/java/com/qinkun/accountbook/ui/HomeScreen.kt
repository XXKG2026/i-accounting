package com.qinkun.accountbook.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import kotlinx.coroutines.launch
import com.qinkun.accountbook.MainViewModel
import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TxType
import com.qinkun.accountbook.util.parseYuanInput

@Composable
fun HomeScreen(vm: MainViewModel, modifier: Modifier = Modifier, openAdd: androidx.compose.runtime.MutableState<Boolean>? = null) {
    val ps by vm.periodState.collectAsState()
    val title by vm.rangeTitle.collectAsState()
    val tx by vm.transactions.collectAsState()
    val transactionsLoading by vm.transactionsLoading.collectAsState()
    val transactionsError by vm.transactionsError.collectAsState()
    val summaryLoading by vm.summaryLoading.collectAsState()
    val summaryError by vm.summaryError.collectAsState()
    val expense by vm.expense.collectAsState()
    val income by vm.income.collectAsState()
    var showAdd by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()
    val pendingPay by PaymentWatcher.pending.collectAsState()
    val openSuspects by vm.openSuspects.collectAsState()
    var showReview by remember { mutableStateOf(false) }
    val grouped = remember(tx) { groupTransactionDays(tx) }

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
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = UiSize.listBottomPadding),
        ) {
            item(key = "permission") {
                if (!autoOk) {
                    Surface(
                        Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
                        shape = RoundedCornerShape(UiRadius.row),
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
            }
            item(key = "review_banner") {
                if (openSuspects > 0) {
                    Surface(
                        Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
                        shape = RoundedCornerShape(UiRadius.row),
                        color = AppColor.expense.copy(alpha = 0.08f)
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(UiSpace.s12),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("$openSuspects 笔疑似重复待确认", fontSize = UiType.supporting,
                                    fontWeight = FontWeight.SemiBold, color = AppColor.ink)
                                Text("金额和时间很接近，但证据不够，没有替你合并", fontSize = UiType.supporting,
                                    color = AppColor.inkSoft)
                            }
                            TextButton(
                                modifier = Modifier.heightIn(min = UiSize.touchTarget),
                                onClick = { showReview = true },
                            ) { Text("去确认", fontSize = UiType.supporting, color = AppColor.accentDeep) }
                        }
                    }
                }
            }
            item(key = "pending_payment") {
                pendingPay?.takeIf { PaymentWatcher.isPendingFresh(it) }?.let { pp ->
                    Surface(
                        Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
                        shape = RoundedCornerShape(UiRadius.row),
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
                            ) { Text("记一笔", fontSize = UiType.supporting, color = AppColor.accentDeep) }
                        }
                    }
                }
            }
            item(key = "period") {
                PeriodNavigator(
                    state = ps,
                    title = title,
                    onPeriod = vm::setPeriod,
                    onShift = vm::shift,
                    onToday = vm::backToToday,
                )
            }
            item(key = "balance") {
                HomeBalanceCard(
                    expense = expense,
                    income = income,
                    balance = income - expense,
                    unavailable = transactionsLoading || summaryLoading || transactionsError != null || summaryError != null,
                    statusMessage = if (transactionsError != null || summaryError != null) "汇总暂不可用，请在下方重试" else "正在整理本期收支",
                    expenseCount = tx.count { it.type == TxType.EXPENSE },
                    incomeCount = tx.count { it.type == TxType.INCOME },
                    modifier = Modifier.padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
                )
            }
            if (transactionsError == null && summaryError != null) {
                item(key = "summary_error") {
                    TransactionErrorState(summaryError.orEmpty(), vm::retryTransactions)
                }
            }
            item(key = "ledger_title") {
                Column(Modifier.padding(horizontal = UiSpace.s24, vertical = UiSpace.s12)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("本期流水", fontSize = UiType.sectionTitle, fontWeight = FontWeight.Bold, color = AppColor.ink)
                        Spacer(Modifier.weight(1f))
                        if (!transactionsLoading && transactionsError == null) {
                            Text("${tx.size} 笔", fontSize = UiType.supporting, color = AppColor.inkSoft, style = UiTextStyle.tabularNumbers)
                        }
                    }
                    Spacer(Modifier.height(UiSpace.s4))
                    Text("向右滑动删除 · 点开修改 · 长按复制金额和备注", fontSize = UiType.supporting, color = AppColor.inkSoft)
                }
            }

            when {
                transactionsLoading -> item(key = "loading") { TransactionLoadingState() }
                transactionsError != null -> item(key = "error") {
                    TransactionErrorState(transactionsError.orEmpty(), vm::retryTransactions)
                }
                tx.isEmpty() -> item(key = "empty") {
                    TransactionEmptyState(
                        title = "这段时间没有记录",
                        detail = "授权后会自动记录，也可以手动补一笔",
                        actionLabel = "记一笔",
                        onAction = { showAdd = true },
                    )
                }
                else -> grouped.forEach { group ->
                    item(key = "home_day_${group.dayStart}") {
                        TransactionGroupHeader(
                            title = transactionDayLabel(group.dayStart),
                            netCents = group.netCents,
                            detail = "${group.transactions.size} 笔",
                            modifier = Modifier.padding(horizontal = UiSpace.s16),
                        )
                    }
                    items(group.transactions, key = { it.id }) { transaction ->
                        Column(Modifier.padding(horizontal = UiSpace.s16)) {
                            TxRow(transaction, onClick = { selectedTx = transaction },
                                onSwipeDelete = { vm.delete(transaction) })
                            HorizontalDivider(
                                modifier = Modifier.padding(start = UiSpace.s24),
                                thickness = UiSize.cardOutline,
                                color = AppColor.line.copy(alpha = 0.7f),
                            )
                        }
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
            ManualPenIcon(size = UiSize.fabIcon, tint = AppColor.surface)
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
            loadEvidence = vm::evidenceAndReviews,
            onSplit = { vm.splitAutoMerge(it) },
        )
    }

    if (showReview) {
        ReviewCenterDialog(repo = vm.repository, onDismiss = { showReview = false })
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
private fun HomeBalanceCard(
    expense: Long,
    income: Long,
    balance: Long,
    unavailable: Boolean,
    statusMessage: String,
    expenseCount: Int,
    incomeCount: Int,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(UiRadius.hero)
    val cardColor = BalanceStyle.cardBg(if (unavailable) 0L else balance)
    val safeExpense = if (unavailable) 0L else expense.coerceAtLeast(0)
    val safeIncome = if (unavailable) 0L else income.coerceAtLeast(0)
    val total = safeExpense.toDouble() + safeIncome.toDouble()
    val expenseShare = if (total > 0.0) (safeExpense / total).toFloat() else 0f
    Box(
        modifier.fillMaxWidth().shadow(UiElevation.hero, shape).clip(shape)
            .background(Brush.verticalGradient(listOf(
                lerp(cardColor, AppColor.ink, 0.08f),
                lerp(cardColor, AppColor.ink, 0.22f),
            ))),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val step = UiSize.textureStep.toPx()
            var y = step / 2f
            while (y < size.height) {
                var x = step / 2f
                while (x < size.width) {
                    drawCircle(Color.White.copy(alpha = 0.035f), radius = UiSize.textureDotRadius.toPx(), center = androidx.compose.ui.geometry.Offset(x, y))
                    x += step
                }
                y += step
            }
        }
        Text(
            "¥",
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = UiSpace.s16, bottom = UiSpace.s8).clearAndSetSemantics {},
            fontSize = UiType.decorative,
            fontWeight = FontWeight.Bold,
            color = AppColor.ink.copy(alpha = 0.14f),
        )
        Column(Modifier.fillMaxWidth().padding(horizontal = UiSpace.s24, vertical = UiSpace.s24)) {
            Text("结余", fontSize = UiType.supporting, color = Color.White.copy(alpha = 0.92f))
            Spacer(Modifier.height(UiSpace.s4))
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                Text(if (!unavailable && balance < 0) "−¥" else "¥", fontSize = UiType.sectionTitle, fontWeight = FontWeight.Medium, color = BalanceStyle.onCard)
                Spacer(Modifier.width(UiSpace.s4))
                Text(
                    if (unavailable) "—" else String.format("%.2f", kotlin.math.abs(balance) / 100.0),
                    fontSize = UiType.heroAmount,
                    fontWeight = FontWeight.Bold,
                    color = BalanceStyle.onCard,
                    style = UiTextStyle.tabularNumbers,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Spacer(Modifier.height(UiSpace.s24))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(UiSpace.s16)) {
                BalanceMetric("支出", expense, expenseCount, AppColor.expenseOnDeep, unavailable, Modifier.weight(1f))
                BalanceMetric("收入", income, incomeCount, AppColor.incomeOnDeep, unavailable, Modifier.weight(1f))
            }
            Spacer(Modifier.height(UiSpace.s12))
            Canvas(Modifier.fillMaxWidth().height(UiSpace.s8)) {
                val radius = androidx.compose.ui.geometry.CornerRadius(size.height / 2f)
                drawRoundRect(Color.White.copy(alpha = 0.2f), cornerRadius = radius)
                if (total > 0.0) {
                    val expenseWidth = size.width * expenseShare
                    if (expenseWidth > 0f) drawRoundRect(AppColor.expenseOnDeep, size = androidx.compose.ui.geometry.Size(expenseWidth, size.height), cornerRadius = radius)
                    val incomeWidth = size.width - expenseWidth
                    if (incomeWidth > 0f) drawRoundRect(AppColor.incomeOnDeep, topLeft = androidx.compose.ui.geometry.Offset(expenseWidth, 0f), size = androidx.compose.ui.geometry.Size(incomeWidth, size.height), cornerRadius = radius)
                }
            }
            Spacer(Modifier.height(UiSpace.s8))
            Text(
                when {
                    unavailable -> statusMessage
                    total > 0.0 -> "支出 ${(expenseShare * 100).toInt()}% · 收入 ${100 - (expenseShare * 100).toInt()}%"
                    else -> "记录第一笔后，收支占比会显示在这里"
                },
                fontSize = UiType.supporting,
                color = Color.White.copy(alpha = 0.92f),
                style = UiTextStyle.tabularNumbers,
            )
        }
    }
}

@Composable
private fun BalanceMetric(
    label: String,
    cents: Long,
    count: Int,
    color: Color,
    unavailable: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier.horizontalScroll(rememberScrollState())) {
        Text(label, fontSize = UiType.supporting, color = Color.White.copy(alpha = 0.92f))
        Spacer(Modifier.height(UiSpace.s4))
        Text(
            if (unavailable) "—" else String.format("%.2f", cents / 100.0),
            fontSize = UiType.heading,
            fontWeight = FontWeight.SemiBold,
            color = color,
            style = UiTextStyle.tabularNumbers,
            maxLines = 1,
            softWrap = false,
        )
        Text(if (unavailable) "— 笔" else "$count 笔", fontSize = UiType.supporting, color = Color.White.copy(alpha = 0.92f), style = UiTextStyle.tabularNumbers)
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
                    keyboardOptions = KeyboardOptions(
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
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(UiSpace.s8),
                        verticalArrangement = Arrangement.spacedBy(UiSpace.s8),
                    ) {
                        frequentMerchants.take(8).forEach { m ->
                            AppAssistChip(
                                onClick = { merchant = m },
                                label = { Text(m.take(8), fontSize = UiType.supporting) },
                            )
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
                    if (LocalUiAnimationsEnabled.current) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(UiSpace.s16),
                            strokeWidth = UiSize.spinnerStroke,
                            color = AppColor.accentDeep,
                        )
                        Spacer(Modifier.width(UiSpace.s8))
                    }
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
