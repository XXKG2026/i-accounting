package com.qinkun.accountbook.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 4dp 基础步长的页面间距刻度。 */
object UiSpace {
    val s4 = 4.dp
    val s8 = 8.dp
    val s12 = 12.dp
    val s16 = 16.dp
    val s24 = 24.dp
    val s32 = 32.dp
}

/** 跨页面共用字号；图表刻度等密集辅助信息可单独采用更紧凑字号。 */
object UiType {
    val supporting = 12.sp
    val body = 15.sp
    val heading = 20.sp
    val summaryAmount = 20.sp
    val amount = 28.sp
}

object UiSize {
    val touchTarget = 48.dp
    val snackbarOffset = 72.dp
    val listBottomPadding = 88.dp
}

object UiTextStyle {
    val tabularNumbers = TextStyle(fontFeatureSettings = "tnum")
}

object AppColor {
    val paper = Color(0xFFF7F5F0)
    val surface = Color(0xFFFFFFFF)
    val ink = Color(0xFF1F2022)
    val inkSoft = Color(0xFF5A5D60)
    val line = Color(0xFFE4E1DA)
    val expense = Color(0xFFB83B2B)
    val income = Color(0xFF2E7D5B)
    val accent = Color(0xFF7B9B8E)
    /** v4.0：强调色的浅底，用于选中态、头像底色 */
    val accentSoft = Color(0xFFE3ECE7)
    /** v4.0：概览卡片的深色底 */
    val accentDeep = Color(0xFF4F6F63)

    val palette = listOf(
        Color(0xFF7B9B8E), Color(0xFFB83B2B), Color(0xFFD8A657),
        Color(0xFF6B8E9F), Color(0xFF9E7E9B), Color(0xFF8FA96B),
        Color(0xFFC98B6B), Color(0xFF7A8B99),
    )
}

/**
 * v4.0：统一的 Material3 主题。
 *
 * 以前根本没有套 MaterialTheme —— 各页面自己手写的颜色是纸色+薄荷绿，
 * 但 FilterChip、底栏、对话框按钮用的是 Material 默认紫色，整体看起来像两套 App 拼的。
 */
@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = AppColor.accentDeep,
            onPrimary = Color.White,
            primaryContainer = AppColor.accentSoft,
            onPrimaryContainer = AppColor.ink,
            secondary = AppColor.accent,
            onSecondary = Color.White,
            secondaryContainer = AppColor.accentSoft,
            onSecondaryContainer = AppColor.ink,
            background = AppColor.paper,
            onBackground = AppColor.ink,
            surface = AppColor.surface,
            onSurface = AppColor.ink,
            surfaceVariant = AppColor.paper,
            onSurfaceVariant = AppColor.inkSoft,
            surfaceContainer = AppColor.surface,
            surfaceContainerHigh = AppColor.surface,
            outline = AppColor.line,
            outlineVariant = AppColor.line,
            error = AppColor.expense,
        ),
        content = content,
    )
}

/**
 * 结余的配色：负数（赤字）要一眼看出来。
 *
 * 两处结余在两种底色上，不能共用一个红：
 *   · 统计页概览卡是深绿底（#4F6F63），砖红 #B83B2B 压在上面发暗、看不清，
 *     所以深色底用亮珊瑚红；
 *   · 首页的概览卡是白底，直接用支出的砖红即可。
 */
object BalanceStyle {
    /**
     * 赤字时概览卡的底色：深红。
     *
     * 为什么不把数字改成红字（试过了）：概览卡是深绿底 #4F6F63，
     * 红字压上去对比度只有 2.4~3.3:1，大字门槛 3:1 都勉强，砖红更是 1.02:1 —— 根本看不清。
     * 换成深红底 + 白字是 7.61:1，比正数的 5.55:1 还清楚；而且财务上「赤字」
     * 本来就是整块标红，比换个字色更像那回事。
     */
    val deficitCard = Color(0xFF8C3A2E)

    /** 概览卡底色：正数深绿，赤字深红 */
    fun cardBg(balance: Long): Color =
        if (balance < 0) deficitCard else AppColor.accentDeep

    /** 概览卡上的字：两种底色上白字都够亮（7.61 / 5.55） */
    val onCard: Color = Color.White

    /** 首页概览卡（白底）：正数墨色，赤字砖红（5.68:1） */
    fun onLight(balance: Long): Color =
        if (balance < 0) AppColor.expense else AppColor.ink

    /** 金额文本：负数带减号，正数不带 */
    fun text(cents: Long): String =
        (if (cents < 0) "-" else "") + String.format("%.2f", kotlin.math.abs(cents) / 100.0)
}

/** v4.0：分类的图标（emoji，不引入额外资源）。没收录的分类一律用 📝 */
object CategoryStyle {
    private val EMOJI = mapOf(
        "餐饮" to "🍜", "购物" to "🛍", "交通" to "🚇", "跑腿快递" to "📦",
        "日用" to "🧴", "娱乐" to "🎮", "医疗" to "💊", "住房" to "🏠",
        "通讯" to "📱", "数码" to "💻", "教育" to "📚", "人情" to "🎁",
        "宠物" to "🐾", "经营" to "💼", "转账" to "🔁", "工资" to "💰",
        "红包" to "🧧", "退款" to "↩", "理财" to "📈", "报销" to "🧾", "其他" to "📝",
    )

    fun emoji(category: String): String = EMOJI[category] ?: "📝"

    /** 按列表位置取色：饼图和下面的排行用同一个下标，颜色一一对应 */
    fun colorAt(index: Int): Color = AppColor.palette[index % AppColor.palette.size]
}
