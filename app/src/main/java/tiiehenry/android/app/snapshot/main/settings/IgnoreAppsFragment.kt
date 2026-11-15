package tiiehenry.android.app.snapshot.main.settings

import android.app.AlertDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.app.AppFilterHelper
import tiiehenry.android.app.snapshot.app.AppFilterType
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.databinding.FragmentIgnoreAppsBinding
import tiiehenry.android.app.snapshot.databinding.ItemIgnoreAppBinding
import tiiehenry.android.app.snapshot.main.apps.AppsCatalogEnsureLoop
import tiiehenry.android.app.snapshot.main.apps.AppsCatalogUi
import tiiehenry.android.app.snapshot.main.apps.IgnoredAppRow
import tiiehenry.android.app.snapshot.main.apps.IgnoredAppsPage
import tiiehenry.android.app.snapshot.main.apps.ignoredAppsPage
import tiiehenry.android.app.snapshot.main.selectapp.SelectAppFragment
import tiiehenry.android.app.snapshot.ui.clearAppIcon
import tiiehenry.android.app.snapshot.ui.loadAppIcon
import tiiehenry.android.app.snapshot.ui.widget.CollapsibleSearchController

/**
 * 忽略应用管理界面
 * 显示已忽略的应用列表，支持添加和移除
 */
class IgnoreAppsFragment : BottomSheetDialogFragment() {

    private var _binding: FragmentIgnoreAppsBinding? = null
    private val binding get() = _binding!!
    private val snapshotViewModel: SnapshotViewModel get() = SnapshotApp.getViewModel()
    private lateinit var adapter: IgnoredAppsAdapter
    private var catalogEnsure: AppsCatalogEnsureLoop? = null

    private var allApps: List<AppInfo> = emptyList()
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

        val loop = AppsCatalogEnsureLoop(viewLifecycleOwner.lifecycleScope, snapshotViewModel)
        catalogEnsure = loop

