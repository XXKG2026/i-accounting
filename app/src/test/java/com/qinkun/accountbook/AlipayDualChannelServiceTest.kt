package com.qinkun.accountbook

import android.app.Notification
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.room.Room
import com.qinkun.accountbook.data.AppDatabase
import com.qinkun.accountbook.data.TxType
import com.qinkun.accountbook.service.NotifyListener
import com.qinkun.accountbook.service.PaymentAccessibilityService
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Real notification/accessibility entry points, synthetic windows, isolated real Room. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class AlipayDualChannelServiceTest {
    private lateinit var db: AppDatabase
    private lateinit var notify: NotifyListener
    private lateinit var page: PaymentAccessibilityService
    private lateinit var work: CoroutineScope
    private val pkg = "com.eg.android.AlipayGphone"
    private val singleton = AppDatabase::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }
    @Before fun setup() {
        check(singleton.get(null) == null)
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build()
        singleton.set(null, db)
        notify = Robolectric.buildService(NotifyListener::class.java).create().get()
        page = Robolectric.buildService(PaymentAccessibilityService::class.java).create().get()
        work = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        for (service in listOf(notify, page)) service.javaClass.getDeclaredField("scope")
            .apply { isAccessible = true }.set(service, work)
    }
    @After fun close() { notify.onDestroy(); page.onDestroy(); singleton.set(null, null); db.close() }
    private fun finish() = runBlocking {
        withTimeout(10_000) { while (work.coroutineContext[Job]!!.children.any()) work.coroutineContext[Job]!!.children.toList().joinAll() }
    }
    private fun notice(progress: Boolean = false, id: Int = 1, at: Long = System.currentTimeMillis(), title: String? = null, body: String? = null) {
        val n = Notification.Builder(RuntimeEnvironment.getApplication(), "synthetic")
            .setContentTitle(title ?: if (progress) "自动缴费进度通知" else "交易提醒")
            .setContentText(body ?: if (progress) "扣款成功，金额23.45元" else "你有一笔23.45元的支出").build()
        notify.onNotificationPosted(StatusBarNotification(pkg, pkg, id, null, 0, 0, 0, n,
            UserHandle.getUserHandleForUid(0), at))
        finish()
    }
    private fun show(nodes: List<String> = listOf("付款成功", "¥23.45", "完成")) {
        val root = AccessibilityNodeInfo.obtain().apply { packageName = pkg; isVisibleToUser = true }
        nodes.forEach { value -> shadowOf(root).addChild(AccessibilityNodeInfo.obtain().apply {
            packageName = pkg; text = value; isVisibleToUser = true
        }) }
        val window = AccessibilityWindowInfo.obtain()
        shadowOf(window).setRoot(root); shadowOf(window).setActive(true)
        shadowOf(window).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
        shadowOf(page).setWindows(listOf(window))
        page.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply { packageName = pkg })
        finish()
    }
    private fun expectRows(n: Int) = runBlocking { assertEquals(n, db.txDao().allOnce().size) }
    private fun assertExpense() = runBlocking {
        val row = db.txDao().allOnce().single()
        assertEquals(2345L, row.amountCents)
        assertEquals(TxType.EXPENSE, row.type)
    }
    @Test fun reminderThenResultPageWithinTwoSecondsWritesOnce() {
        notice(at = System.currentTimeMillis() - 1_500); expectRows(1)
        show(); expectRows(1); assertExpense()
    }
    @Test fun resultPageThenReminderWritesOnce() {
        show(); expectRows(1); assertExpense()
        notice(); expectRows(1); assertExpense()
    }
    @Test fun progressThenReminderAt25MillisWritesOnce() {
        val at = System.currentTimeMillis()
        notice(progress = true, at = at); expectRows(1)
        notice(id = 2, at = at + 25); expectRows(1); assertExpense()
    }
    @Test fun reminderThenProgressAt25MillisWritesOnce() {
        val at = System.currentTimeMillis()
        notice(at = at); expectRows(1)
        notice(progress = true, id = 2, at = at + 25); expectRows(1); assertExpense()
    }
}
