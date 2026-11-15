package tiiehenry.android.app.snapshot.main.apps

import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import android.widget.ImageButton
import android.widget.ImageView
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.app.AppFilterHelper
import tiiehenry.android.app.snapshot.app.AppFilterType
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.app.tag.AppTagHelper
import tiiehenry.android.app.snapshot.databinding.LayoutSearchFieldBinding
import tiiehenry.android.app.snapshot.main.MainActivity
import tiiehenry.android.app.snapshot.main.settings.IgnoreAppsConfig
import tiiehenry.android.app.snapshot.ui.widget.CollapsibleSearchController
import tiiehenry.android.app.snapshot.ui.widget.TagsFilterLayout
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.app.UserInfoHide

/**
 * 应用列表 UI 组件。
 *
 * 封装用户 Tab、过滤、标签、搜索等公共逻辑，可被 Fragment / BottomSheet 复用。
 *
 * Loading 不变量：`showLoading = !catalogLoaded || isAppsLoading || isLocalProcessing`。
 * [SnapshotViewModel.isAppsCatalogLoaded] 区分「尚未拉取」与「已加载空表」；
 * [SnapshotViewModel.isAppsLoading] 为 catalog 拉取中；[appsList] 观察者只做数据绑定，
 * 禁止用其排放直接开关 loading（与 Timeline 的 `isQuerying` 模式一致）。
 */
