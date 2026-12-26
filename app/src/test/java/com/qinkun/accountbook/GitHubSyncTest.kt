package com.qinkun.accountbook

import com.qinkun.accountbook.data.GitHubSync
import com.qinkun.accountbook.data.GitHubSync.Response
import com.qinkun.accountbook.data.SyncFailure
import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TxType
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class GitHubSyncTest {
    private val repo = "owner/ledger"
    private val file = "$repo/contents/data/transactions.json"
    private val metadata = Response(200, """{"private":true,"visibility":"private"}""")
    private val calls = mutableListOf<Pair<String, JSONObject?>>()

    private fun client(vararg responses: Response) = GitHubSync("test-token") { path, token, body ->
        assertEquals("test-token", token)
        calls.add(path to body)
        responses[calls.lastIndex]
    }

    private fun decoded(payload: JSONObject) = String(Base64.getDecoder().decode(payload.getString("content")), Charsets.UTF_8)

    @Test fun createsAllRowsOnFile404() {
        val first = Transaction(1, 123, TxType.EXPENSE, "日用", "小店", "微信", "第一行\n第二行", 100, "敏感原文", 101)
        client(metadata, Response(404), Response(201, "{}")).upload(repo, listOf(first, first.copy(id = 2, type = TxType.INCOME)))
        assertEquals(listOf(repo, file, file), calls.map { it.first })
        assertTrue(calls.take(2).all { it.second == null })
        val payload = calls.last().second!!
        assertFalse(payload.has("sha"))
        val text = decoded(payload)
        assertFalse(text.contains("敏感原文") || text.contains("test-token"))
        val rows = JSONArray(text)
        assertEquals(2, rows.length())
        assertEquals(123L, rows.getJSONObject(0).getLong("amountCents"))
        assertEquals(first.note, rows.getJSONObject(0).getString("note"))
        assertEquals("INCOME", rows.getJSONObject(1).getString("type"))
    }

    @Test fun updatesWithCurrentSha() {
        client(metadata, Response(200, """{"sha":"abc"}"""), Response(200, "{}")).upload(repo, emptyList())
        assertEquals("abc", calls.last().second!!.getString("sha"))
        assertEquals("[]", decoded(calls.last().second!!))
    }

    @Test fun rejectsPublicOrUnknownRepository() {
        for (response in listOf(Response(200, """{"private":false,"visibility":"public"}"""), Response(200, "{}"), Response(404), Response(401))) {
            calls.clear()
            assertThrows(SyncFailure::class.java) { client(response).upload(repo, emptyList()) }
            assertEquals(1, calls.size)
        }
    }

    @Test fun stopsOnMissingShaOrForbiddenRead() {
        for (response in listOf(Response(200, "{}"), Response(403))) {
            calls.clear()
            assertThrows(SyncFailure::class.java) { client(metadata, response).upload(repo, emptyList()) }
            assertEquals(2, calls.size)
        }
    }

    @Test fun invalidConfigurationNeverConnects() {
        assertThrows(SyncFailure::class.java) { client().upload("owner/..", emptyList()) }
        assertThrows(SyncFailure::class.java) { GitHubSync.validate(repo, "") }
        assertTrue(calls.isEmpty())
    }

    @Test fun conflictDoesNotRetryOrExposeServerBody() {
        val error = assertThrows(SyncFailure::class.java) {
            client(metadata, Response(404), Response(409, "test-token")).upload(repo, emptyList())
        }
        assertTrue(error.hint.contains("409"))
        assertFalse(error.hint.contains("test-token"))
        assertEquals(3, calls.size)
    }
}
