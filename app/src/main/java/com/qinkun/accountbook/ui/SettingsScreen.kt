package com.qinkun.accountbook.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.app.NotificationManagerCompat
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.qinkun.accountbook.AppContextHolder
import com.qinkun.accountbook.data.Backup
import com.qinkun.accountbook.data.CaptureLog
import com.qinkun.accountbook.data.DiagnosticExport
import com.qinkun.accountbook.data.Repo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.qinkun.accountbook.service.KeepAlive
import com.qinkun.accountbook.service.PaymentAccessibilityService
import com.qinkun.accountbook.service.PaymentWatcher
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.qinkun.accountbook.service.TransactionParser

@Composable
fun SettingsScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(isListenerEnabled()) }
    var testText by remember { mutableStateOf("") }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testPkg by remember { mutableStateOf("com.sankuai.meituan") }
    var keepAlive by remember { mutableStateOf(KeepAlive.isEnabled(ctx)) }
    var promptOn by remember { mutableStateOf(PaymentWatcher.isEnabled(ctx)) }
    var scanA11y by remember { mutableStateOf(PaymentAccessibilityService.isEnabled(ctx)) }
    var usageOk by remember { mutableStateOf(PaymentWatcher.hasUsageAccess(ctx)) }
    // 从系统设置页返回时刷新权限状态
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        granted = isListenerEnabled()
        usageOk = PaymentWatcher.hasUsageAccess(ctx)
        promptOn = PaymentWatcher.isEnabled(ctx)
        keepAlive = KeepAlive.isEnabled(ctx)
        scanA11y = PaymentAccessibilityService.isEnabled(ctx)
    }
    var showLogs by remember { mutableStateOf(false) }
    var showReview by remember { mutableStateOf(false) }
    var showOpLogs by remember { mutableStateOf(false) }
    var diagTip by remember { mutableStateOf<String?>(null) }
    var logs by remember { mutableStateOf<List<CaptureLog>>(emptyList()) }
    var logsLoading by remember { mutableStateOf(false) }
    var logsReadError by remember { mutableStateOf(false) }
    var confirmClearLogs by remember { mutableStateOf(false) }
    var clearingLogs by remember { mutableStateOf(false) }
    var clearLogsMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    // 导入导出：走系统文件选择器，不申请任何存储权限
    var ioTip by remember { mutableStateOf<String?>(null) }
    val ioScope = rememberCoroutineScope()

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            ioScope.launch {
                ioTip = "正在导出…"
                ioTip = runCatching { Backup.exportCsv(ctx, uri) }
                    .fold({ "已导出 $it 条流水" }, { "导出失败：${it.message}" })
            }
        }
    }

    // 诊断包：固定四个文件，不包含账本流水
    val diagLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            ioScope.launch {
                diagTip = "正在导出…"
                diagTip = runCatching {
                    val r = Repo(ctx)
                    DiagnosticExport.export(
                        ctx, uri,
                        logs = r.operationLogsOnce(2000),
                        captureLogs = r.captureLogs(1000).first(),
                        health = r.captureHealth(),
                    ).getOrThrow()
                }.fold({ "已导出诊断记录（日志 $it 条），不含账本流水" }, { "导出失败：${it.message}" })
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            ioScope.launch {
                ioTip = "正在导入…"
                // 按文件后缀分流：xlsx 走 Excel 解析，其余当 CSV。
                // 不看 MIME —— 各家网盘和文件管理器给的 type 五花八门，后缀最靠谱。
                val name = runCatching {
                    ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val i = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        if (i >= 0 && c.moveToFirst()) c.getString(i) else null
                    }
                }.getOrNull() ?: uri.toString()
                val isXlsx = name.endsWith(".xlsx", true) || name.endsWith(".xls", true)

                ioTip = runCatching {
                    if (isXlsx) Backup.importXlsx(ctx, uri) else Backup.importCsv(ctx, uri)
                }.fold({ it.message }, { "导入失败：${it.message}" })
            }
        }
    }

    // Android 13+ 显示常驻通知需要用户授权
    val notiPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 授权结果不影响开关本身，用户可以在系统设置里再改 */ }

    // 从系统设置返回时刷新状态
    LaunchedEffect(Unit) { granted = isListenerEnabled() }

    Column(modifier.fillMaxSize().background(AppColor.paper).verticalScroll(rememberScrollState())) {

        Text("设置", Modifier.padding(horizontal = UiSpace.s16, vertical = UiSpace.s12), fontSize = UiType.heading, fontWeight = FontWeight.Bold, color = AppColor.ink)

        SettingsSectionTitle("权限与自动记录")

        CaptureHealthCard(
            listener = granted, accessibility = scanA11y, keepAlive = keepAlive,
            onOpenReview = { showReview = true },
        )
        Spacer(Modifier.height(UiSpace.s16))

        // ---- 权限卡片 ----
        Card(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
            shape = RoundedCornerShape(UiRadius.card),
            colors = CardDefaults.cardColors(containerColor = AppColor.surface),
            border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.78f))
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("通知读取权限", fontSize = UiType.body, fontWeight = FontWeight.Medium, color = AppColor.ink)
                    Text(
                        if (granted) "已开启" else "未开启",
                        fontSize = UiType.supporting,
                        color = if (granted) AppColor.income else AppColor.expense,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.height(UiSpace.s8))
                Text(
                    if (granted) "能自动读取各 App 的支付通知并记账。"
                    else "未开启时无法自动记账，只能手动记。",
                    fontSize = UiType.supporting, color = AppColor.inkSoft
                )
                Spacer(Modifier.height(UiSpace.s12))
                Button(
                    modifier = Modifier.heightIn(min = UiSize.touchTarget),
                    onClick = {
                        runCatching {
                            ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            })
                        }
                        granted = isListenerEnabled()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppColor.ink)
                ) {
                    Text(if (granted) "去管理" else "去开启", fontSize = UiType.supporting)
                }
                Spacer(Modifier.height(UiSpace.s8))
                TextButton(
                    modifier = Modifier.heightIn(min = UiSize.touchTarget),
                    onClick = { granted = isListenerEnabled() }) {
                    Text("已开启？点这里刷新状态", fontSize = UiType.supporting, color = AppColor.accentDeep)
                }
            }
        }

        Spacer(Modifier.height(UiSpace.s16))

        SettingsSectionTitle("自动采集选项")

        // ---- 后台保活 ----
        Card(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
            shape = RoundedCornerShape(UiRadius.card),
            colors = CardDefaults.cardColors(containerColor = AppColor.surface),
            border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.78f))
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("后台保活", fontSize = UiType.body, fontWeight = FontWeight.Medium, color = AppColor.ink)
                        Spacer(Modifier.height(UiSpace.s4))
                        Text(
                            if (keepAlive) "已开启：状态栏会常驻一条「i记账正在自动记录」。"
                            else "关着的时候，系统清理后台可能让自动记账悄悄失效。",
                            fontSize = UiType.supporting, color = AppColor.inkSoft
                        )
                    }
                    Spacer(Modifier.width(UiSpace.s12))
                    Switch(
                        modifier = Modifier.sizeIn(minWidth = UiSize.touchTarget, minHeight = UiSize.touchTarget),
                        checked = keepAlive,
                        onCheckedChange = { on ->
                            if (on && Build.VERSION.SDK_INT >= 33 &&
                                ContextCompat.checkSelfPermission(
                                    ctx, Manifest.permission.POST_NOTIFICATIONS
                                ) != PackageManager.PERMISSION_GRANTED
                            ) {
                                notiPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            KeepAlive.setEnabled(ctx, on)
                            keepAlive = on
                        }
                    )
                }
            }
        }

        Spacer(Modifier.height(UiSpace.s16))

        // ---- 扫码自动抓取（无障碍）----
        Card(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
            shape = RoundedCornerShape(UiRadius.card),
            colors = CardDefaults.cardColors(containerColor = AppColor.surface),
            border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.78f))
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("扫码自动抓取", fontSize = UiType.body,
                            fontWeight = FontWeight.Medium, color = AppColor.ink)
                        Text(
                            if (scanA11y) "已开启：扫码付款、美团/淘宝下单后自动记上"
                            else "扫码付款、App 内下单常常不发通知，开启后自动识别支付成功页",
                            fontSize = UiType.supporting,
                            color = if (scanA11y) AppColor.income else AppColor.inkSoft
                        )
                    }
                    if (scanA11y) {
                        Text("已开启", fontSize = UiType.supporting, color = AppColor.income)
                    } else {
                        Button(
                            modifier = Modifier.heightIn(min = UiSize.touchTarget),
                            onClick = {
                                runCatching {
                                    ctx.startActivity(
                                        Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AppColor.accentDeep)
                        ) { Text("去开启", fontSize = UiType.supporting) }
                    }
                }
                Spacer(Modifier.height(UiSpace.s8))
                Text(
                    "需要无障碍权限。只订阅微信、支付宝、美团、美团外卖、淘宝、天猫、饿了么、京东、拼多多，" +
                        "只看支付成功页，不模拟点击、不联网。",
                    fontSize = UiType.supporting, color = AppColor.inkSoft
                )
                if (!scanA11y) {
                    Spacer(Modifier.height(UiSpace.s4))
                    Text(
                        "开关是灰色、点不动？Android 13 起，不是从应用商店装的 App 默认禁用无障碍：" +
                            "到「设置 → 应用 → i记账 → 右上角 ⋮ → 允许受限制的设置」，再回来开启。",
                        fontSize = UiType.supporting, color = AppColor.expense
                    )
                }
                if (scanA11y) {
                    Spacer(Modifier.height(UiSpace.s4))
                    Text(
                        "付完款没记上？到「抓取记录」看标着「付款页（无障碍）」的条目，里面有原因和页面原文。",
                        fontSize = UiType.supporting, color = AppColor.inkSoft
                    )
                }
            }
        }

        Spacer(Modifier.height(UiSpace.s16))

        // ---- 付款后提醒补录 ----
        Card(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
            shape = RoundedCornerShape(UiRadius.card),
            colors = CardDefaults.cardColors(containerColor = AppColor.surface),
            border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.78f))
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("付款后提醒补录", fontSize = UiType.body,
                            fontWeight = FontWeight.Medium, color = AppColor.ink)
                        Text("扫码收款、网页支付不发通知；付完在首页提示补一笔（不弹通知）",
                            fontSize = UiType.supporting, color = AppColor.inkSoft)
                    }
                    Switch(
                        modifier = Modifier.sizeIn(minWidth = UiSize.touchTarget, minHeight = UiSize.touchTarget),
                        checked = promptOn,
                        onCheckedChange = { v ->
                            promptOn = v
                            PaymentWatcher.setEnabled(ctx, v)
                            if (v) {
                                // 提醒依赖常驻服务，顺手把保活也打开
                                if (!KeepAlive.isEnabled(ctx)) {
                                    keepAlive = true
                                    KeepAlive.setEnabled(ctx, true)
                                }
                                if (!PaymentWatcher.hasUsageAccess(ctx)) {
                                    PaymentWatcher.openUsageAccessSettings(ctx)
                                }
                            }
                        }
                    )
                }

                if (promptOn && !usageOk) {
                    Spacer(Modifier.height(UiSpace.s8))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("还差一步：授权「使用情况访问」", fontSize = UiType.supporting, color = AppColor.expense)
                        Spacer(Modifier.width(UiSpace.s8))
                        TextButton(
                            modifier = Modifier.heightIn(min = UiSize.touchTarget),
                            onClick = { PaymentWatcher.openUsageAccessSettings(ctx) }) {
                            Text("去授权", fontSize = UiType.supporting, color = AppColor.accentDeep)
                        }
                    }
                    Text("只读「哪个 App 在前台」，读不到屏幕内容",
                        fontSize = UiType.supporting, color = AppColor.inkSoft)
                }
            }
        }

        Spacer(Modifier.height(UiSpace.s16))

        SettingsSectionTitle("记录与数据")

        // ---- 抓取记录 ----
        Card(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
            shape = RoundedCornerShape(UiRadius.card),
            colors = CardDefaults.cardColors(containerColor = AppColor.surface),
            border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.78f))
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Text("抓取记录", fontSize = UiType.body, fontWeight = FontWeight.Medium, color = AppColor.ink)
                Spacer(Modifier.height(UiSpace.s4))
                Text(
                    "最近 7 天收到的通知和识别结果。漏记时先看这里：是没收到，还是收到了没认出。",
                    fontSize = UiType.supporting, color = AppColor.inkSoft
                )
                Spacer(Modifier.height(UiSpace.s12))
                Button(
                    modifier = Modifier.heightIn(min = UiSize.touchTarget),
                    onClick = {
                        showLogs = true
                        logsLoading = true
                        logsReadError = false
                        scope.launch {
                            runCatching { Repo(ctx).captureLogs(100).first() }
                                .onSuccess { logs = it }
                                .onFailure { logsReadError = true }
                            logsLoading = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppColor.accentDeep)
                ) { Text("查看记录", fontSize = UiType.supporting) }
            }
        }

        Spacer(Modifier.height(UiSpace.s16))

        // ---- v4.7：操作日志 + 诊断导出 ----
        Card(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
            shape = RoundedCornerShape(UiRadius.card),
            colors = CardDefaults.cardColors(containerColor = AppColor.surface),
            border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.78f))
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Text("操作日志", fontSize = UiType.body, fontWeight = FontWeight.Medium, color = AppColor.ink)
                Spacer(Modifier.height(UiSpace.s4))
                Text(
                    "记录通知和页面的采集、识别、去重决策，以及你手动改删账目。保留 7 天，" +
                        "已脱敏，不含完整原文。漏记或记错时先看这里。",
                    fontSize = UiType.supporting, color = AppColor.inkSoft
                )
                Spacer(Modifier.height(UiSpace.s12))
                Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.s12)) {
                    Button(
                        modifier = Modifier.heightIn(min = UiSize.touchTarget),
                        onClick = { showOpLogs = true },
                        colors = ButtonDefaults.buttonColors(containerColor = AppColor.accentDeep)
                    ) { Text("查看日志", fontSize = UiType.supporting) }
                    OutlinedButton(
                        modifier = Modifier.heightIn(min = UiSize.touchTarget),
                        onClick = {
                            diagLauncher.launch(
                                "i记账-诊断-" +
                                    SimpleDateFormat("yyyyMMdd-HHmm", Locale.CHINA).format(Date()) + ".zip"
                            )
                        }
                    ) { Text("导出诊断记录", fontSize = UiType.supporting) }
                }
                diagTip?.let {
                    Spacer(Modifier.height(UiSpace.s8))
                    Text(it, fontSize = UiType.supporting,
                        color = if (it.startsWith("导出失败")) AppColor.expense else AppColor.inkSoft)
                }
            }
        }

        Spacer(Modifier.height(UiSpace.s16))

        // ---- 数据管理（导入导出）----
        Card(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
            shape = RoundedCornerShape(UiRadius.card),
            colors = CardDefaults.cardColors(containerColor = AppColor.surface),
            border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.78f))
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Text("数据管理", fontSize = UiType.body, fontWeight = FontWeight.Medium, color = AppColor.ink)
                Spacer(Modifier.height(UiSpace.s4))
                Text(
                    "导出成 CSV，Excel 和手机表格都能打开。导入支持 CSV 和 Excel(.xlsx)，表头里有「日期」和「金额」就能读，会自动跳过重复的。",
                    fontSize = UiType.supporting, color = AppColor.inkSoft
                )
                Spacer(Modifier.height(UiSpace.s12))
                Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.s12)) {
                    Button(
                        modifier = Modifier.heightIn(min = UiSize.touchTarget),
                        onClick = {
                            val name = "i记账-" +
                                SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date()) + ".csv"
                            exportLauncher.launch(name)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AppColor.accentDeep)
                    ) { Text("导出 CSV", fontSize = UiType.supporting) }
                    OutlinedButton(
                        modifier = Modifier.heightIn(min = UiSize.touchTarget),
                        onClick = {
                            importLauncher.launch(
                                arrayOf(
                                    // xlsx 各家给的 MIME 不统一，全列上再兜一个 */*
                                    "text/csv", "text/comma-separated-values", "text/plain",
                                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                    "application/vnd.ms-excel", "*/*",
                                )
                            )
                        }
                    ) { Text("导入 CSV / Excel", fontSize = UiType.supporting) }
                }
                ioTip?.let {
                    Spacer(Modifier.height(UiSpace.s8))
                    Text(it, fontSize = UiType.supporting, color = AppColor.inkSoft)
                }
            }
        }

        Spacer(Modifier.height(UiSpace.s16))

        GitHubSyncCard()
        Spacer(Modifier.height(UiSpace.s16))

        SettingsSectionTitle("支持与排查")

        // ---- 支持的 App ----
        Card(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
            shape = RoundedCornerShape(UiRadius.card),
            colors = CardDefaults.cardColors(containerColor = AppColor.surface),
            border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.78f))
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Text("可自动记账的 App", fontSize = UiType.body, fontWeight = FontWeight.Medium, color = AppColor.ink)
                Spacer(Modifier.height(UiSpace.s12))
                TransactionParser.APP_NAMES.values.forEach { name ->
                    Text("· $name", fontSize = UiType.supporting, color = AppColor.inkSoft, modifier = Modifier.padding(vertical = UiSpace.s4))
                }
                Spacer(Modifier.height(UiSpace.s8))
                Text(
                    "跳转银行 App 付款、App 被杀后台时可能漏记，漏了用手动记账补。",
                    fontSize = UiType.supporting, color = AppColor.inkSoft
                )
            }
        }

        Spacer(Modifier.height(UiSpace.s16))

        // ---- 规则测试 ----
        Card(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
            shape = RoundedCornerShape(UiRadius.card),
            colors = CardDefaults.cardColors(containerColor = AppColor.surface),
            border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.78f))
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Text("解析测试", fontSize = UiType.body, fontWeight = FontWeight.Medium, color = AppColor.ink)
                Spacer(Modifier.height(UiSpace.s4))
                Text("粘贴一条通知原文，看看能不能正确认出金额", fontSize = UiType.supporting, color = AppColor.inkSoft)
                Spacer(Modifier.height(UiSpace.s8))

                Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                    listOf("com.sankuai.meituan" to "美团", "com.eg.android.AlipayGphone" to "支付宝", "com.jingdong.app.mall" to "京东").forEach { (p, n) ->
                        AppFilterChip(testPkg == p, { testPkg = p }, { Text(n, fontSize = UiType.supporting) })
                    }
                }
                Spacer(Modifier.height(UiSpace.s8))

                OutlinedTextField(
                    value = testText,
                    onValueChange = { testText = it },
                    label = { Text("通知文本") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2
                )
                Spacer(Modifier.height(UiSpace.s8))
                Button(
                    modifier = Modifier.heightIn(min = UiSize.touchTarget),
                    onClick = {
                        val r = TransactionParser.parse(testPkg, testText, emptyList())
                        testResult = if (r == null) "✗ 认不出来（不会记账）"
                        else "✓ ${r.sourceApp}  ${if (r.type.name == "EXPENSE") "支出" else "收入"}  ${String.format("%.2f", r.amountCents / 100.0)} 元\n商户：${r.merchant}\n分类：${TransactionParser.guessCategory(r.sourceApp, r.merchant, r.rawText, r.type)}"
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AppColor.accentDeep)
                ) { Text("测试", fontSize = UiType.supporting) }

                testResult?.let {
                    Spacer(Modifier.height(UiSpace.s12))
                    Text(it, fontSize = UiType.supporting, color = if (it.startsWith("✓")) AppColor.income else AppColor.expense, style = UiTextStyle.tabularNumbers)
                }
            }
        }

        Spacer(Modifier.height(UiSpace.s16))

        // ---- 关于 ----
        Card(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
            shape = RoundedCornerShape(UiRadius.card),
            colors = CardDefaults.cardColors(containerColor = AppColor.surface),
            border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.78f))
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Text("关于", fontSize = UiType.body, fontWeight = FontWeight.Medium, color = AppColor.ink)
                Spacer(Modifier.height(UiSpace.s8))
                // 版本号一律从 PackageManager 读 —— 硬编码会跟实际安装包对不上（历史遗留 v1.9）
                val appVersion = remember {
                    val c = AppContextHolder.ctx
                    runCatching { c?.packageManager?.getPackageInfo(c.packageName, 0)?.versionName }
                        .getOrNull() ?: "?"
                }
                Text("i记账 v${appVersion}", fontSize = UiType.supporting, color = AppColor.inkSoft)
                Text("本机记账，仅在确认 GitHub 同步后上传账目", fontSize = UiType.supporting, color = AppColor.inkSoft)
            }
        }

        Spacer(Modifier.height(UiSpace.s16))

        SettingsSectionTitle("危险区")
        Card(
            Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
            shape = RoundedCornerShape(UiRadius.card),
            colors = CardDefaults.cardColors(containerColor = AppColor.surface),
            border = BorderStroke(UiSize.cardOutline, AppColor.expense.copy(alpha = 0.55f)),
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Text("清空抓取记录", fontSize = UiType.body, fontWeight = FontWeight.SemiBold, color = AppColor.ink)
                Spacer(Modifier.height(UiSpace.s4))
                Text("只删除自动采集的诊断记录，不影响账本流水。清空后无法恢复。", fontSize = UiType.supporting, color = AppColor.inkSoft)
                Spacer(Modifier.height(UiSpace.s8))
                OutlinedButton(
                    onClick = { confirmClearLogs = true },
                    enabled = !clearingLogs,
                    modifier = Modifier.heightIn(min = UiSize.touchTarget),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AppColor.expense),
                    border = BorderStroke(UiSize.cardOutline, AppColor.expense.copy(alpha = 0.7f)),
                ) { Text(if (clearingLogs) "正在清空…" else "清空抓取记录", fontSize = UiType.supporting) }
                clearLogsMessage?.let { message ->
                    Spacer(Modifier.height(UiSpace.s8))
                    Text(message, fontSize = UiType.supporting, color = if (message.startsWith("清空失败")) AppColor.expense else AppColor.income)
                }
            }
        }

        Spacer(Modifier.height(UiSpace.s24))
    }

    if (showLogs) {
        CaptureLogDialog(
            logs = logs,
            isLoading = logsLoading,
            hasError = logsReadError,
            onRetry = {
                logsLoading = true
                logsReadError = false
                scope.launch {
                    runCatching { Repo(ctx).captureLogs(100).first() }
                        .onSuccess { logs = it }
                        .onFailure { logsReadError = true }
                    logsLoading = false
                }
            },
            onDismiss = { showLogs = false },
        )
    }

    if (showOpLogs) {
        OperationLogDialog(repo = remember { Repo(ctx) }, onDismiss = { showOpLogs = false })
    }

    if (showReview) {
        ReviewCenterDialog(repo = remember { Repo(ctx) }, onDismiss = { showReview = false })
    }

    if (confirmClearLogs) {
        AlertDialog(
            onDismissRequest = { if (!clearingLogs) confirmClearLogs = false },
            title = { Text("清空抓取记录？", fontSize = UiType.body) },
            text = { Text(if (clearingLogs) "正在清空记录…" else "清空后无法恢复。账本流水与备份文件不会受影响。", fontSize = UiType.supporting) },
            confirmButton = {
                TextButton(
                    onClick = {
                        clearingLogs = true
                        clearLogsMessage = null
                        scope.launch {
                            runCatching { Repo(ctx).clearCaptureLogs() }
                                .onSuccess {
                                    logs = emptyList()
                                    clearLogsMessage = "抓取记录已清空"
                                }
                                .onFailure { clearLogsMessage = "清空失败，请重试" }
                            clearingLogs = false
                            confirmClearLogs = false
                        }
                    },
                    enabled = !clearingLogs,
                    modifier = Modifier.heightIn(min = UiSize.touchTarget),
                    colors = ButtonDefaults.textButtonColors(contentColor = AppColor.expense),
                ) { Text(if (clearingLogs) "正在清空…" else "确认清空") }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmClearLogs = false },
                    enabled = !clearingLogs,
                    modifier = Modifier.heightIn(min = UiSize.touchTarget),
                ) { Text("取消") }
            },
        )
    }
}


