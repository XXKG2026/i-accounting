package com.qinkun.accountbook

import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.room.Room
import com.qinkun.accountbook.data.AppDatabase
import com.qinkun.accountbook.data.CaptureChannel
import com.qinkun.accountbook.data.TwinRules
import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.service.PaymentAccessibilityService
import com.qinkun.accountbook.service.TransactionParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * v4.9.1 端到端付款模拟：**无障碍服务真跑** + **通知解析真跑**，两条通道都进真 DAO。
 *
 * 与 [V491PaymentSimulationTest]（解析器 + DAO）的区别：这里付款页这一侧走的是
 * 真正的 [PaymentAccessibilityService]——合成 AccessibilityWindowInfo 窗口树 + 真实事件回调，
 * 所以会话层（PaymentCaptureSession 的重扫/占位处理）也一起被验证。
 *
 * 不依赖真机、不依赖真实下单。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class V491EndToEndPaymentTest {
    private lateinit var db: AppDatabase
    private lateinit var service: PaymentAccessibilityService
    private lateinit var work: CoroutineScope
    private val singleton = AppDatabase::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }

    private val pkg = "com.sankuai.meituan"
    private val tPage = 1_797_220_942_532L

    private val notifyTitle = "美团"
    private val notifyTexts = listOf("您已成功付款41.33元", "您的美团订单已支付成功，点击查看详情>")
    private val pageNodes = listOf("支付成功", "¥41.33", "支付方式", "招商银行信用卡(7161)", "头像", "完成")

    @Before fun setup() {
        check(singleton.get(null) == null)
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java).build()
        singleton.set(null, db)
        service = Robolectric.buildService(PaymentAccessibilityService::class.java).create().get()
        work = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        PaymentAccessibilityService::class.java.getDeclaredField("scope").apply { isAccessible = true }.set(service, work)
    }

    @After fun teardown() {
        service.onDestroy()
        singleton.set(null, null)
        db.close()
    }

    // ------------------------------------------------ 无障碍付款页：真窗口 + 真事件

    private fun showPage(nodes: List<String>, state: Boolean = true) {
        val root = AccessibilityNodeInfo.obtain().apply {
            packageName = pkg
            isVisibleToUser = true
        }
        nodes.forEach { value ->
            val child = AccessibilityNodeInfo.obtain().apply {
                packageName = pkg; text = value; isVisibleToUser = true
            }
            shadowOf(root).addChild(child)
        }
        val window = AccessibilityWindowInfo.obtain().apply { }
        shadowOf(window).setRoot(root)
        shadowOf(window).setActive(true)
        shadowOf(window).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
        shadowOf(service).setWindows(listOf(window))
        val event = AccessibilityEvent.obtain(
            if (state) AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED else AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        )
        event.packageName = pkg
        service.onAccessibilityEvent(event)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(450))
    }

    // ------------------------------------------------------ 通知：真解析器 + 真 DAO

    private suspend fun feedNotification(at: Long, slot: Int = 1): Boolean {
        val parsed = TransactionParser.parse(pkg, notifyTitle, notifyTexts)
        assertNotNull("美团通知应被解析", parsed)
        val tx = Transaction(
            amountCents = parsed!!.amountCents,
            type = parsed.type,
            category = "餐饮",
            merchant = parsed.merchant,
            sourceApp = parsed.sourceApp,
            note = parsed.note,
            occurredAt = at,
            rawText = parsed.rawText,
        )
        val outcome = db.txDao().insertIfNewOutcome(
            tx,
            eventId = "notification:$pkg:0|$pkg|$slot|uid|null:$at",
            orderKeys = TwinRules.orderKeys(tx),
            sourceKind = CaptureChannel.GENERIC_NOTIFICATION,
            now = at,
        )
        return outcome.inserted
    }

    private fun finishWrites() = runBlocking {
        withTimeout(10_000) {
            while (work.coroutineContext[Job]!!.children.any()) {
                work.coroutineContext[Job]!!.children.toList().joinAll()
            }
        }
    }

    private fun count(): Int = runBlocking { db.txDao().allOnce().size }

    // ------------------------------------------------------------------ 场景

    /** 付款页先到、通知后到：只留一条 */
    @Test fun pageThenNotification_oneRow() {
        showPage(pageNodes); finishWrites()
        assertEquals(1, count())
        val inserted = runBlocking { feedNotification(System.currentTimeMillis()) }
        assertFalse("后到的通知应并入付款页那条", inserted)
        assertEquals(1, count())
        assertEquals(4133, runBlocking { db.txDao().allOnce() }.single().amountCents)
    }

    /** 通知先到、付款页后到：只留一条 */
    @Test fun notificationThenPage_oneRow() {
        val inserted = runBlocking { feedNotification(System.currentTimeMillis()) }
        assertTrue(inserted)
        assertEquals(1, count())
        showPage(pageNodes); finishWrites()
        assertEquals("付款页补采不该新增", 1, count())
    }

    /** 事故原样：付款页首采金额未出 → 通知 → 付款页完整，最终一条 */
    @Test fun incidentTimeline_oneRow() {
        // 首采：只有支付方式和卡号，没有金额 → 不该入库
        showPage(listOf("支付成功", "支付方式", "招商银行信用卡(7161)")); finishWrites()
        assertEquals(0, count())

        assertTrue(runBlocking { feedNotification(System.currentTimeMillis()) })
        assertEquals(1, count())

        showPage(pageNodes); finishWrites()
        assertEquals("完整补采必须并入", 1, count())
        assertEquals(4133, runBlocking { db.txDao().allOnce() }.single().amountCents)
    }

    /** 反例：付款页两次真实付款（换页、同额）各自成活 */
    @Test fun twoRealPagePayments_staySeparate() {
        showPage(pageNodes); finishWrites()
        showPage(listOf("首页", "搜索"), state = true); finishWrites()
        showPage(pageNodes + "第二单", state = true); finishWrites()
        assertEquals(2, count())
    }
}
