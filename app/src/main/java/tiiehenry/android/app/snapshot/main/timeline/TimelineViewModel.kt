package tiiehenry.android.app.snapshot.main.timeline

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.config.GlobalConfig
import tiiehenry.android.app.snapshot.group.SnapGroup
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class TimelineViewModel : ViewModel() {

    val timeRange = MutableLiveData(loadPersistedTimeRange())
    val entries = MutableLiveData<List<TimelineEntry>>(emptyList())
    val selectedIds = MutableLiveData<Set<String>>(emptySet())
    val isMultiSelectMode = MutableLiveData(false)
    val isQuerying = MutableLiveData(false)
    val searchQuery = MutableLiveData("")

    val filteredEntries: LiveData<List<TimelineEntry>> = object : MutableLiveData<List<TimelineEntry>>() {
        private var entriesObserver: androidx.lifecycle.Observer<List<TimelineEntry>>? = null
        private var queryObserver: androidx.lifecycle.Observer<String>? = null

        override fun onActive() {
            entriesObserver = androidx.lifecycle.Observer { applyFilter() }
            queryObserver = androidx.lifecycle.Observer { applyFilter() }
            entries.observeForever(entriesObserver!!)
            searchQuery.observeForever(queryObserver!!)
            applyFilter()
        }

        override fun onInactive() {
            entriesObserver?.let { entries.removeObserver(it) }
            queryObserver?.let { searchQuery.removeObserver(it) }
        }

        private fun applyFilter() {
            val all = entries.value.orEmpty()
            val query = searchQuery.value.orEmpty().trim()
            value = if (query.isEmpty()) all
            else all.filter {
                it.appLabel.contains(query, ignoreCase = true) ||
                it.groupName.contains(query, ignoreCase = true) ||
                it.key.packageName.contains(query, ignoreCase = true)
            }
        }
    }

    private var boundGroupList: LiveData<List<SnapGroup>>? = null
    private var groupListObserver: androidx.lifecycle.Observer<List<SnapGroup>>? = null
    private var timeRangeObserver: androidx.lifecycle.Observer<TimeRange>? = null
    private var isBound = false
    private var activeQueryRange: TimeRange? = null
    private var lastQueryDate: LocalDate? = null
    private val exportRequests = TimelineExportRequests()
    private val queries = LatestQueryRunner<List<TimelineEntry>>(viewModelScope, Dispatchers.Default)

    /** `timeRange` 恒有值，注册观察者时就会触发首次查询。 */
    fun bindGroupList(groupList: LiveData<List<SnapGroup>>) {
        if (isBound && boundGroupList === groupList) {
            requery(groupList)
            return
        }
        unbindGroupList()
        groupListObserver = androidx.lifecycle.Observer { requery(groupList) }
        timeRangeObserver = androidx.lifecycle.Observer { requery(groupList) }
        groupList.observeForever(groupListObserver!!)
        timeRange.observeForever(timeRangeObserver!!)
        boundGroupList = groupList
        isBound = true
    }

    fun unbindGroupList() {
        boundGroupList?.let { old ->
            groupListObserver?.let { old.removeObserver(it) }
        }
        timeRangeObserver?.let { timeRange.removeObserver(it) }
        groupListObserver = null
        timeRangeObserver = null
        boundGroupList = null
        isBound = false
    }

    /**
     * 列表、热力图和批量恢复、删除、导出共用最近一次查询的有效区间。
     * 今天、昨天和最近 7/30 天在 [requery] 里按查询时刻重算，不写回 [timeRange]。
     */
    fun effectiveTimeRange(): TimeRange =
        activeQueryRange ?: queryRangeAt(Instant.now(), ZoneId.systemDefault())

    private fun queryRangeAt(now: Instant, zone: ZoneId): TimeRange {
        val stored = timeRange.value ?: return TimelineRepository.defaultLast7Days(now.toEpochMilli())
        return effectiveQueryRange(stored, now, zone)
    }

    private fun requery(
        groupList: LiveData<List<SnapGroup>>,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ) {
        val groups = groupList.value ?: emptyList()
        val range = queryRangeAt(now, zone)
        activeQueryRange = range
        lastQueryDate = now.atZone(zone).toLocalDate()
        isQuerying.value = true
        queries.run(query = { TimelineRepository.query(groups, range) }) { result ->
            entries.value = result
            isQuerying.value = false
        }
    }

    /** 回到前台时调用。本地日期与上次查询不同才重查，同一天内不额外查询。 */
    fun requeryIfLocalDateChanged() {
        val groups = boundGroupList ?: return
        val now = Instant.now()
        val zone = ZoneId.systemDefault()
        if (!timelineQueryDateChanged(lastQueryDate, now.atZone(zone).toLocalDate())) return
        requery(groups, now, zone)
    }

    fun stageExport(entries: List<TimelineEntry>, timeRange: TimeRange) {
        exportRequests.stage(entries, timeRange)
    }

    internal fun takeExportRequest(): TimelineExportRequest? = exportRequests.take()

    fun setTimeRange(range: TimeRange) {
        timeRange.value = range
        clearSelection()
    }

    fun toggleSelection(id: String) {
        val current = selectedIds.value.orEmpty()
        selectedIds.value = if (id in current) current - id else current + id
    }

    fun selectAll() {
        val all = entries.value.orEmpty()
        val query = searchQuery.value.orEmpty().trim()
        val filtered = if (query.isEmpty()) {
            all
        } else {
            all.filter {
                it.appLabel.contains(query, ignoreCase = true) ||
                    it.groupName.contains(query, ignoreCase = true) ||
                    it.key.packageName.contains(query, ignoreCase = true)
            }
        }
        selectedIds.value = filtered.map { it.key.id }.toSet()
    }

    fun clearSelection() {
        selectedIds.value = emptySet()
        isMultiSelectMode.value = false
    }

    fun enterMultiSelectMode() {
        isMultiSelectMode.value = true
    }

    override fun onCleared() {
        super.onCleared()
        unbindGroupList()
    }

    companion object {
        fun loadPersistedTimeRange(): TimeRange {
            val presetName = GlobalConfig.timelinePreset
            if (presetName != null) {
                try {
                    val preset = TimePreset.valueOf(presetName)
                    if (preset == TimePreset.CUSTOM) {
                        val start = GlobalConfig.timelineCustomStart
                        val end = GlobalConfig.timelineCustomEnd
                        if (start > 0 && end > start) {
                            return TimeRange(start, end, TimePreset.CUSTOM)
                        }
                    } else {
                        return TimelineRepository.resolveTimeRange(preset)
                    }
                } catch (_: IllegalArgumentException) {}
            }
            return TimelineRepository.defaultLast7Days()
        }
    }
}

