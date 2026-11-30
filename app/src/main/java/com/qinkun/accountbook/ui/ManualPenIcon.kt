package com.qinkun.accountbook.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 「手动记账」的专属图标：一支斜放的笔 + 一道账目横线。
 *
 * 为什么自己做而不用 Material 的 Add/Edit：
 * 加号在 FAB 上人人认得，但列表里「手动」这一笔就只剩一个灰文字标签，
 * 和自动采集来的记录放一起看不出这是个手势活。笔 + 横线一眼就是「手写记的」。
 *
 * 全部用 Canvas 画（无图片资源），线宽按尺寸等比缩放，
 * 所以 18dp 的列表小图标和 24dp 的 FAB 大图标都是同一套几何。
 */
@Composable
fun ManualPenIcon(
    size: Dp,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        drawManualPen(tint)
    }
}

/** 画布统一按 100×100 设计，实际尺寸由 Canvas 缩放，线宽一律用比例值。 */
private fun DrawScope.drawManualPen(tint: Color) {
    val s = size.minDimension / 100f
    val w = 11f * s          // 笔杆粗细
    val cap = StrokeCap.Round

    // 笔杆：从左上到右下，右下角收成笔尖
    drawPath(
        path = Path().apply {
            moveTo(26f * s, 58f * s)
            lineTo(58f * s, 24f * s)
            lineTo(74f * s, 40f * s)
            lineTo(42f * s, 74f * s)
            close()
        },
        color = tint,
        style = Stroke(width = w, cap = cap, join = StrokeJoin.Round),
    )

    // 笔尖：实心三角，撑住视觉重心
    drawPath(
        path = Path().apply {
            moveTo(26f * s, 58f * s)
            lineTo(42f * s, 74f * s)
            lineTo(19f * s, 81f * s)
            close()
        },
        color = tint,
    )

    // 账目横线：说明「这是记在账上的」，别看成纯编辑器图标
    drawLine(
        color = tint,
        start = androidx.compose.ui.geometry.Offset(20f * s, 94f * s),
        end = androidx.compose.ui.geometry.Offset(80f * s, 94f * s),
        strokeWidth = w * 0.8f,
        cap = cap,
    )
}
