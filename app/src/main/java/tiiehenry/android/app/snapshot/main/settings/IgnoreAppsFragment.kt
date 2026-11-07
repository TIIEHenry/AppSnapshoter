package tiiehenry.android.app.snapshot.main.settings

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import androidx.fragment.app.activityViewModels
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SingletonViewModelFactory
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.app.AppFilterHelper
import tiiehenry.android.app.snapshot.app.AppFilterType
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.databinding.FragmentIgnoreAppsBinding
import tiiehenry.android.app.snapshot.databinding.ItemIgnoreAppBinding
import tiiehenry.android.app.snapshot.main.apps.AppsCatalogUi
import tiiehenry.android.app.snapshot.main.selectapp.SelectAppFragment
import tiiehenry.android.app.snapshot.ui.widget.CollapsibleSearchController

/**
 * 忽略应用管理界面
 * 显示已忽略的应用列表，支持添加和移除
 */
class IgnoreAppsFragment : BottomSheetDialogFragment() {

    private var _binding: FragmentIgnoreAppsBinding? = null
    private val binding get() = _binding!!
    private val snapshotViewModel: SnapshotViewModel by activityViewModels {
        SingletonViewModelFactory(SnapshotApp.getViewModel())
    }
    private lateinit var adapter: IgnoredAppsAdapter

    private var allApps: List<AppInfo> = emptyList()
    private var filteredApps: List<AppInfo> = emptyList()
    private var currentFilterType: Set<AppFilterType> = setOf(AppFilterType.SYSTEM, AppFilterType.USER)
    private lateinit var searchController: CollapsibleSearchController

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentIgnoreAppsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupRecyclerView()
        setupSearchView()
        setupFilterChips()
        setupFab()

        snapshotViewModel.appsList.observe(viewLifecycleOwner) { appsMap ->
            allApps = appsMap.orEmpty().values.flatten()
            loadIgnoredApps()
        }
        snapshotViewModel.isAppsLoading.observe(viewLifecycleOwner) { loadIgnoredApps() }
        snapshotViewModel.isAppsCatalogLoaded.observe(viewLifecycleOwner) { loadIgnoredApps() }
        if (snapshotViewModel.isAppsCatalogLoaded.value != true &&
            snapshotViewModel.isAppsLoading.value != true
        ) {
            snapshotViewModel.loadApps()
        }
    }

    private fun isCatalogLoading(): Boolean = AppsCatalogUi.shouldShowLoading(
        catalogLoaded = snapshotViewModel.isAppsCatalogLoaded.value == true,
        isAppsLoading = snapshotViewModel.isAppsLoading.value == true,
        isLocalProcessing = false,
    )

    private fun setupRecyclerView() {
        binding.appsRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        adapter = IgnoredAppsAdapter(
            onItemClick = { appInfo ->
                // 点击不处理，或者可以显示应用详情
            },
            onItemLongClick = { appInfo ->
                showRemoveConfirmDialog(appInfo)
                true
            }
        )
        binding.appsRecyclerView.adapter = adapter
    }

    private fun setupFilterChips() {
        AppFilterHelper.setupFilterChips(binding.chipGroupAppFilter, requireContext()) { filterTypes ->
            currentFilterType = filterTypes
            filterApps(searchController.currentQuery())
        }
    }

    private fun setupSearchView() {
        searchController = CollapsibleSearchController(
            toggle = binding.btnSearchToggle,
            searchField = binding.searchField,
            transitionHost = binding.root,
            onQueryChanged = { query -> filterApps(query) },
            hint = getString(R.string.search_apps_hint)
        )
    }

    private fun setupFab() {
        binding.fabAdd.setOnClickListener {
            showSelectAppDialog()
        }
    }

    private fun loadIgnoredApps() {
        val ignoredKeys = IgnoreAppsConfig.getIgnoredAppKeys()

        if (ignoredKeys.isEmpty()) {
            binding.progressBar.visibility = View.GONE
            binding.tvEmpty.visibility = View.VISIBLE
            adapter.submitList(emptyList())
        } else {
            filterApps(searchController.currentQuery())
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun filterApps(query: String) {
        val ignoredSet = IgnoreAppsConfig.getIgnoredAppKeys().toSet()

        val appsToShow = allApps.filter {
            IgnoreAppsConfig.appKey(it.packageName, it.userId) in ignoredSet
        }

        // 应用筛选器和搜索
        filteredApps = AppFilterHelper.filterApps(appsToShow, query, currentFilterType)
        adapter.submitList(filteredApps)

        // 目录未加载完时没有可显示的已安装应用，不能当成「暂无忽略的应用」
        val loading = isCatalogLoading() && filteredApps.isEmpty()
        binding.progressBar.visibility = if (loading) View.VISIBLE else View.GONE
        binding.tvEmpty.visibility = if (!loading && filteredApps.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showSelectAppDialog() {
        // 显示 SelectAppFragment 作为 BottomSheet，过滤掉已忽略的应用
        val selectAppFragment = SelectAppFragment.newInstanceForIgnoreApps(
            groupId = "ignore_apps"
        ) { selectedApps ->
            // 添加选中的应用到忽略列表
            for (app in selectedApps) {
                IgnoreAppsConfig.addIgnoredApp(app)
            }
            // 刷新列表
            loadIgnoredApps()
        }

        selectAppFragment.show(parentFragmentManager, selectAppFragment.tag)
    }

    private fun showRemoveConfirmDialog(appInfo: AppInfo) {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.remove_ignore_app)
            .setMessage(getString(R.string.remove_ignore_app_confirm, appInfo.label))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                IgnoreAppsConfig.removeIgnoredApp(appInfo.packageName, appInfo.userId)
                loadIgnoredApps()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    /**
     * 已忽略应用列表的 Adapter
     */
    class IgnoredAppsAdapter(
        private val onItemClick: (AppInfo) -> Unit,
        private val onItemLongClick: (AppInfo) -> Boolean
    ) : ListAdapter<AppInfo, IgnoredAppsAdapter.ViewHolder>(AppDiffCallback()) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemIgnoreAppBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return ViewHolder(binding, onItemClick, onItemLongClick)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(getItem(position))
        }

        class ViewHolder(
            private val binding: ItemIgnoreAppBinding,
            private val onItemClick: (AppInfo) -> Unit,
            private val onItemLongClick: (AppInfo) -> Boolean
        ) : RecyclerView.ViewHolder(binding.root) {

            fun bind(appInfo: AppInfo) {
                // 如果未安装，label 会返回 packageName
                binding.appName.text = appInfo.label
                binding.appPackage.text = appInfo.packageName

                // 使用 Glide 加载图标
                Glide.with(binding.root.context)
                    .load(appInfo)
                    .error(android.R.drawable.sym_def_app_icon)
                    .into(binding.appIcon)

                binding.root.setOnClickListener {
                    onItemClick(appInfo)
                }

                binding.root.setOnLongClickListener {
                    onItemLongClick(appInfo)
                }
            }
        }

        private class AppDiffCallback : DiffUtil.ItemCallback<AppInfo>() {
            override fun areItemsTheSame(oldItem: AppInfo, newItem: AppInfo): Boolean {
                return oldItem.packageName == newItem.packageName && oldItem.userId == newItem.userId
            }

            override fun areContentsTheSame(oldItem: AppInfo, newItem: AppInfo): Boolean {
                return oldItem == newItem
            }
        }
    }
}
