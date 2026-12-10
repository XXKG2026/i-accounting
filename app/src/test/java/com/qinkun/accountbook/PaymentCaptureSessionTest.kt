package com.qinkun.accountbook

import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.room.Room
import androidx.room.withTransaction
import com.qinkun.accountbook.data.AppDatabase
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
import java.time.Duration

/** Synthetic windows + real service + isolated Room; no device or user data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class PaymentCaptureSessionTest {
    private lateinit var db: AppDatabase
    private lateinit var service: PaymentAccessibilityService
    private lateinit var work: CoroutineScope
    private val singleton = AppDatabase::class.java.getDeclaredField("INSTANCE").apply { isAccessible = true }
    private val pkg = "com.jingdong.app.mall"
    private val receipt = listOf("支付成功", "京东支付¥28.00", "查看订单")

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

    private fun show(nodes: List<String>, app: String = pkg, state: Boolean = false, type: Int? = null, settle: Boolean = true) {
        val root = AccessibilityNodeInfo.obtain().apply {
            packageName = app
            isVisibleToUser = true
            text = nodes.joinToString("\n")
        }
        // Keep individual text nodes so production parser sees a real page layout.
        root.text = null
        nodes.forEach { value ->
            val child = AccessibilityNodeInfo.obtain().apply { packageName = app; text = value; isVisibleToUser = true }
            shadowOf(root).addChild(child)
        }
        val window = AccessibilityWindowInfo.obtain()
        shadowOf(window).setRoot(root)
        shadowOf(window).setActive(true)
        shadowOf(window).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
        shadowOf(service).setWindows(listOf(window))
        val event = AccessibilityEvent.obtain(type ?: if (state) AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED else AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        event.packageName = app
        service.onAccessibilityEvent(event)
        if (settle) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(450))
    }

    private fun finishWrites() = runBlocking {
        withTimeout(10_000) {
            while (work.coroutineContext[Job]!!.children.any()) {
                work.coroutineContext[Job]!!.children.toList().joinAll()
            }
        }
    }
    private fun count(): Int = runBlocking { db.txDao().allOnce().size }

    @Test fun separateSameAmountPlaceholderPaymentsAfterNonResultPageBothSurvive() {
        show(receipt); finishWrites()
        show(listOf("首页", "搜索商品"), state = true)
        show(receipt + "新页面", state = true); finishWrites()
        assertEquals(2, count())
    }

    @Test fun switchingToUnsupportedAppEndsSession() {
        show(receipt); finishWrites()
        show(listOf("桌面"), "synthetic.launcher", state = true)
        show(receipt + "第二笔", state = true); finishWrites()
        assertEquals(2, count())
    }

    @Test fun rejectedNonResultPageEndsSession() {
        show(receipt); finishWrites()
        show(listOf("支付成功", "全部订单", "查看订单"), state = true)
        show(receipt + "第二笔", state = true); finishWrites()
        assertEquals(2, count())
    }

    @Test fun failedInsertCanRetrySamePage() {
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER synthetic_failure BEFORE INSERT ON transactions BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END")
        show(receipt); finishWrites()
        assertEquals(0, count())
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER synthetic_failure")
        show(receipt); finishWrites()
        assertEquals(1, count())
    }

    @Test fun scrollAndMerchantEnrichmentDoNotCreateNewPayment() {
        show(receipt); finishWrites()
        show(listOf("支付成功", "京东支付¥28.00", "合成咖啡店", "查看订单", "推荐商品")); finishWrites()
        assertEquals(1, count())
    }

    @Test fun concurrentRedrawsWriteOneRow() {
        repeat(12) { show(receipt + "推荐位$it") }
        finishWrites()
        assertEquals(1, count())
    }

    @Test fun nonResultBoundaryIsNotLostInsideDebounce() {
        show(receipt); finishWrites()
        show(listOf("首页"), state = true, settle = false)
        show(receipt, state = true); finishWrites()
        assertEquals(2, count())
    }
    @Test fun scrollingSuccessHeaderOutOfViewAndBackDoesNotRebook() {
        show(receipt); finishWrites()
        show(listOf("推荐商品", "合成卡片"), type = AccessibilityEvent.TYPE_VIEW_SCROLLED)
        show(listOf("推荐商品", "合成卡片加载完成"))
        show(receipt + "推荐位改变", type = AccessibilityEvent.TYPE_VIEW_SCROLLED); finishWrites()
        assertEquals(1, count())
    }

    @Test fun navigationAfterScrollingStillEndsTheOldPage() {
        show(receipt); finishWrites()
        show(listOf("推荐商品"), type = AccessibilityEvent.TYPE_VIEW_SCROLLED)
        show(listOf("首页"), type = AccessibilityEvent.TYPE_VIEW_CLICKED)
        show(listOf("搜索商品"))
        show(receipt + "第二笔"); finishWrites()
        assertEquals(2, count())
    }

    @Test fun logFailureAfterCommitDoesNotReopenPaymentSession() {
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER synthetic_log_failure BEFORE INSERT ON capture_logs BEGIN SELECT RAISE(ABORT, 'synthetic failure'); END")
        show(receipt); finishWrites()
        assertEquals(1, count())
        show(receipt + "重绘"); finishWrites()
        assertEquals(1, count())
    }

    @Test fun newExplicitOrderOnSameResultSurfaceIsAnotherPayment() {
        show(receipt + "订单号 SYNTHETIC0001"); finishWrites()
        show(receipt + "订单号 SYNTHETIC0002"); finishWrites()
        assertEquals(2, count())
    }

    @Test fun systemOverlayEventDoesNotTurnSameReceiptIntoAnotherPayment() {
        show(receipt); finishWrites()
        // The payment application remains the active application window beneath an overlay.
        val overlay = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        overlay.packageName = "synthetic.keyboard"
        service.onAccessibilityEvent(overlay)
        show(receipt + "推荐位刷新"); finishWrites()
        assertEquals(1, count())
    }

    @Test fun backgroundSupportedAppEventDoesNotEndForegroundPaymentSession() {
        show(receipt); finishWrites()
        val background = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        background.packageName = "com.tencent.mm"
        service.onAccessibilityEvent(background)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(450))
        show(receipt + "推荐位刷新"); finishWrites()
        assertEquals(1, count())
    }

    @Test fun contentOnlyExitIsObservedBeforeDebounceReplacesIt() {
        show(receipt); finishWrites()
        show(listOf("首页"), settle = false)
        show(listOf("支付成功", "京东支付¥32.00", "查看订单")); finishWrites()
        assertEquals(2, count())
    }
    @Test fun confirmedHomeAfterScrollEndsPageWithoutClickOrWindowEvent() {
        show(receipt); finishWrites()
        show(listOf("推荐商品"), type = AccessibilityEvent.TYPE_VIEW_SCROLLED)
        show(listOf("首页", "搜索商品"))
        show(receipt + "第二笔"); finishWrites()
        assertEquals(2, count())
    }
    @Test fun expandingRecommendationOnSamePageDoesNotEndReceiptSession() {
        show(receipt); finishWrites()
        show(listOf("推荐商品"), type = AccessibilityEvent.TYPE_VIEW_SCROLLED)
        show(listOf("推荐商品", "展开更多"), type = AccessibilityEvent.TYPE_VIEW_CLICKED)
        show(receipt + "推荐改变", type = AccessibilityEvent.TYPE_VIEW_SCROLLED); finishWrites()
        assertEquals(1, count())
    }
    @Test fun lateOrderOnCommittedPageIsAvailableToAnotherCaptureEvent() {
        show(receipt); finishWrites()
        show(receipt + "订单号 SYNTHETIC0001"); finishWrites()
        runBlocking {
            val first = db.txDao().allOnce().single()
            assertEquals(-1L, db.txDao().insertIfNew(first.copy(id = 0, rawText = "订单号 SYNTHETIC0001"), eventId = "another-event"))
        }
        assertEquals(1, count())
    }

    @Test fun orderArrivingDuringFirstWriteIsDrainedIntoSameTransactionIdentity() {
        runBlocking {
            val locked = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val blocker = launch(Dispatchers.IO) {
                db.withTransaction { locked.complete(Unit); release.await() }
            }
            withTimeout(10_000) { locked.await() }
            try {
                show(receipt)
                show(receipt + "订单号 SYNTHETIC0001")
            } finally { release.complete(Unit); blocker.join() }
        }
        finishWrites()
        runBlocking {
            val first = db.txDao().allOnce().single()
            assertEquals(-1L, db.txDao().insertIfNew(first.copy(id = 0, rawText = "订单号 SYNTHETIC0001"), eventId = "later-notice"))
        }
        assertEquals(1, count())
    }

    @Test fun oldWriteFinishingAfterNewPageAppearsDoesNotCommitNewPageTicket() {
        runBlocking {
            val locked = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val blocker = launch(Dispatchers.IO) {
                db.withTransaction { locked.complete(Unit); release.await() }
            }
            withTimeout(10_000) { locked.await() }
            try {
                show(receipt)
                show(listOf("首页"))
                show(receipt)
            } finally { release.complete(Unit); blocker.join() }
        }
        finishWrites()
        assertEquals(2, count())
    }

    @Test fun lateIdentifierFromAnotherNamespaceEnrichesCurrentPage() {
        show(receipt + "订单号 SYNTHETIC0001"); finishWrites()
        show(receipt + "支付宝交易号 SYNTHETIC0002"); finishWrites()
        assertEquals(1, count())
    }

    @Test fun homeWithRecommendationsStillEndsPaymentPage() {
        show(receipt); finishWrites()
        show(listOf("首页", "搜索商品", "猜你喜欢"))
        show(listOf("支付成功", "京东支付¥32.00", "查看订单")); finishWrites()
        assertEquals(2, count())
    }
    @Test fun orderListWithRecommendationsStillEndsPaymentPage() {
        show(receipt); finishWrites()
        show(listOf("支付成功", "全部订单", "猜你喜欢"))
        show(receipt + "第二笔"); finishWrites()
        assertEquals(2, count())
    }
    @Test fun changedAmountDuringPendingWriteIsNotOldPageOrderEnrichment() {
        runBlocking {
            val locked = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val blocker = launch(Dispatchers.IO) { db.withTransaction { locked.complete(Unit); release.await() } }
            withTimeout(10_000) { locked.await() }
            try {
                show(receipt)
                show(listOf("支付成功", "京东支付¥32.00", "查看订单", "订单号 SYNTHETIC0001"))
            } finally { release.complete(Unit); blocker.join() }
        }
        finishWrites()
        runBlocking { assertEquals(listOf(2800L, 3200L), db.txDao().allOnce().map { it.amountCents }.sorted()) }
    }

    @Test fun everyHardBlockedOrderPageEndsSessionEvenWithRecommendations() {
        show(receipt); finishWrites()
        show(listOf("支付成功", "待收货", "猜你喜欢"))
        show(receipt + "第二笔"); finishWrites()
        assertEquals(2, count())
    }
    @Test fun windowTransitionToHomeRecommendationsEndsOldPage() {
        show(receipt); finishWrites()
        show(listOf("首页", "猜你喜欢"), state = true)
        show(receipt, state = true); finishWrites()
        assertEquals(2, count())
    }

}
