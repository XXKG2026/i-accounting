package com.qinkun.accountbook

import android.content.Context
import android.net.Uri
import androidx.room.Room
import com.qinkun.accountbook.data.AppDatabase
import com.qinkun.accountbook.data.Backup
import com.qinkun.accountbook.data.CsvCodec
import com.qinkun.accountbook.data.TxType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Run the real file import entry points with synthetic files and an in-memory Room DB. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
abstract class BackupImportCorrectnessTest {
    @get:Rule val files = TemporaryFolder()
    protected lateinit var context: Context
    private lateinit var db: AppDatabase
    private val instanceField = AppDatabase::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }

    @Before fun createIsolatedDatabase() {
        context = RuntimeEnvironment.getApplication()
        check(instanceField.get(null) == null)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        instanceField.set(null, db)
    }

    @After fun closeIsolatedDatabase() {
        instanceField.set(null, null)
        if (::db.isInitialized) db.close()
    }

    protected abstract suspend fun importRows(rows: List<List<String>>): Backup.ImportResult
    protected fun row(direction: String, amount: String = "19.90", merchant: String = "合成商户") =
        listOf("2026-12-10 10:20:30", amount, direction, "其他", merchant)
    protected val header = listOf("时间", "金额", "类型", "分类", "商户")

    @Test fun nonAccountingDirectionDoesNotAffectIncomeOrExpense() = runBlocking {
        val result = importRows(listOf(row("不计收支")))
        assertEquals(0, result.added)
        assertEquals(1, result.skipped)
        assertEquals(0, result.failed)
        assertTrue(db.txDao().allOnce().isEmpty())
        assertTrue(result.message.contains("不计收支"))
    }

    @Test fun unknownDirectionContainingIncomeCharacterIsRejected() = runBlocking {
        val result = importRows(listOf(row("待确认收入")))
        assertEquals(0, result.added)
        assertEquals(1, result.failed)
        assertTrue(db.txDao().allOnce().isEmpty())
    }

    @Test fun blankDirectionIsRejectedRatherThanGuessed() = runBlocking {
        val result = importRows(listOf(row("")))
        assertEquals(0, result.added)
        assertEquals(1, result.failed)
        assertTrue(db.txDao().allOnce().isEmpty())
    }

    @Test fun exactTrimmedDirectionsAreImported() = runBlocking {
        val result = importRows(listOf(row(" 支出 ", "19.90"), row(" 收入 ", "20.00")))
        assertEquals(2, result.added)
        assertEquals(0, result.failed)
        val rows = db.txDao().allOnce().sortedBy { it.amountCents }
        assertEquals(listOf(TxType.EXPENSE, TxType.INCOME), rows.map { it.type })
        assertEquals(listOf(1990L, 2000L), rows.map { it.amountCents })
    }

    @Test fun oppositeDirectionsInSameFileBothSurviveAndReimportAddsNothing() = runBlocking {
        val rows = listOf(row("支出"), row("收入"), row("支出"))
        val first = importRows(rows)
        assertEquals(2, first.added)
        assertEquals(1, first.skipped)
        assertEquals(setOf(TxType.EXPENSE, TxType.INCOME), db.txDao().allOnce().map { it.type }.toSet())
        val second = importRows(rows)
        assertEquals(0, second.added)
        assertEquals(3, second.skipped)
        assertEquals(2, db.txDao().allOnce().size)
    }

    @Test fun existingOppositeDirectionDoesNotHideNewRow() = runBlocking {
        assertEquals(1, importRows(listOf(row("支出"))).added)
        assertEquals(1, importRows(listOf(row("收入"))).added)
        assertEquals(2, db.txDao().allOnce().size)
    }

    @Test fun invalidDateSuffixesAndIncompleteTimesAreRejected() = runBlocking {
        val bad = listOf("2026-12-10垃圾", "2026-12-10 14:", "2026-12-10 14:35:30extra",
            "2026-02-29 10:20:30", "2026-13-01 10:20:30", "2026-12-10 25:01:01")
        val result = importRows(bad.map { row("支出").toMutableList().apply { this[0] = it } })
        assertEquals(0, result.added)
        assertEquals(bad.size, result.failed)
        assertTrue(db.txDao().allOnce().isEmpty())
    }

    @Test fun validDateMinuteSecondAndLeapDayPreserveTheirTime() = runBlocking {
        val values = listOf("2026-12-10", "2026-12-10 14:35", "2026-12-10 14:35:30", "2024-02-29 10:20:30")
        val result = importRows(values.map { row("支出").toMutableList().apply { this[0] = it } })
        assertEquals(4, result.added)
        assertEquals(0, result.failed)
        val expected = listOf(java.time.LocalDateTime.of(2026,12,10,0,0),
            java.time.LocalDateTime.of(2026,12,10,14,35), java.time.LocalDateTime.of(2026,12,10,14,35,30),
            java.time.LocalDateTime.of(2024,2,29,10,20,30))
            .map { it.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }.toSet()
        assertEquals(expected, db.txDao().allOnce().map { it.occurredAt }.toSet())
    }

    @Test fun nonexistentLocalTimeIsRejectedRatherThanShifted() = runBlocking {
        val previousZone = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"))
            val invalid = row("支出").toMutableList().apply { this[0] = "2026-03-08 02:30:00" }
            val result = importRows(listOf(invalid))
            assertEquals(0, result.added)
            assertEquals(1, result.failed)
            assertTrue(db.txDao().allOnce().isEmpty())
        } finally { java.util.TimeZone.setDefault(previousZone) }
    }

    @Test fun unsafeAmountsAreRejectedBeforeDatabaseWrite() = runBlocking {
        val bad = listOf("Infinity", "NaN", "1e100", "1e-100", "92233720368547758.08", "-92233720368547758.08")
        val result = importRows(bad.map { row("收入", it) })
        assertEquals(0, result.added)
        assertEquals(bad.size, result.failed)
        assertTrue(db.txDao().allOnce().isEmpty())
    }
}

class CsvImportCorrectnessTest : BackupImportCorrectnessTest() {
    override suspend fun importRows(rows: List<List<String>>): Backup.ImportResult {
        val input = files.newFile("input-${System.nanoTime()}.csv")
        input.writeText((listOf(header) + rows).joinToString("\n") { row ->
            row.joinToString(",") { CsvCodec.escape(it) }
        })
        return Backup.importCsv(context, Uri.fromFile(input))
    }
}

class XlsxImportCorrectnessTest : BackupImportCorrectnessTest() {
    override suspend fun importRows(rows: List<List<String>>): Backup.ImportResult {
        val input = files.newFile("input-${System.nanoTime()}.xlsx")
        writeXlsx(input, listOf(header) + rows)
        return Backup.importXlsx(context, Uri.fromFile(input))
    }

    private fun writeXlsx(file: File, rows: List<List<String>>) {
        fun xml(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val sheet = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>""")
            rows.forEachIndexed { i, row ->
                append("<row r=\"${i + 1}\">")
                row.forEachIndexed { j, cell ->
                    append("<c r=\"${'A' + j}${i + 1}\" t=\"inlineStr\"><is><t>${xml(cell)}</t></is></c>")
                }
                append("</row>")
            }
            append("</sheetData></worksheet>")
        }
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            it.write(sheet.toByteArray(Charsets.UTF_8))
            it.closeEntry()
        }
    }
}
