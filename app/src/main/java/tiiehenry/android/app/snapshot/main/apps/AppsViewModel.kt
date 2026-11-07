package tiiehenry.android.app.snapshot.main.apps

import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import tiiehenry.android.app.snapshot.app.AppFilterHelper
import tiiehenry.android.app.snapshot.app.AppFilterType
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.app.tag.AppTagHelper
import tiiehenry.android.snapshot.fs.IFileType
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.snapshot.app.UserInfoHide
import tiiehenry.android.snapshot.file.IFileSystem

class AppsViewModel : ViewModel() {

    val filteredAppList = MutableLiveData<List<AppInfo>>()
    private var appsMap: Map<Int, List<AppInfo>> = emptyMap()
    private var currentQuery: String = ""
    private var currentFilterType: Set<AppFilterType> = setOf(AppFilterType.SYSTEM, AppFilterType.USER)
    var currentUserId: Int = 0
        private set
    private var selectedTagIds: Set<String> = emptySet()
    private var membershipFilter: MembershipFilter = MembershipFilter.ALL
    private val filterGeneration = AtomicInteger(0)

    enum class MembershipFilter {
        ALL,
        UNGROUPED_ONLY,
        GROUPED_ONLY,
    }

    // 依赖注入点，由 Fragment 在初始化后设置
    var fileSystem: IFileSystem? = null
    var groupsProvider: (() -> List<SnapGroup>)? = null

    /**
     * 设置应用列表（使用Map格式，包含用户分组信息）。只在主线程调用；
     * 标签预热先在后台用 [preloadAppTags] 做完。
     * @param appsMap UserInfoParcelable到应用列表的映射
     */
    fun setAppsMap(appsMap: Map<UserInfoHide, List<AppInfo>>) {
        this.appsMap = appsMap.map { it.key.id to it.value }.toMap()
        applyFilter()
    }

    /**
     * 获取当前用户或所有用户的应用列表
     */
    private fun getAppsForCurrentUser(): List<AppInfo> {
        return appsListedForUser(appsMap, currentUserId)
    }

    fun setFilterType(filterType: Set<AppFilterType>) {
        currentFilterType = filterType
        applyFilter()
    }

    fun getFilterType(): Set<AppFilterType> = currentFilterType

    fun filterApps(query: String) {
        currentQuery = query
        applyFilter()
    }

    fun getCurrentQuery(): String = currentQuery

    fun setUserFilter(userId: Int) {
        currentUserId = userId
        applyFilter()
    }

    /**
     * 设置选中的标签过滤
     */
    fun setSelectedTags(tagIds: Set<String>) {
        selectedTagIds = tagIds

        applyFilter()
    }

    /**
     * 获取当前选中的标签ID
     */
    fun getSelectedTags(): Set<String> = selectedTagIds

    /**
     * 清除标签过滤
     */
    fun clearTagFilter() {
        selectedTagIds = emptySet()
    }

    fun setMembershipFilter(filter: MembershipFilter) {
        this.membershipFilter = filter
        applyFilter()
    }

    fun getMembershipFilter(): MembershipFilter = membershipFilter

    fun refreshMembershipFilter() {
        applyFilter()
    }

    /**
     * 还原搜索、系统/用户、用户 Tab、标签与分组筛选到默认状态。
     */
    fun resetFilters() {
        currentQuery = ""
        currentFilterType = setOf(AppFilterType.SYSTEM, AppFilterType.USER)
        currentUserId = 0
        selectedTagIds = emptySet()
        membershipFilter = MembershipFilter.ALL
    }

    /** 分组标签逐个应用查 [IFileSystem.fileType]，只能在后台算。 */
    private fun applyFilter() {
        val generation = filterGeneration.incrementAndGet()
        val apps = getAppsForCurrentUser()
        val tagIds = selectedTagIds
        val membership = membershipFilter
        val query = currentQuery
        val filterTypes = currentFilterType
        val groups = groupsProvider?.invoke()
        val fs = fileSystem
        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                var filtered = filterAppsByTagsWithCache(apps, tagIds, groups, fs)
                filtered = filterByMembership(filtered, membership, groups.orEmpty())
                AppFilterHelper.filterApps(filtered, query, filterTypes)
            }
            if (generation != filterGeneration.get()) return@launch
            filteredAppList.value = result
        }
    }

    private fun filterByMembership(
        apps: List<AppInfo>,
        membership: MembershipFilter,
        groups: List<SnapGroup>,
    ): List<AppInfo> {
        if (membership == MembershipFilter.ALL) {
            return apps
        }
        val groupedKeys = groupedAppKeys(groups)
        return when (membership) {
            MembershipFilter.UNGROUPED_ONLY ->
                apps.filter { app -> "${app.packageName}:${app.userId}" !in groupedKeys }
            MembershipFilter.GROUPED_ONLY ->
                apps.filter { app -> "${app.packageName}:${app.userId}" in groupedKeys }
            MembershipFilter.ALL -> apps
        }
    }

    private fun groupedAppKeys(groups: List<SnapGroup>): Set<String> {
        val keys = HashSet<String>()
        for (group in groups) {
            if (!group.isExclusive) continue
            val members = synchronized(group.apps) { group.apps.toList() }
            for (archived in members) {
                val pkg = java.nio.file.Paths.get(archived.packageDir).fileName.toString()
                keys.add("$pkg:${group.userId}")
            }
        }
        return keys
    }

    /**
     * 分组标签必须逐个命中。解析不到，或用户不一致，都不留下该应用。
     */
    private fun filterAppsByTagsWithCache(
        apps: List<AppInfo>,
        selectedTagIds: Set<String>,
        groups: List<SnapGroup>?,
        fs: IFileSystem?,
    ): List<AppInfo> {
        return AppTagHelper.filterAppsByTags(
            apps,
            selectedTagIds,
            groups = groups,
            fileType = { path ->
                if (fs == null) IFileType.TYPE_NONE else fs.fileType(path)
            },
        )
    }

    companion object {
        /**
         * 预计算所有应用的标签（只计算轻量级的内置标签）。在后台线程调用。
         */
        fun preloadAppTags(appsMap: Map<UserInfoHide, List<AppInfo>>) {
            val allApps = appsMap.flatMap { it.value }.distinctBy { AppTagHelper.cacheKey(it) }
            allApps.forEach { AppTagHelper.getAppTags(it) }
        }
    }
}

internal fun <T> appsListedForUser(appsByUserId: Map<Int, List<T>>, userId: Int): List<T> {
    return appsByUserId[userId].orEmpty()
}