class AppsListComponent<VB : ViewBinding>(
    private val fragment: Fragment,
    private val binding: VB,
    private val viewModel: AppsViewModel,
    private val snapshotViewModel: SnapshotViewModel,
    private val appManager: IAppManager,
    private val callbacks: Callbacks<VB>
) {

    private var userList: List<UserInfoHide> = emptyList()
    private var searchController: CollapsibleSearchController? = null
    private var isLocalProcessing = false
    private var bindJob: Job? = null
    private var bindGeneration = 0
    private var catalogEnsure: AppsCatalogEnsureLoop? = null
    private var runtimeDepsJob: Job? = null
    private var ignoredKeysBound = false
    private var boundIgnoredKeys: Set<String>? = null
    private var shownTagsKey: List<Pair<String, String>>? = null

    enum class IgnoredAppsMode {
        SHOW_ALL,

        /** 忽略列表读不到时照常显示全部应用。 */
        HIDE_IGNORED,

        /** 挑选要忽略的应用。忽略列表读不到时不给候选：此时写入会被 [IgnoreAppsConfig] 丢弃。 */
        PICK_FOR_IGNORE,
    }

    interface Callbacks<VB : ViewBinding> {
        fun getRecyclerView(binding: VB): RecyclerView
        fun getUserTabLayout(binding: VB): TabLayout
        fun getFilterSystemButton(binding: VB): ImageButton
        fun getFilterUserButton(binding: VB): ImageButton
        fun getUngroupedFilterButton(binding: VB): ImageButton? = null
        fun getGroupedFilterButton(binding: VB): ImageButton? = null
        fun getTagsFilterLayout(binding: VB): TagsFilterLayout
        fun getSearchFieldBinding(binding: VB): LayoutSearchFieldBinding
        fun getSearchToggle(binding: VB): ImageView
        fun getSearchTransitionHost(binding: VB): ViewGroup
        fun setupRecyclerViewAdapter(binding: VB)
        fun onAppsLoadingStateChanged(isLoading: Boolean)
        fun onFilteredAppsChanged(apps: List<AppInfo>)
        val ignoredAppsMode: IgnoredAppsMode
    }

    fun onViewCreated(viewLifecycleOwner: LifecycleOwner) {
        viewModel.resolveFileSystem = {
            withContext(Dispatchers.IO) {
                SnapshotApp.getInstance().fileSystem
            }
        }
        val catalogEnsure = AppsCatalogEnsureLoop(
            viewLifecycleOwner.lifecycleScope,
            snapshotViewModel,
        )
        this.catalogEnsure = catalogEnsure
        viewModel.groupsProvider = { snapshotViewModel.groupList.value ?: emptyList() }

        snapshotViewModel.groupList.observe(viewLifecycleOwner) {
            viewModel.refreshMembershipFilter()
            refreshTagsKeepingSelection()
        }

        // 设置 RecyclerView
        val recyclerView = callbacks.getRecyclerView(binding)
        recyclerView.layoutManager = LinearLayoutManager(fragment.requireContext())
        recyclerView.clipToPadding = false
        (fragment.requireActivity() as? MainActivity)?.let { activity ->
            recyclerView.updatePadding(bottom = activity.floatingNavContentPaddingBottom())
        }
        callbacks.setupRecyclerViewAdapter(binding)

        // 设置 Filter 图标按钮
        setupFilterIconToggles()
        setupMembershipFilterToggles()

        // 设置 Tags Filter
        setupTagsFilter()

        updateLoadingUi()

        snapshotViewModel.isAppsLoading.observe(viewLifecycleOwner) {
            updateLoadingUi()
        }
        snapshotViewModel.isAppsCatalogLoaded.observe(viewLifecycleOwner) { loaded ->
            updateLoadingUi()
            if (loaded == true) {
                catalogEnsure.clearAttempts()
            }
        }

        // 观察全局ViewModel的appList（只做数据绑定，不驱动 loading）
        snapshotViewModel.appsList.observe(viewLifecycleOwner) { apps ->
            bindCatalog(apps)
        }

        resolveRuntimeDeps(viewLifecycleOwner)
        catalogEnsure.start(resetAttempts = false)

        // 观察过滤后的列表
        viewModel.filteredAppList.observe(viewLifecycleOwner) { apps ->
            callbacks.onFilteredAppsChanged(apps)
        }

        // 搜索功能
        searchController = CollapsibleSearchController(
            toggle = callbacks.getSearchToggle(binding),
            searchField = callbacks.getSearchFieldBinding(binding),
            transitionHost = callbacks.getSearchTransitionHost(binding),
            onQueryChanged = { query -> viewModel.filterApps(query) },
            hint = fragment.getString(R.string.search_apps_hint),
            initialQuery = viewModel.getCurrentQuery()
        )
    }

    fun onResume() {
        catalogEnsure?.start(resetAttempts = true)
        rebindIfIgnoredAppsChanged()
        if (viewModel.fileSystem == null) {
            resolveRuntimeDeps(fragment.viewLifecycleOwner)
        }
    }

    /** 忽略列表在设置页改动后，`appsList` 不会重新发射。 */
    private fun rebindIfIgnoredAppsChanged() {
        if (callbacks.ignoredAppsMode == IgnoredAppsMode.SHOW_ALL || !ignoredKeysBound) return
        if (IgnoreAppsConfig.ignoredKeySetOrNull() == boundIgnoredKeys) return
        bindCatalog(snapshotViewModel.appsList.value.orEmpty())
    }

    private fun resolveRuntimeDeps(viewLifecycleOwner: LifecycleOwner) {
        if (runtimeDepsJob?.isActive == true) return
        runtimeDepsJob = viewLifecycleOwner.lifecycleScope.launch {
            val users = withContext(Dispatchers.IO) {
                runCatching { appManager.users.orEmpty() }.getOrElse { emptyList() }
            }
            val before = viewModel.fileSystem
            val resolved = viewModel.ensureFileSystem()
            if (resolved != null && before == null) {
                viewModel.fileSystem = resolved
                viewModel.refreshMembershipFilter()
            }
            applyUserTabs(users)
        }
    }

    private fun bindCatalog(apps: Map<UserInfoHide, List<AppInfo>>) {
        if (!AppsCatalogUi.shouldBindCatalog(apps)) {
            updateLoadingUi()
            return
        }
        bindJob?.cancel()
        val generation = ++bindGeneration
        isLocalProcessing = true
        updateLoadingUi()
        val mode = callbacks.ignoredAppsMode
        bindJob = fragment.viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Default) {
            try {
                val ignoredKeys = if (mode == IgnoredAppsMode.SHOW_ALL) {
                    null
                } else {
                    IgnoreAppsConfig.ignoredKeySetOrNull()
                }
                val filteredAppsMap = apps.mapValues { (_, list) ->
                    visibleAfterIgnore(list, ignoredKeys, mode) { app ->
                        IgnoreAppsConfig.appKey(app.packageName, app.userId)
                    }.sortedBy { app -> app.label.lowercase() }
                }
                AppsViewModel.preloadAppTags(filteredAppsMap)
                withContext(Dispatchers.Main) {
                    if (generation != bindGeneration) return@withContext
                    boundIgnoredKeys = ignoredKeys
                    ignoredKeysBound = true
                    viewModel.clearTagFilter()
                    viewModel.setAppsMap(filteredAppsMap)
                    applyUserTabs(apps.keys.toList())
                    updateTagsFilter()
                    isLocalProcessing = false
                    updateLoadingUi()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                withContext(Dispatchers.Main.immediate) {
                    if (generation != bindGeneration || fragment.view == null) return@withContext
                    isLocalProcessing = false
                    updateLoadingUi()
                }
            }
        }
    }

    private fun applyUserTabs(users: List<UserInfoHide>) {
        if (users.isEmpty()) return
        val nextIds = users.map { it.id }
        if (sameUserIdSequence(userList.map { it.id }, nextIds)) return
        userList = users
        setupUserTabs()
    }

    private fun updateLoadingUi() {
        callbacks.onAppsLoadingStateChanged(
            AppsCatalogUi.shouldShowLoading(
                catalogLoaded = snapshotViewModel.isAppsCatalogLoaded.value == true,
                isAppsLoading = snapshotViewModel.isAppsLoading.value == true,
                isLocalProcessing = isLocalProcessing,
            )
        )
    }

    private fun setupUserTabs() {
        val tabLayout = callbacks.getUserTabLayout(binding)
        tabLayout.clearOnTabSelectedListeners()
        tabLayout.removeAllTabs()

        val userIds = userList.map { it.id }
        val highlightedIndex = highlightedUserTab(viewModel.currentUserId, userIds)
        val highlightedId = userIds[highlightedIndex]

        val tabs = userList.map { userInfo ->
            val tab = tabLayout.newTab()
            tab.text = userInfo.name ?: if (userInfo.id == 0) {
                fragment.getString(R.string.user_primary)
            } else {
                fragment.getString(R.string.user_named, userInfo.id)
            }
            tab.tag = userInfo
            tab
        }
        tabs.forEach { tab ->
            tabLayout.addTab(tab, false)
        }

        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                val userInfo = tab.tag as UserInfoHide
                viewModel.setUserFilter(userInfo.id)
            }

            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })

        tabs[highlightedIndex].select()
        viewModel.setUserFilter(highlightedId)
        trimUserTabPadding(tabLayout)
    }

    private fun trimUserTabPadding(tabLayout: TabLayout) {
        val startPadding = tabLayout.resources.getDimensionPixelSize(R.dimen.filter_tab_start_padding)
        val endPadding = tabLayout.resources.getDimensionPixelSize(R.dimen.filter_tab_end_padding)
        tabLayout.post {
            for (index in 0 until tabLayout.tabCount) {
                tabLayout.getTabAt(index)?.view?.updatePadding(
                    left = startPadding,
                    top = 0,
                    right = endPadding,
                    bottom = 0
                )
            }
        }
    }

    private fun setupFilterIconToggles() {
        AppFilterHelper.setupFilterIconToggles(
            callbacks.getFilterSystemButton(binding),
            callbacks.getFilterUserButton(binding),
            initial = viewModel.getFilterType()
        ) { filterType ->
            viewModel.setFilterType(filterType)
        }
    }

    private fun setupMembershipFilterToggles() {
        val ungroupedButton = callbacks.getUngroupedFilterButton(binding)
        val groupedButton = callbacks.getGroupedFilterButton(binding)
        if (ungroupedButton == null && groupedButton == null) return

        ungroupedButton?.visibility = View.VISIBLE
        groupedButton?.visibility = View.VISIBLE

        fun syncSelection(filter: AppsViewModel.MembershipFilter) {
            ungroupedButton?.isSelected =
                filter == AppsViewModel.MembershipFilter.UNGROUPED_ONLY
            groupedButton?.isSelected =
                filter == AppsViewModel.MembershipFilter.GROUPED_ONLY
        }

        syncSelection(viewModel.getMembershipFilter())

        ungroupedButton?.setOnClickListener {
            val next = if (viewModel.getMembershipFilter() ==
                AppsViewModel.MembershipFilter.UNGROUPED_ONLY
            ) {
                AppsViewModel.MembershipFilter.ALL
            } else {
                AppsViewModel.MembershipFilter.UNGROUPED_ONLY
            }
            syncSelection(next)
            viewModel.setMembershipFilter(next)
        }
        groupedButton?.setOnClickListener {
            val next = if (viewModel.getMembershipFilter() ==
                AppsViewModel.MembershipFilter.GROUPED_ONLY
            ) {
                AppsViewModel.MembershipFilter.ALL
            } else {
                AppsViewModel.MembershipFilter.GROUPED_ONLY
            }
            syncSelection(next)
            viewModel.setMembershipFilter(next)
        }
    }

    /**
     * 设置标签过滤器
     */
    private fun setupTagsFilter() {
        callbacks.getTagsFilterLayout(binding).setOnTagSelectionChangedListener { selectedTagIds ->
            viewModel.setSelectedTags(selectedTagIds)
        }
    }

    /**
     * 更新标签过滤器显示
     */
    private fun updateTagsFilter() {
        val allTags = AppTagHelper.getAllAvailableTags()
        // setTags默认会清除选中状态
        callbacks.getTagsFilterLayout(binding).setTags(allTags)
        shownTagsKey = allTags.map { it.id to it.name }
    }

    /** 分组增删改名后重建标签 Chip，保留仍存在的选中标签。 */
    private fun refreshTagsKeepingSelection() {
        val allTags = AppTagHelper.getAllAvailableTags()
        val tagsKey = allTags.map { it.id to it.name }
        // setTags 会收起已展开的标签行，标签没变就不重建
        if (tagsKey == shownTagsKey) return
        shownTagsKey = tagsKey
        val selected = viewModel.getSelectedTags()
        val kept = keptTagSelection(selected, allTags.map { it.id })
        val layout = callbacks.getTagsFilterLayout(binding)
        layout.setSelectedTagIds(kept)
        layout.setTags(allTags, clearSelection = false)
        if (kept != selected) {
            viewModel.setSelectedTags(kept)
        }
    }
}