/**
 * 只让最后一次 [run] 的结果落地。[run] 与 [onResult] 都在 [scope] 的线程上，旧查询被取消，
 * 即使它的 [query] 已经算完也不会回调。
 */
internal class LatestQueryRunner<T>(
    private val scope: CoroutineScope,
    private val worker: CoroutineDispatcher,
) {
    private var job: Job? = null
    private var generation = 0

    fun run(query: suspend () -> T, onResult: (T) -> Unit) {
        val current = ++generation
        job?.cancel()
        job = scope.launch {
            val result = withContext(worker) { query() }
            if (current != generation) return@launch
            onResult(result)
        }
    }
}

/** 今天、昨天、最近 7/30 天按 [now] 重算；自定义区间原样返回，不改保存的端点。 */
internal fun effectiveQueryRange(
    stored: TimeRange,
    now: Instant = Instant.now(),
    zone: ZoneId = ZoneId.systemDefault(),
): TimeRange {
    return when (stored.preset) {
        TimePreset.LAST_7_DAYS, TimePreset.LAST_30_DAYS, TimePreset.TODAY, TimePreset.YESTERDAY ->
            TimelineRepository.resolveTimeRange(stored.preset, now, zone)
        TimePreset.CUSTOM -> stored
    }
}

/** 还没有过查询，或仍是同一本地日期时，不因回到前台再查一次。 */
internal fun timelineQueryDateChanged(lastQueryDate: LocalDate?, today: LocalDate): Boolean =
    lastQueryDate != null && lastQueryDate != today

internal data class TimelineExportRequest(
    val entries: List<TimelineEntry>,
    val timeRange: TimeRange,
)

internal class TimelineExportRequests {
    private var pending: TimelineExportRequest? = null

    fun stage(entries: List<TimelineEntry>, timeRange: TimeRange) {
        pending = TimelineExportRequest(entries, timeRange)
    }

    /** 取出后清空，第二次返回 null。 */
    fun take(): TimelineExportRequest? {
        val current = pending
        pending = null
        return current
    }
}

internal fun startTimelineExport(
    request: TimelineExportRequest?,
    onExport: (TimelineExportRequest) -> Unit,
): Boolean {
    if (request == null || request.entries.isEmpty()) return false
    onExport(request)
    return true
}
