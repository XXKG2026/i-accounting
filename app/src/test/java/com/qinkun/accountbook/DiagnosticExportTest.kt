package com.qinkun.accountbook

import com.qinkun.accountbook.data.AppOperationLog
import com.qinkun.accountbook.data.CaptureLog
import com.qinkun.accountbook.data.DiagnosticExport
import com.qinkun.accountbook.data.Repo
import org.junit.Assert.*
import org.junit.Test

class DiagnosticExportTest {

    private fun log(id: Long, level: String = "INFO", detail: String = """{"a":1}""") = AppOperationLog(
        id = id, at = 1_700_000_000_000 + id, level = level, module = "NOTIFY",
        event = "NOTIFICATION_RECEIVED", result = "SUCCESS", transactionId = id,
        eventDigest = "0123456789abcdef", detail = detail, exception = null,
    )

    @Test fun operationCsvHasHeaderAndOneRowPerLog() {
        val csv = DiagnosticExport.operationLogsCsv(listOf(log(1), log(2, level = "ERROR")))
        val lines = csv.trim().split("\r\n")
        assertEquals(3, lines.size)
        assertEquals("时间,级别,模块,事件,结果,账目ID,事件摘要,详情,异常", lines[0])
        assertTrue(lines[1].contains("INFO"))
        assertTrue(lines[2].contains("ERROR"))
    }

    @Test fun exportMasksSecretsAndCapsFields() {
        val csv = DiagnosticExport.operationLogsCsv(listOf(
            log(1, detail = """{"phone":"13800138000"}"""),
            log(2, detail = "乙".repeat(5_000)),
        ))
        assertFalse(csv.contains("13800138000"))
        assertTrue(csv.lines().maxOf { it.length } < 5_000)
    }

    @Test fun captureCsvCarriesResultAndAmount() {
        val csv = DiagnosticExport.captureLogsCsv(listOf(
            CaptureLog(at = 1_700_000_000_000, sourceApp = "支付宝", title = "交易提醒",
                text = "合成文本", success = true, reason = "支出 ¥28.00", amountCents = 2800),
        ))
        val lines = csv.trim().split("\r\n")
        assertEquals("时间,来源,标题,结果,原因,金额分,文本", lines[0])
        assertTrue(lines[1].contains("已记账"))
        assertTrue(lines[1].contains("2800"))
    }

    @Test fun healthJsonContainsCountsAndNulls() {
        val json = DiagnosticExport.healthJson(
            Repo.CaptureHealth(lastNotificationAt = null, lastPageAt = 5, lastRecordedAt = 6,
                recorded7d = 3, skipped7d = 4, openSuspects = 2)
        )
        assertTrue(json.contains("\"lastNotificationAt\":null"))
        assertTrue(json.contains("\"recorded7d\":3"))
        assertTrue(json.contains("\"openSuspects\":2"))
    }

    @Test fun appInfoJsonEscapesAndReportsVersion() {
        val json = DiagnosticExport.appInfoJson("4.7\"beta", 44, 5, 1_700_000_000_000)
        assertTrue(json.contains("\"versionCode\":44"))
        assertTrue(json.contains("\"dbVersion\":5"))
        assertFalse(json.contains("4.7\"beta"))
    }

    @Test fun diagnosticPackageCarriesNoLedgerColumns() {
        // 「不含账本」用内容保证：四份诊断产物里都不能出现账本的商户/备注列
        val artifacts = listOf(
            DiagnosticExport.operationLogsCsv(listOf(log(1))),
            DiagnosticExport.captureLogsCsv(emptyList()),
            DiagnosticExport.healthJson(Repo.CaptureHealth(null, null, null, 0, 0, 0)),
            DiagnosticExport.appInfoJson("4.7", 44, 5, 1),
        )
        val ledgerOnly = listOf("商户", "备注", "分类", "sourceApp,\"merchant\"")
        artifacts.forEach { text -> ledgerOnly.forEach { assertFalse(text, text.contains(it)) } }
    }
}