internal fun keptTagSelection(selected: Set<String>, availableTagIds: List<String>): Set<String> =
    selected.intersect(availableTagIds.toSet())

internal fun <T> visibleAfterIgnore(
    apps: List<T>,
    ignoredKeys: Set<String>?,
    mode: AppsListComponent.IgnoredAppsMode,
    keyOf: (T) -> String,
): List<T> = when (mode) {
    AppsListComponent.IgnoredAppsMode.SHOW_ALL -> apps
    AppsListComponent.IgnoredAppsMode.HIDE_IGNORED ->
        if (ignoredKeys == null) apps else apps.filter { keyOf(it) !in ignoredKeys }
    AppsListComponent.IgnoredAppsMode.PICK_FOR_IGNORE ->
        if (ignoredKeys == null) emptyList() else apps.filter { keyOf(it) !in ignoredKeys }
}

/** 忽略页的一行。未安装行只有包名和用户号，不带会触发 IPC 的 [AppInfo]。 */
internal sealed class IgnoredAppRow {
    abstract val packageName: String
    abstract val userId: Int

    data class Installed(val app: AppInfo) : IgnoredAppRow() {
        override val packageName: String get() = app.packageName
        override val userId: Int get() = app.userId
    }

    data class Missing(
        override val packageName: String,
        override val userId: Int,
    ) : IgnoredAppRow()
}

