package com.qinkun.accountbook.ui

import android.content.Context
import android.os.PowerManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.qinkun.accountbook.data.Repo

/** 一项健康检查的结论 */
internal data class HealthCheck(val label: String, val ok: Boolean, val detail: String)

/**
 * 纯逻辑：把权限状态和采集记录翻译成「哪里可能漏记」。抽出来方便单测。
 *
 * 「长时间没收到通知」只作提示不判失败：用户可能确实没付钱。
 */
internal fun healthChecks(
    listener: Boolean,
    accessibility: Boolean,
    keepAlive: Boolean,
    batteryUnrestricted: Boolean,
    health: Repo.CaptureHealth?,
    now: Long,
): List<HealthCheck> {
    fun ago(at: Long?): String = when {
        at == null -> "还没有记录"
        now - at < 60_000L -> "刚刚"
        now - at < 3_600_000L -> "${(now - at) / 60_000L} 分钟前"
        now - at < 86_400_000L -> "${(now - at) / 3_600_000L} 小时前"
        else -> "${(now - at) / 86_400_000L} 天前"
    }
    val list = mutableListOf(
        HealthCheck("通知读取", listener, if (listener) "已开启" else "未开启：支付通知全部读不到"),
        HealthCheck("扫码抓取（无障碍）", accessibility,
            if (accessibility) "已开启" else "未开启：扫码付款、App 内下单不发通知的会漏"),
        HealthCheck("后台保活", keepAlive, if (keepAlive) "已开启" else "未开启：系统清理后台后可能静默失效"),
        HealthCheck("电池优化", batteryUnrestricted,
            if (batteryUnrestricted) "不受限制" else "受限：省电策略可能杀掉记账服务"),
    )
    if (health != null) {
        list += HealthCheck("最近收到通知", true, ago(health.lastNotificationAt))
        list += HealthCheck("最近读到付款页", true, ago(health.lastPageAt))
        list += HealthCheck("最近自动记账", true, ago(health.lastRecordedAt))
        list += HealthCheck("近 7 天", true, "自动记上 ${health.recorded7d} 笔，收到但没记 ${health.skipped7d} 条（多数是非交易通知）")
        list += HealthCheck("待确认", health.openSuspects == 0,
            if (health.openSuspects == 0) "没有疑似重复" else "${health.openSuspects} 笔疑似重复等你确认")
    }
    return list
}

@Composable
fun CaptureHealthCard(
    listener: Boolean,
    accessibility: Boolean,
    keepAlive: Boolean,
    onOpenReview: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    var health by remember { mutableStateOf<Repo.CaptureHealth?>(null) }
    var battery by remember { mutableStateOf(isBatteryUnrestricted(ctx)) }
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        battery = isBatteryUnrestricted(ctx)
        tick++
    }
    LaunchedEffect(tick) { health = runCatching { Repo(ctx).captureHealth() }.getOrNull() }
    val checks = healthChecks(listener, accessibility, keepAlive, battery, health, System.currentTimeMillis())
    val problems = checks.count { !it.ok }

    Card(
        modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
        shape = RoundedCornerShape(UiRadius.card),
        colors = CardDefaults.cardColors(containerColor = AppColor.surface),
        border = BorderStroke(UiSize.cardOutline,
            if (problems == 0) AppColor.line.copy(alpha = 0.78f) else AppColor.expense.copy(alpha = 0.5f)),
    ) {
        Column(Modifier.padding(UiSpace.s16)) {
            Row(Modifier.fillMaxWidth()) {
                Text("自动记账健康检查", fontSize = UiType.body, fontWeight = FontWeight.Medium, color = AppColor.ink)
                Spacer(Modifier.weight(1f))
                Text(if (problems == 0) "正常" else "$problems 项需要处理", fontSize = UiType.supporting,
                    fontWeight = FontWeight.SemiBold, color = if (problems == 0) AppColor.income else AppColor.expense)
            }
            Spacer(Modifier.height(UiSpace.s8))
            checks.forEach { c ->
                Row(Modifier.fillMaxWidth().padding(vertical = UiSpace.s4)) {
                    Text(if (c.ok) "✓" else "!", fontSize = UiType.supporting, fontWeight = FontWeight.Bold,
                        color = if (c.ok) AppColor.income else AppColor.expense, modifier = Modifier.width(UiSpace.s16))
                    Text(c.label, fontSize = UiType.supporting, color = AppColor.ink, modifier = Modifier.width(HEALTH_LABEL_WIDTH))
                    Text(c.detail, fontSize = UiType.supporting,
                        color = if (c.ok) AppColor.inkSoft else AppColor.expense, modifier = Modifier.weight(1f))
                }
            }
            if ((health?.openSuspects ?: 0) > 0) {
                Spacer(Modifier.height(UiSpace.s8))
                Button(onClick = onOpenReview, modifier = Modifier.heightIn(min = UiSize.touchTarget),
                    colors = ButtonDefaults.buttonColors(containerColor = AppColor.accentDeep)) {
                    Text("去确认", fontSize = UiType.supporting)
                }
            } else {
                TextButton(onClick = onOpenReview, modifier = Modifier.heightIn(min = UiSize.touchTarget)) {
                    Text("查看自动合并记录", fontSize = UiType.supporting, color = AppColor.accentDeep)
                }
            }
        }
    }
}

private val HEALTH_LABEL_WIDTH = 112.dp

private fun isBatteryUnrestricted(ctx: Context): Boolean = runCatching {
    ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) ?: true
}.getOrDefault(true)
