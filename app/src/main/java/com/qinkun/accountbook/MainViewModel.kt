package com.qinkun.accountbook

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.qinkun.accountbook.data.CategorySum
import com.qinkun.accountbook.data.OpEvent
import com.qinkun.accountbook.data.OperationLevel
import com.qinkun.accountbook.data.OperationModule
import com.qinkun.accountbook.data.OperationResult
import com.qinkun.accountbook.data.Period
import com.qinkun.accountbook.data.Repo
import com.qinkun.accountbook.data.Transaction
import com.qinkun.accountbook.data.TxType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class PeriodState(val period: Period = Period.DAY, val offset: Int = 0)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = Repo(app)

    init {
        // v4.1：一次性修复旧版「你已成功」商户名。做完记个标记，以后不再跑。
        viewModelScope.launch {
            val prefs = app.getSharedPreferences("accountbook_prefs", android.content.Context.MODE_PRIVATE)
            if (!prefs.getBoolean(KEY_RECEIPT_FIX, false)) {
                runCatching { repo.repairReceiptMerchants() }
                    .onSuccess {
                        prefs.edit().putBoolean(KEY_RECEIPT_FIX, true).apply()
                        android.util.Log.i("MainViewModel", "修复收款商户名 $it 条")
                    }
            }
        }
    }

    private val _ps = MutableStateFlow(PeriodState())
    val periodState: StateFlow<PeriodState> = _ps.asStateFlow()

    /**
     * 跨天心跳。
     *
     * `Repo.rangeFor` 内部用 `Calendar.getInstance()` 取「现在」，只在 _ps 变化时重算。
     * App 挂在后台过夜再切回来，_ps 一个字都没变，首页就会停在昨天。
     * 所以前台恢复时若发现日期变了，就让这个计数器 +1，逼下游重算一次。
     */
    private val _dayTick = MutableStateFlow(0)
    private val _rangeRefreshTick = MutableStateFlow(0)
    private var lastDayKey: Int = dayKey()

    val rangeTitle: StateFlow<String> = combine(_ps, _dayTick) { ps, _ ->
        Repo.rangeTitle(ps.period, ps.offset)
    }.stateIn(
        viewModelScope, SharingStarted.WhileSubscribed(5000),
        Repo.rangeTitle(Period.DAY, 0),
    )

    private val rangeFlow = combine(_ps, _dayTick, _rangeRefreshTick) { ps, _, _ ->
        // 统计走 rangeForStats：翻到 2027 这种还没到的年份时给空区间，
        // 而不是拿一整年的「未来」去问数据库
        Repo.rangeForStats(ps.period, ps.offset)
    }

    private val _transactionsLoading = MutableStateFlow(true)
    val transactionsLoading: StateFlow<Boolean> = _transactionsLoading.asStateFlow()
    private val _transactionsError = MutableStateFlow<String?>(null)
    private val _expenseError = MutableStateFlow<String?>(null)
    private val _incomeError = MutableStateFlow<String?>(null)
    val transactionsError: StateFlow<String?> = _transactionsError.asStateFlow()
    private val _expenseLoading = MutableStateFlow(true)
    private val _incomeLoading = MutableStateFlow(true)
    val summaryError: StateFlow<String?> = combine(_expenseError, _incomeError) { expenseError, incomeError ->
        expenseError ?: incomeError
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val summaryLoading: StateFlow<Boolean> = combine(_expenseLoading, _incomeLoading) { expenseLoading, incomeLoading ->
        expenseLoading || incomeLoading
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    val transactions: StateFlow<List<Transaction>> = rangeFlow
        .onEach {
            _transactionsLoading.value = true
            _transactionsError.value = null
        }
        .flatMapLatest { (f, t) ->
            repo.between(f, t).catch {
                _transactionsError.value = "流水暂时读不到，请重试"
                emit(emptyList())
            }
        }
        .onEach { _transactionsLoading.value = false }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun retryTransactions() {
        _rangeRefreshTick.value += 1
    }

    val expense: StateFlow<Long> = rangeFlow
        .flatMapLatest { (f, t) ->
            repo.sumExpense(f, t)
                .onStart {
                    _expenseLoading.value = true
                    _expenseError.value = null
                }
                .catch {
                    _expenseError.value = "支出汇总暂时读不到，请重试"
                    emit(0L)
                }
                .onEach { _expenseLoading.value = false }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    val income: StateFlow<Long> = rangeFlow
        .flatMapLatest { (f, t) ->
            repo.sumIncome(f, t)
                .onStart {
                    _incomeLoading.value = true
                    _incomeError.value = null
                }
                .catch {
                    _incomeError.value = "收入汇总暂时读不到，请重试"
                    emit(0L)
                }
                .onEach { _incomeLoading.value = false }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0L)

    val expenseByCategory: StateFlow<List<CategorySum>> = rangeFlow
        .flatMapLatest { (f, t) -> repo.byCategory(TxType.EXPENSE, f, t) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val incomeByCategory: StateFlow<List<CategorySum>> = rangeFlow
        .flatMapLatest { (f, t) -> repo.byCategory(TxType.INCOME, f, t) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // ---- 补录提示（常用商户 / 高频分类）----
    private val _merchants = MutableStateFlow<List<String>>(emptyList())
    val frequentMerchants: StateFlow<List<String>> = _merchants.asStateFlow()

    private val _recentCats = MutableStateFlow<List<String>>(emptyList())
    val recentCategories: StateFlow<List<String>> = _recentCats.asStateFlow()

    /** 打开「记一笔」时调用：拉最近 30 天的高频数据，让选择更快 */
    fun refreshAddHints(type: TxType) {
        viewModelScope.launch {
            _merchants.value = runCatching { repo.frequentMerchants(12) }.getOrDefault(emptyList())
            val since = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
            _recentCats.value = runCatching { repo.recentCategories(type, since) }.getOrDefault(emptyList())
        }
    }

    // ---- 交互 ----
    fun setPeriod(p: Period) { _ps.value = PeriodState(p, 0) }

    fun shift(delta: Int) { _ps.value = _ps.value.copy(offset = _ps.value.offset + delta) }

    /** 一键回到今天：往前翻了几页之后用得上 */
    fun backToToday() { _ps.value = PeriodState(Period.DAY, 0) }

    /**
     * 每次切回前台调一次。
     *
     * 只有日期真的变了才触发重算 —— 同一天内用户在周/月视图之间来回切，
     * 切出去接个电话回来不应该被弹回日视图。
     */
    fun onForeground() {
        val today = dayKey()
        if (today != lastDayKey) {
            lastDayKey = today
            _dayTick.value += 1
        }
    }

    /** 年 * 1000 + 一年中的第几天，够区分任意两天，又不用引入时间库 */
    private fun dayKey(): Int {
        val c = java.util.Calendar.getInstance()
        return c.get(java.util.Calendar.YEAR) * 1000 + c.get(java.util.Calendar.DAY_OF_YEAR)
    }

    suspend fun addManual(
        amountCents: Long,
        type: TxType,
        category: String,
        merchant: String,
        note: String,
    ): Result<Unit> = try {
        val tx = Transaction(
            amountCents = amountCents,
            type = type,
            category = category,
            merchant = merchant.ifBlank { "手动记账" },
            sourceApp = "手动",
            note = note,
        )
        val id = repo.add(tx)
        repo.auditManual("补录", null, tx.copy(id = id))
        repo.opLog.record(OperationLevel.INFO, OperationModule.UI, OpEvent.MANUAL_ADD,
            OperationResult.SUCCESS, transactionId = id,
            detail = mapOf("amountCents" to amountCents, "type" to type.name, "category" to category))
        Result.success(Unit)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        repo.opLog.record(OperationLevel.ERROR, OperationModule.UI, OpEvent.MANUAL_ADD,
            OperationResult.FAILED, error = error,
            detail = mapOf("amountCents" to amountCents, "type" to type.name))
        Result.failure(error)
    }

    /** 改账：先取旧值留档，再写库 —— 改前/改后都进审计日志 */
    fun updateTx(tx: Transaction) = viewModelScope.launch {
        try {
            val before = repo.byId(tx.id)
            repo.update(tx)
            repo.auditManual("修改", before, tx)
            repo.opLog.record(OperationLevel.INFO, OperationModule.UI, OpEvent.MANUAL_UPDATE,
                OperationResult.SUCCESS, transactionId = tx.id,
                detail = mapOf(
                    "beforeAmount" to (before?.amountCents ?: -1), "afterAmount" to tx.amountCents,
                    "beforeType" to (before?.type?.name ?: "?"), "afterType" to tx.type.name))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            repo.opLog.record(OperationLevel.ERROR, OperationModule.UI, OpEvent.MANUAL_UPDATE,
                OperationResult.FAILED, transactionId = tx.id, error = e)
        }
    }

    fun delete(tx: Transaction) = viewModelScope.launch {
        try {
            repo.remove(tx)
            repo.auditManual("删除", tx, null)
            repo.opLog.record(OperationLevel.INFO, OperationModule.UI, OpEvent.MANUAL_DELETE,
                OperationResult.SUCCESS, transactionId = tx.id,
                detail = mapOf("amountCents" to tx.amountCents, "type" to tx.type.name))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            repo.opLog.record(OperationLevel.ERROR, OperationModule.UI, OpEvent.MANUAL_DELETE,
                OperationResult.FAILED, transactionId = tx.id, error = e)
        }
    }

    // ---- v4.6：待确认 / 采集证据 ----

    /** 首页横幅用：还没处理的疑似重复有几笔 */
    val openSuspects: StateFlow<Int> = repo.openSuspectCount()
        .catch { emit(0) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val repository: Repo get() = repo

    suspend fun evidenceAndReviews(txId: Long) = repo.evidenceFor(txId) to repo.openReviewsFor(txId)

    fun splitAutoMerge(reviewId: Long) = viewModelScope.launch {
        // 日志在 Repo 里统一记，这里不再重复
        runCatching { repo.splitAutoMerge(reviewId) }
    }

    private companion object {
        const val KEY_RECEIPT_FIX = "fix_receipt_merchant_v41"
    }
}
