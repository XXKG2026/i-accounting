package com.qinkun.accountbook.data

import org.json.JSONObject
import java.net.URL
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

internal class SyncFailure(val hint: String) : Exception(hint)

internal class GitHubSync(
    private val token: String,
    private val request: (String, String, JSONObject?) -> Response = ::githubRequest,
) {
    class Response(val status: Int, val body: String = "") {
        fun requireSuccess(): JSONObject {
            if (status == 200 || status == 201) return JSONObject(body)
            val hint = when (status) {
                401 -> "Token 无效或已过期，请重新填写"
                403 -> "访问被拒绝，请检查仓库授权、Contents 读写权限或请求限额"
                404 -> "找不到仓库或无权访问，请检查仓库名和 Token 授权范围"
                409 -> "提交冲突，请核对远端文件后重新同步"
                413 -> "账目文件过大，GitHub 拒绝上传"
                422 -> "提交未通过校验，请检查默认分支保护规则和文件状态"
                429 -> "请求过于频繁，请稍后重试"
                in 300..399 -> "仓库地址发生跳转，请确认最新仓库名"
                in 500..599 -> "GitHub 服务暂时不可用，请稍后重试"
                else -> "GitHub 请求失败，请检查网络和仓库设置"
            }
            throw SyncFailure("$hint (HTTP $status)")
        }
    }

    fun upload(repo: String, rows: List<Transaction>) {
        validate(repo, token)
        val metadata = request(repo, token, null).requireSuccess()
        if (metadata.opt("private") != true || metadata.optString("visibility") != "private") {
            throw SyncFailure("仅允许同步到私有仓库，请检查仓库可见性")
        }
        val path = "$repo/contents/data/transactions.json"
        val file = request(path, token, null)
        val sha = if (file.status == 404) null else {
            file.requireSuccess().optString("sha").takeIf { it.isNotBlank() && it != "null" }
                ?: throw SyncFailure("无法读取原文件 SHA，已停止覆盖")
        }
        val json = rows.joinToString(prefix = "[", postfix = "]", separator = ",") { t ->
            JSONObject().put("id", t.id).put("amountCents", t.amountCents).put("type", t.type.name)
                .put("category", t.category).put("merchant", t.merchant).put("sourceApp", t.sourceApp)
                .put("note", t.note).put("occurredAt", t.occurredAt).put("createdAt", t.createdAt)
                .toString()
        }
        val payload = JSONObject().put("message", "同步 i记账流水")
            .put("content", Base64.getEncoder().encodeToString(json.toByteArray()))
        if (sha != null) payload.put("sha", sha)
        request(path, token, payload).requireSuccess()
    }

    companion object {
        fun validate(repo: String, token: String) {
            if (!repo.matches(Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+")) || repo.substringAfter('/') in listOf(".", "..")) {
                throw SyncFailure("请按 所有者/仓库名 填写，例如 alice/ledger")
            }
            if (token.isBlank() || token.any { it !in '!'..'~' }) throw SyncFailure("请填写有效的 GitHub Token，不能包含空格或换行")
        }
    }
}

private fun githubRequest(path: String, token: String, payload: JSONObject?): GitHubSync.Response {
    val connection = URL("https://api.github.com/repos/$path").openConnection() as HttpsURLConnection
    try {
        with(connection) {
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "i-accounting-android")
            setRequestProperty("Authorization", "Bearer $token")
            if (payload != null) {
                requestMethod = "PUT"
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val bytes = payload.toString().toByteArray()
                setFixedLengthStreamingMode(bytes.size)
                outputStream.use { it.write(bytes) }
            }
            val status = responseCode
            // Never surface response bodies or request headers in errors.
            val body = if (status == 200 || status == 201) inputStream.bufferedReader().use { it.readText() }
                else { errorStream?.close(); "" }
            return GitHubSync.Response(status, body)
        }
    } finally {
        connection.disconnect()
    }
}