internal data class IgnoredAppsPage(
    val rows: List<IgnoredAppRow>,
    /** 忽略键为空。被搜索或芯片筛空时仍为 false。 */
    val noIgnoredKeys: Boolean,
)

internal fun splitIgnoredAppKey(key: String): Pair<String, Int> {
    val at = key.lastIndexOf('@')
    if (at <= 0) return key to 0
    val userId = key.substring(at + 1).toIntOrNull() ?: return key to 0
    return key.substring(0, at) to userId
}

/**
 * 以忽略键为主列表，和已安装目录对齐。
 * 读失败返回 null。目录未加载时不把对不上的键当成未安装。
 * 系统/用户芯片只过滤已安装行；未安装行只按包名参与搜索。
 */
internal fun ignoredAppsPage(
    ignoredKeys: Collection<String>?,
    catalogLoaded: Boolean,
    installed: List<AppInfo>,
    query: String,
    filterTypes: Set<AppFilterType>,
): IgnoredAppsPage? {
    if (ignoredKeys == null) return null
    if (ignoredKeys.isEmpty()) {
        return IgnoredAppsPage(emptyList(), noIgnoredKeys = true)
    }
    val installedByKey = HashMap<String, AppInfo>(installed.size)
    for (app in installed) {
        installedByKey.putIfAbsent(IgnoreAppsConfig.appKey(app.packageName, app.userId), app)
    }
    val installedHits = ArrayList<AppInfo>()
    val missing = ArrayList<IgnoredAppRow>()
    for (key in ignoredKeys.sorted()) {
        val app = installedByKey[key]
        if (app != null) {
            installedHits += app
        } else if (catalogLoaded) {
            val (packageName, userId) = splitIgnoredAppKey(key)
            if (query.isEmpty() || packageName.contains(query, ignoreCase = true)) {
                missing += IgnoredAppRow.Missing(packageName, userId)
            }
        }
    }
    val visibleInstalled = AppFilterHelper.filterApps(installedHits, query, filterTypes)
    val rows = ArrayList<IgnoredAppRow>(visibleInstalled.size + missing.size)
    for (app in visibleInstalled) {
        rows += IgnoredAppRow.Installed(app)
    }
    rows.addAll(missing)
    return IgnoredAppsPage(rows, noIgnoredKeys = false)
}

internal fun sameUserIdSequence(currentIds: List<Int>, nextIds: List<Int>): Boolean {
    return currentIds == nextIds
}

internal fun highlightedUserTab(currentUserId: Int, userIds: List<Int>): Int {
    val index = userIds.indexOf(currentUserId)
    return if (index >= 0) index else 0
}

