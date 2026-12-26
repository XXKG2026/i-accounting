@file:Suppress("DEPRECATION") // EncryptedSharedPreferences is required for the GitHub token.

package com.qinkun.accountbook.ui

import android.app.Application
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.qinkun.accountbook.data.GitHubSync
import com.qinkun.accountbook.data.Repo
import com.qinkun.accountbook.data.SyncFailure
import kotlinx.coroutines.*
import org.json.JSONException
import java.io.IOException
import java.net.SocketTimeoutException

class GitHubSyncViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs by lazy {
        val key = MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(app, "github_sync", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
    }

    var repo by mutableStateOf("")
    var token by mutableStateOf("")
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
        private set

    init {
        runTask {
            val saved = withContext(Dispatchers.IO) {
                prefs.getString("repo", "").orEmpty() to prefs.getString("token", "").orEmpty()
            }
            repo = saved.first
            token = saved.second
            ""
        }
    }

    private fun runTask(action: suspend () -> String) {
        if (busy) return
        busy = true
        message = ""
        viewModelScope.launch {
            try {
                message = action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SyncFailure) {
                message = e.hint
            } catch (_: Exception) {
                message = "无法读写加密配置，请检查设备解锁状态和存储空间"
            } finally {
                busy = false
            }
        }
    }

    fun clear() = runTask {
        if (!withContext(Dispatchers.IO) { prefs.edit().clear().commit() }) throw SyncFailure("清除配置失败，请检查存储空间")
        repo = ""
        token = ""
        "已清除本机配置，远端文件仍保留"
    }

    fun valid(): Boolean = try {
        GitHubSync.validate(repo.trim(), token.trim())
        true
    } catch (e: SyncFailure) {
        message = e.hint
        false
    }

    fun sync() = runTask {
        val target = repo.trim()
        val secret = token.trim()
        withContext(Dispatchers.IO) {
            if (!prefs.edit().putString("repo", target).putString("token", secret).commit()) {
                throw SyncFailure("加密配置保存失败，未上传")
            }
            val rows = try {
                Repo(getApplication<Application>()).allOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw SyncFailure("读取本机账目失败，未上传")
            }
            try {
                GitHubSync(secret).upload(target, rows)
                "已同步 ${rows.size} 条账目到 $target"
            } catch (_: SocketTimeoutException) {
                throw SyncFailure("请求超时，请检查远端文件后重试")
            } catch (_: IOException) {
                throw SyncFailure("无法连接 GitHub 或连接中断，请检查网络及远端文件后重试")
            } catch (_: JSONException) {
                throw SyncFailure("GitHub 返回的数据格式异常，请检查目标文件路径")
            }
        }
    }
}

@Composable
internal fun GitHubSyncCard(vm: GitHubSyncViewModel = viewModel()) {
    var confirm by remember { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth().padding(horizontal = UiSpace.s16),
        shape = RoundedCornerShape(UiRadius.card),
        colors = CardDefaults.cardColors(containerColor = AppColor.surface),
        border = BorderStroke(UiSize.cardOutline, AppColor.line.copy(alpha = 0.78f)),
    ) {
        Column(Modifier.padding(UiSpace.s16), verticalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
            Text("同步到 GitHub 私有仓库", fontSize = UiType.body, fontWeight = FontWeight.Medium, color = AppColor.ink)
            Text("仅手动上传。请为目标仓库授予 Token 的 Contents 读写权限。确认后配置会加密保存在本机。",
                fontSize = UiType.supporting, color = AppColor.inkSoft)
            OutlinedTextField(vm.repo, { vm.repo = it }, Modifier.fillMaxWidth(), enabled = !vm.busy,
                singleLine = true, label = { Text("所有者/仓库名") }, placeholder = { Text("alice/ledger") })
            OutlinedTextField(vm.token, { vm.token = it }, Modifier.fillMaxWidth(), enabled = !vm.busy,
                singleLine = true, label = { Text("GitHub Token") }, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            Row(horizontalArrangement = Arrangement.spacedBy(UiSpace.s8)) {
                Button(onClick = { confirm = vm.valid() }, enabled = !vm.busy,
                    colors = ButtonDefaults.buttonColors(containerColor = AppColor.accentDeep)) { Text("立即同步") }
                TextButton(onClick = vm::clear, enabled = !vm.busy) { Text("清除配置") }
            }
            if (vm.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (vm.message.isNotEmpty()) Text(vm.message, fontSize = UiType.supporting, color = AppColor.ink)
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("确认上传全部账目？") },
        text = { Text("将覆盖 " + vm.repo.trim() + " 默认分支中的 data/transactions.json，空账本也会覆盖。\n\n包含金额、时间、分类、商户、来源和备注，不含通知原文。仓库成员可查看明文和提交历史。") },
        confirmButton = { TextButton(onClick = { confirm = false; vm.sync() }) { Text("确认上传") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } },
    )
}
