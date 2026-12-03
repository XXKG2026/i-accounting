package com.qinkun.accountbook.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

internal val LocalUiAnimationsEnabled = staticCompositionLocalOf { true }

/** 系统开关变化立即生效；回到前台再检查一次，离开组合时注销观察者。 */
@Composable
internal fun rememberUiAnimationsEnabled(): Boolean {
    val resolver = LocalContext.current.contentResolver
    fun enabled() = runCatching {
        Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
    }.getOrDefault(true)
    var motionEnabled by remember(resolver) { mutableStateOf(enabled()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { motionEnabled = enabled() }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { motionEnabled = enabled() }
        }
        val registered = runCatching {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer,
            )
        }.isSuccess
        onDispose {
            if (registered) resolver.unregisterContentObserver(observer)
        }
    }
    return motionEnabled
}
