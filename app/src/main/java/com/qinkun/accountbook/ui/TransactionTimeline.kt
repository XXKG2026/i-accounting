package com.qinkun.accountbook.ui

import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TxType
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 仅整理已经查询到的流水，不改变数据库查询范围和记账数据。 */
internal data class TransactionDayGroup(val dayStart: Long, val transactions: List<Transaction>) {
    val netCents: Long = transactions.sumOf {
        if (it.type == TxType.INCOME) it.amountCents else -it.amountCents
    }
}

internal fun groupTransactionDays(
    transactions: List<Transaction>,
    timeZone: TimeZone = TimeZone.getDefault(),
): List<TransactionDayGroup> {
    val calendar = Calendar.getInstance(timeZone)
    return transactions.sortedByDescending { it.occurredAt }
        .groupBy { calendar.localDayStart(it.occurredAt) }
        .map { (day, rows) -> TransactionDayGroup(day, rows) }
}

internal fun transactionDayLabel(
    timestamp: Long,
    now: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault(),
): String {
    val calendar = Calendar.getInstance(timeZone)
    val today = calendar.localDayStart(now)
    val currentYear = calendar.get(Calendar.YEAR)
    calendar.add(Calendar.DAY_OF_YEAR, -1)
    val yesterday = calendar.timeInMillis
    val day = calendar.localDayStart(timestamp)
    return when (day) {
        today -> "今天"
        yesterday -> "昨天"
        else -> SimpleDateFormat(
            if (calendar.get(Calendar.YEAR) == currentYear) "M月d日" else "yyyy年M月d日",
            Locale.CHINA,
        ).apply { this.timeZone = timeZone }.format(Date(day))
    }
}

private fun Calendar.localDayStart(timestamp: Long): Long {
    timeInMillis = timestamp
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
    return timeInMillis
}