        snapshotViewModel.appsList.observe(viewLifecycleOwner) { appsMap ->
            allApps = appsMap.orEmpty().values.flatten()
            loadIgnoredApps()
        }
        snapshotViewModel.isAppsLoading.observe(viewLifecycleOwner) { loadIgnoredApps() }
        snapshotViewModel.isAppsCatalogLoaded.observe(viewLifecycleOwner) { loaded ->
            if (loaded == true) loop.clearAttempts()
            loadIgnoredApps()
        }
        loop.start(resetAttempts = false)
    }

    override fun onResume() {
        super.onResume()
        catalogEnsure?.start(resetAttempts = true)
    }

    private fun isCatalogLoading(): Boolean = AppsCatalogUi.shouldShowLoading(
        catalogLoaded = snapshotViewModel.isAppsCatalogLoaded.value == true,
        isAppsLoading = snapshotViewModel.isAppsLoading.value == true,
        isLocalProcessing = false,
    )

    private fun setupRecyclerView() {
        binding.appsRecyclerView.layoutManager = LinearLayoutManager(requireContext())
        adapter = IgnoredAppsAdapter(
            onItemLongClick = { packageName, userId, label ->
                showRemoveConfirmDialog(packageName, userId, label)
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
        binding.btnResetIgnored.setOnClickListener { confirmResetIgnoredApps() }
        binding.fabAdd.setOnClickListener {
            if (IgnoreAppsConfig.ignoredKeySetOrNull() == null) {
                confirmResetIgnoredApps()
            } else {
                showSelectAppDialog()
            }
        }
    }

    private fun loadIgnoredApps() {
        val query = if (::searchController.isInitialized) searchController.currentQuery() else ""
        renderIgnoredApps(query)
    }

    private fun filterApps(query: String) {
        renderIgnoredApps(query)
    }

    private fun renderIgnoredApps(query: String) {
        val page = ignoredAppsPage(
            ignoredKeys = IgnoreAppsConfig.ignoredKeySetOrNull(),
            catalogLoaded = snapshotViewModel.isAppsCatalogLoaded.value == true,
            installed = allApps,
            query = query,
            filterTypes = currentFilterType,
        )
        if (page == null) {
            showReadFailure()
            return
        }
        showPage(page)
    }

    private fun showReadFailure() {
        adapter.submitList(emptyList())
        binding.appsRecyclerView.visibility = View.GONE
        binding.tvEmpty.visibility = View.GONE
        binding.progressBar.visibility = View.GONE
        binding.readFailureGroup.visibility = View.VISIBLE
    }

    private fun showPage(page: IgnoredAppsPage) {
        binding.readFailureGroup.visibility = View.GONE
        adapter.submitList(page.rows)
        val loading = !page.noIgnoredKeys && page.rows.isEmpty() && isCatalogLoading()
        binding.progressBar.visibility = if (loading) View.VISIBLE else View.GONE
        binding.tvEmpty.visibility = if (page.noIgnoredKeys) View.VISIBLE else View.GONE
        binding.appsRecyclerView.visibility = if (loading || page.noIgnoredKeys) View.GONE else View.VISIBLE
    }

    private fun showSelectAppDialog() {
        val selectAppFragment = SelectAppFragment.newInstanceForIgnoreApps(
            groupId = "ignore_apps"
        ) { selectedApps ->
            for (app in selectedApps) {
                IgnoreAppsConfig.addIgnoredApp(app)
            }
            loadIgnoredApps()
        }

        selectAppFragment.show(parentFragmentManager, selectAppFragment.tag)
    }

    private fun confirmResetIgnoredApps() {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ignore_apps_reset_title)
            .setMessage(R.string.ignore_apps_reset_message)
            .setPositiveButton(R.string.ignore_apps_reset) { _, _ ->
                IgnoreAppsConfig.resetFailedIgnoredApps()
                loadIgnoredApps()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showRemoveConfirmDialog(packageName: String, userId: Int, label: String) {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.remove_ignore_app)
            .setMessage(getString(R.string.remove_ignore_app_confirm, label))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                IgnoreAppsConfig.removeIgnoredApp(packageName, userId)
                loadIgnoredApps()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        catalogEnsure = null
        _binding = null
    }

    /**
     * 已忽略应用列表的 Adapter
     */
    private class IgnoredAppsAdapter(
        private val onItemLongClick: (packageName: String, userId: Int, label: String) -> Boolean
    ) : ListAdapter<IgnoredAppRow, IgnoredAppsAdapter.ViewHolder>(RowDiffCallback()) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemIgnoreAppBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return ViewHolder(binding, onItemLongClick)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(getItem(position))
        }

        class ViewHolder(
            private val binding: ItemIgnoreAppBinding,
            private val onItemLongClick: (packageName: String, userId: Int, label: String) -> Boolean
        ) : RecyclerView.ViewHolder(binding.root) {

            fun bind(row: IgnoredAppRow) {
                when (row) {
                    is IgnoredAppRow.Installed -> {
                        val appInfo = row.app
                        binding.appName.text = appInfo.label
                        binding.appPackage.text = appInfo.packageName
                        binding.appIcon.loadAppIcon(appInfo)
                        binding.root.setOnLongClickListener {
                            onItemLongClick(appInfo.packageName, appInfo.userId, appInfo.label)
                        }
                    }
                    is IgnoredAppRow.Missing -> {
                        binding.appName.text = row.packageName
                        binding.appPackage.text = binding.root.context.getString(
                            R.string.ignore_apps_not_installed_detail,
                            row.userId,
                        )
                        binding.appIcon.clearAppIcon()
                        binding.root.setOnLongClickListener {
                            onItemLongClick(row.packageName, row.userId, row.packageName)
                        }
                    }
                }
            }
        }

        private class RowDiffCallback : DiffUtil.ItemCallback<IgnoredAppRow>() {
            override fun areItemsTheSame(oldItem: IgnoredAppRow, newItem: IgnoredAppRow): Boolean {
                return oldItem.packageName == newItem.packageName && oldItem.userId == newItem.userId
            }

            override fun areContentsTheSame(oldItem: IgnoredAppRow, newItem: IgnoredAppRow): Boolean {
                return when {
                    oldItem is IgnoredAppRow.Installed && newItem is IgnoredAppRow.Installed ->
                        oldItem.app == newItem.app
                    oldItem is IgnoredAppRow.Missing && newItem is IgnoredAppRow.Missing -> true
                    else -> false
                }
            }
        }
    }
}
