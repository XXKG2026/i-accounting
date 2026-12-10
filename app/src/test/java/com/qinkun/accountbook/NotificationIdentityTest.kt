package com.qinkun.accountbook

import android.app.Notification
import android.os.UserHandle
import android.service.notification.StatusBarNotification
import androidx.room.Room
import com.qinkun.accountbook.data.AppDatabase
import com.qinkun.accountbook.service.NotifyListener
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class NotificationIdentityTest {
    private lateinit var db: AppDatabase
    private lateinit var service: NotifyListener
    private lateinit var work: CoroutineScope
    private val singleton = AppDatabase::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }
    @Before fun setup() {
        check(singleton.get(null) == null)
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        singleton.set(null, db)
        service = Robolectric.buildService(NotifyListener::class.java).create().get()
        work = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        NotifyListener::class.java.getDeclaredField("scope").apply { isAccessible = true }.set(service, work)
    }
    @After fun close() { service.onDestroy(); singleton.set(null, null); db.close() }
    private fun notice(id: Int = 1, at: Long = 1_000_000L): StatusBarNotification {
        val n = Notification.Builder(RuntimeEnvironment.getApplication(), "synthetic")
            .setContentTitle("交易提醒").setContentText("付款成功，付款金额28.00元").build()
        return StatusBarNotification("com.eg.android.AlipayGphone", "com.eg.android.AlipayGphone", id,
            null, 0, 0, 0, n, UserHandle.getUserHandleForUid(0), at)
    }
    private fun finishWrites() = runBlocking {
        withTimeout(10_000) { while (work.coroutineContext[Job]!!.children.any()) work.coroutineContext[Job]!!.children.toList().joinAll() }
    }
    private fun count(): Int = runBlocking { db.txDao().allOnce().size }
    @Test fun replayOfSamePostedEventWritesOnePayment() {
        val event = notice()
        service.onNotificationPosted(event); finishWrites()
        service.onNotificationPosted(event); finishWrites()
        assertEquals(1, count())
    }
    @Test fun separateEventsWithSameTextBothSurvive() {
        service.onNotificationPosted(notice(1)); finishWrites()
        service.onNotificationPosted(notice(2)); finishWrites()
        assertEquals(2, count())
    }
    @Test fun reusedNotificationSlotWithNewPostTimeIsAnotherEvent() {
        service.onNotificationPosted(notice()); finishWrites()
        service.onNotificationPosted(notice(at = 1_001_000L)); finishWrites()
        assertEquals(2, count())
    }
    @Test fun concurrentReplaysWriteOnce() {
        val event = notice()
        repeat(10) { service.onNotificationPosted(event) }
        finishWrites()
        assertEquals(1, count())
    }
}
