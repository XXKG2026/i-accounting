package com.qinkun.accountbook.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import com.qinkun.accountbook.PeriodState
import com.qinkun.accountbook.data.Period

/** 同一条轴上完成周期选择、区间翻页和返回今天；窄屏/大字体使用周期菜单。 */
@Composable
internal fun PeriodNavigator(
    state: PeriodState,
    title: String,
    onPeriod: (Period) -> Unit,
    onShift: (Int) -> Unit,
    onToday: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = UiSpace.s8, vertical = UiSpace.s4)) {
        val compact = maxWidth < UiSize.periodHeaderMinWidth || fontScale > 1.2f
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (compact) {
                var expanded by remember { mutableStateOf(false) }
                Box {
                    TextButton(
                        onClick = { expanded = true },
                        modifier = Modifier.heightIn(min = UiSize.touchTarget),
                    ) {
                        Text(state.period.label, fontSize = UiType.body)
                        Icon(Icons.Filled.ExpandMore, contentDescription = "选择周期")
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        Period.entries.forEach { period ->
                            DropdownMenuItem(
                                text = { Text(period.label, fontSize = UiType.body) },
                                modifier = Modifier.heightIn(min = UiSize.touchTarget),
                                onClick = {
                                    expanded = false
                                    onPeriod(period)
                                },
                            )
                        }
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(UiRadius.control),
                    color = AppColor.accentSoft,
                    border = BorderStroke(UiSize.cardOutline, AppColor.line),
                ) {
                    Row {
                        Period.entries.forEach { period ->
                            val active = state.period == period
                            Box(
                                Modifier.size(UiSize.touchTarget)
                                    .clip(RoundedCornerShape(UiRadius.control))
                                    .background(if (active) AppColor.surface else Color.Transparent)
                                    .selectable(selected = active, role = Role.Tab, onClick = { onPeriod(period) }),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    period.label,
                                    fontSize = UiType.supporting,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (active) AppColor.accentDeep else AppColor.inkSoft,
                                )
                            }
                        }
                    }
                }
            }
            IconButton(onClick = { onShift(-1) }, modifier = Modifier.size(UiSize.touchTarget)) {
                Icon(Icons.Filled.ChevronLeft, "上一期", tint = AppColor.inkSoft)
            }
            TextButton(
                onClick = onToday,
                modifier = Modifier.weight(1f).heightIn(min = UiSize.touchTarget)
                    .semantics { contentDescription = "$title，点按回到今天" },
                contentPadding = PaddingValues(),
            ) {
                Text(
                    compactPeriodTitle(state.period, title),
                    fontSize = UiType.supporting,
                    fontWeight = FontWeight.SemiBold,
                    color = AppColor.ink,
                    style = UiTextStyle.tabularNumbers,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                )
            }
            IconButton(onClick = { onShift(1) }, modifier = Modifier.size(UiSize.touchTarget)) {
                Icon(Icons.Filled.ChevronRight, "下一期", tint = AppColor.inkSoft)
            }
        }
    }
}

private fun compactPeriodTitle(period: Period, title: String): String {
    val dates = Regex("(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*日")
        .findAll(title).map { it.groupValues[1] to it.groupValues[2] }.toList()
    return when (period) {
        Period.DAY -> {
            val year = Regex("(\\d{4})\\s*年").find(title)?.groupValues?.get(1)
            val date = dates.firstOrNull()
            if (year != null && date != null) "$year/${date.first}/${date.second}" else title
        }
        Period.WEEK -> if (dates.size >= 2) {
            val (month, day) = dates[0]
            val (endMonth, endDay) = dates[1]
            if (month == endMonth) "$month/$day–$endDay" else "$month/$day–$endMonth/$endDay"
        } else title
        Period.MONTH -> title.replace(Regex("\\s+"), "").replace("年", "/").replace("月", "")
        Period.YEAR -> title.replace(Regex("\\s+"), "")
    }
}