@Composable
private fun SettingsSectionTitle(title: String) {
    Text(
        title,
        modifier = Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16, vertical = UiSpace.s8),
        fontSize = UiType.sectionTitle,
        fontWeight = FontWeight.SemiBold,
        color = AppColor.accentDeep,
    )
}

private fun isListenerEnabled(): Boolean {
    // 在 Compose 里拿 applicationContext 不方便，用静态引用兜底
    val ctx = AppContextHolder.ctx ?: return false
    return NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
}

/**
 * 抓取记录弹窗。
 * 每条显示：时间 / 来源 / 结果 / 原文（脱敏后）。
 * 成功是绿色，失败是灰色 —— 一眼能扫出"哪些没记上、为什么"。
 */
@Composable
private fun CaptureLogDialog(
    logs: List<CaptureLog>,
    isLoading: Boolean,
    hasError: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.CHINA) }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.82f),
            shape = RoundedCornerShape(UiRadius.card),
            color = AppColor.paper,
        ) {
            Column(Modifier.padding(UiSpace.s16)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("抓取记录", fontSize = UiType.body, fontWeight = FontWeight.SemiBold, color = AppColor.ink)
                    if (!isLoading && !hasError) {
                        Text("${logs.count { it.success }} 成功 / ${logs.count { !it.success }} 未记", fontSize = UiType.supporting, color = AppColor.inkSoft, style = UiTextStyle.tabularNumbers)
                    }
                }
                Spacer(Modifier.height(UiSpace.s12))

                when {
                    isLoading -> TransactionLoadingState(Modifier.weight(1f))
                    hasError -> Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        TransactionErrorState("读取抓取记录失败，请检查后重试", onRetry)
                    }
                    logs.isEmpty() -> Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        TransactionEmptyState(
                            title = "还没有抓取记录",
                            detail = "收到通知后，识别结果会出现在这里",
                        )
                    }
                    else -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                        items(logs, key = { it.id }) { log ->
                            Surface(
                                shape = RoundedCornerShape(UiRadius.row),
                                color = AppColor.surface,
                                modifier = Modifier.fillMaxWidth(),
                                border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.7f)),
                            ) {
                                Column(Modifier.padding(UiSpace.s12)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("${fmt.format(Date(log.at))}  ${log.sourceApp}", fontSize = UiType.supporting, color = AppColor.inkSoft)
                                        Text(if (log.success) "已记账" else "未记账", fontSize = UiType.supporting, fontWeight = FontWeight.SemiBold, color = if (log.success) AppColor.income else AppColor.inkSoft)
                                    }
                                    Spacer(Modifier.height(UiSpace.s4))
                                    Text(log.reason, fontSize = UiType.supporting, color = if (log.success) AppColor.ink else AppColor.expense.copy(alpha = 0.85f))
                                    if (log.title.isNotBlank() || log.text.isNotBlank()) {
                                        Spacer(Modifier.height(UiSpace.s4))
                                        Text((log.title + " " + log.text).trim().take(120), fontSize = UiType.supporting, color = AppColor.inkSoft, maxLines = 2)
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(UiSpace.s12))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = UiSize.touchTarget)) {
                        Text("关闭", fontSize = UiType.supporting)
                    }
                }
            }
        }
    }
}
