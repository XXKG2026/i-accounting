package com.qinkun.accountbook

import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TxType
import com.qinkun.accountbook.ui.groupTransactionDays
import com.qinkun.accountbook.ui.transactionDayLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class TransactionTimelineTest {
    private val shanghai = TimeZone.getTimeZone("Asia/Shanghai")

    @Test
    fun midnight_separates_days_and_keeps_newest_first() {
        val older = tx(1, "2026-12-02 23:59", 300, TxType.EXPENSE)
        val newer = tx(2, "2026-12-03 00:01", 500, TxType.INCOME)
        val groups = groupTransactionDays(listOf(older, newer), shanghai)
        assertEquals(2, groups.size)
        assertEquals(listOf(2L), groups[0].transactions.map { it.id })
        assertEquals(listOf(1L), groups[1].transactions.map { it.id })
        assertTrue(groups[0].dayStart > groups[1].dayStart)
    }

    @Test
    fun daily_net_is_income_minus_expense_without_losing_rows() {
        val rows = listOf(
            tx(1, "2026-12-03 10:00", 1200, TxType.INCOME),
            tx(2, "2026-12-03 11:00", 450, TxType.EXPENSE),
            tx(3, "2026-12-03 12:00", 800, TxType.EXPENSE),
        )
        val group = groupTransactionDays(rows, shanghai).single()
        assertEquals(-50L, group.netCents)
        assertEquals(listOf(3L, 2L, 1L), group.transactions.map { it.id })
        assertTrue(groupTransactionDays(emptyList(), shanghai).isEmpty())
    }

    @Test
    fun yesterday_uses_calendar_day_across_daylight_saving_change() {
        val zone = TimeZone.getTimeZone("America/Los_Angeles")
        val now = instant("2026-03-09 00:30", zone)
        assertEquals("昨天", transactionDayLabel(instant("2026-03-08 12:00", zone), now, zone))
        assertEquals("今天", transactionDayLabel(instant("2026-03-09 00:00", zone), now, zone))
    }

    @Test
    fun older_year_is_explicit_in_date_label() {
        assertEquals(
            "2025年12月3日",
            transactionDayLabel(instant("2025-12-03 12:00", shanghai), instant("2026-12-03 12:00", shanghai), shanghai),
        )
    }

    private fun tx(id: Long, at: String, cents: Long, type: TxType) = Transaction(
        id = id, occurredAt = instant(at, shanghai), amountCents = cents, type = type,
    )

    private fun instant(value: String, zone: TimeZone): Long =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).apply { timeZone = zone }.parse(value)!!.time
}
