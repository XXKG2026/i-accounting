package com.qinkun.accountbook

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.qinkun.accountbook.ui.DetailScreen
import com.qinkun.accountbook.ui.HomeScreen
import com.qinkun.accountbook.ui.SettingsScreen
import com.qinkun.accountbook.ui.StatsScreen
import com.qinkun.accountbook.ui.AppTheme
import com.qinkun.accountbook.ui.UiMotion
import com.qinkun.accountbook.ui.LocalUiAnimationsEnabled
import com.qinkun.accountbook.ui.rememberUiAnimationsEnabled

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    /** 是不是要自动弹出「记一笔」—— 由付款提醒通知点进来时为 true */
    private val openAdd = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppContextHolder.init(application)
        logAppStart()
        com.qinkun.accountbook.service.KeepAlive.restoreIfNeeded(this)
        com.qinkun.accountbook.service.PaymentWatcher.restorePending(this)
        openAdd.value = intent?.getBooleanExtra(EXTRA_OPEN_ADD, false) ?: false
        setContent {
            AppTheme {
                AppRoot(vm, openAdd)
            }
        }
    }

    /** 启动打点 + 顺手清理 7 天前的操作日志；任何失败都不影响启动 */
    private fun logAppStart() {
        val repo = com.qinkun.accountbook.data.Repo(this)
        val version = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "?"
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            repo.opLog.record(
                com.qinkun.accountbook.data.OperationLevel.INFO,
                com.qinkun.accountbook.data.OperationModule.APP,
                com.qinkun.accountbook.data.OpEvent.APP_START,
                com.qinkun.accountbook.data.OperationResult.SUCCESS,
                detail = mapOf("version" to version),
            )
            runCatching { repo.pruneOperationLogs(7) }
        }
    }

    override fun onResume() {
        super.onResume()
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                com.qinkun.accountbook.data.Repo(this@MainActivity).opLog.record(
                    com.qinkun.accountbook.data.OperationLevel.INFO,
                    com.qinkun.accountbook.data.OperationModule.APP,
                    com.qinkun.accountbook.data.OpEvent.APP_FOREGROUND,
                    com.qinkun.accountbook.data.OperationResult.SUCCESS,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_OPEN_ADD, false)) openAdd.value = true
    }

    companion object {
        const val EXTRA_OPEN_ADD = "extra_open_add"
    }
}

private data class Tab(val label: String, val icon: ImageVector)

@Composable
fun AppRoot(vm: MainViewModel, openAdd: MutableState<Boolean> = mutableStateOf(false)) {
    // 顺序即使用频率：先看今天，再翻流水，最后才是统计和设置
    val tabs = listOf(
        Tab("首页", Icons.Filled.Home),
        Tab("明细", Icons.AutoMirrored.Filled.List),
        Tab("统计", Icons.Filled.PieChart),
        Tab("设置", Icons.Filled.Settings),
    )
    var idx by remember { mutableIntStateOf(0) }
    val motionEnabled = rememberUiAnimationsEnabled()
    val openManualEntry = {
        idx = 0
        openAdd.value = true
    }
    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, t ->
                    NavigationBarItem(
                        selected = idx == i,
                        onClick = { idx = i },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label) },
                    )
                }
            }
        }
    ) { pad ->
        val m = Modifier.padding(pad)
        val renderTab: @Composable (Int) -> Unit = { tabIndex ->
            when (tabIndex) {
                0 -> HomeScreen(vm, m, openAdd)
                1 -> DetailScreen(vm, m, onAddClick = openManualEntry)
                2 -> StatsScreen(vm, m, onAddClick = openManualEntry)
                else -> SettingsScreen(m)
            }
        }
        CompositionLocalProvider(LocalUiAnimationsEnabled provides motionEnabled) {
            if (motionEnabled) {
                AnimatedContent(
                    targetState = idx,
                    transitionSpec = {
                        (fadeIn(tween(UiMotion.pageDurationMillis)) +
                            slideInVertically(tween(UiMotion.pageDurationMillis)) { it / 40 }) togetherWith
                            (fadeOut(tween(UiMotion.pageDurationMillis)) +
                                slideOutVertically(tween(UiMotion.pageDurationMillis)) { -it / 48 })
                    },
                    label = "页面切换",
                ) { tabIndex -> renderTab(tabIndex) }
            } else {
                renderTab(idx)
            }
        }
    }
}
