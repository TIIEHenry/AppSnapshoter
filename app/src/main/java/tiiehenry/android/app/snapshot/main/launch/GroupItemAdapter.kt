package tiiehenry.android.app.snapshot.main.launch

import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.lifecycle.viewModelScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.manage.ArchiveManager
import tiiehenry.android.app.snapshot.archive.manage.ArchiveMutation
import tiiehenry.android.app.snapshot.archive.make.SnapshotWarning
import tiiehenry.android.app.snapshot.archive.make.snapshotWarningsText
import tiiehenry.android.app.snapshot.main.launch.makearchive.SnapshotCreator
import tiiehenry.android.app.snapshot.databinding.ItemAppBinding
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.main.launch.popup.ArchiveItemAdapter
import tiiehenry.android.app.snapshot.main.launch.group.item.PackageStatus
import tiiehenry.android.app.snapshot.main.launch.popup.ArchiveItemPopupMenu
import tiiehenry.android.app.snapshot.ui.loadAppIcon
import tiiehenry.android.app.snapshot.ui.widget.TextHighlight
import tiiehenry.android.app.snapshot.utils.AppStatusHelper
import tiiehenry.android.app.snapshot.utils.GridClickAction
import tiiehenry.android.app.snapshot.utils.InstallState
import tiiehenry.android.app.snapshot.utils.gridClickAction

/**
 * 分组应用列表适配器
 * @param groupsHolder 分组 ViewHolder
 * @param groupsAdapter 分组适配器
 * @param viewModel ViewModel
 * @param group 所属分组
 * @param onItemUpdated 项目更新回调
 */
class GroupItemAdapter(
    private val groupsHolder: GroupsAdapter.GroupViewHolder,
    private val groupsAdapter: GroupsAdapter,
    private val viewModel: LauncherViewModel,
    private val snapshotViewModel: SnapshotViewModel,
    var group: SnapGroup,
    private var batchRunning: Boolean = false,
    private val onItemUpdated: (GroupItemAdapter, ArchivedApp) -> Unit = { _, _ -> }
) : ListAdapter<GroupAppRow, GroupItemAdapter.ViewHolder>(ItemDiffCallback()) {

    fun submitApps(apps: List<ArchivedApp>) {
        val rows = apps.map { GroupAppRow(it, captureAppCellSnapshot(it)) }
        submitList(rows)
        if (rows.any { it.snapshot.packageStatus == PackageStatus.UNKNOWN }) scheduleStatusRecheck()
    }

    /** 用已发布的运行状态重建格子快照；内容变了的格子才重新 bind。不发 IPC。 */
    fun resubmit() {
        submitApps(currentList.map { it.app })
    }

    /** 在 IO 线程重查 [apps] 的运行状态，再 [resubmit]。 */
    fun refreshStatuses(apps: List<ArchivedApp> = currentList.map { it.app }) {
        viewModel.viewModelScope.launch {
            withContext(Dispatchers.IO) { AppStatusHelper.refreshRuntimes(apps) }
            resubmit()
        }
    }

    private var statusRecheck: Job? = null

    /**
     * Root 服务未连接时状态只能记为未知；在后台等服务连上再查一个，查到了就刷新整组格子（AS-34.3）。
     */
    private fun scheduleStatusRecheck() {
        if (statusRecheck?.isActive == true) return
        statusRecheck = viewModel.viewModelScope.launch {
            repeat(STATUS_RECHECK_ATTEMPTS) {
                delay(STATUS_RECHECK_DELAY_MS)
                val probe = currentList.firstOrNull { it.snapshot.packageStatus == PackageStatus.UNKNOWN }?.app
                    ?: return@launch
                val state = withContext(Dispatchers.IO) { probe.refreshRuntime().installState }
                if (state != InstallState.UNKNOWN) {
                    refreshStatuses()
                    return@launch
                }
            }
        }
    }

    var itemTouchHelper: ItemTouchHelper? = null

    fun setBatchRunning(running: Boolean) {
        if (batchRunning == running) return
        batchRunning = running
        notifyDataSetChanged()
    }

    fun updateHighlight() {
        if (itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_HIGHLIGHT)
        }
    }

    fun searchQuery(): String = groupsAdapter.searchQuery

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_HIGHLIGHT)) {
            holder.adapter = this
            holder.bindHighlight(getItem(position).snapshot)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemAppBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.adapter = this
        holder.bind(getItem(position))
        if (groupsHolder.isSortMode) {
            holder.setupDragOnTouch()
        } else {
            holder.clearDragOnTouch()
        }
    }

    /**
     * 格子来自所有分组卡片共用的回收池，会被别的卡片复用：[adapter] 每次 bind 时换成当前适配器。
     * 快照、恢复、删除要用格子里这个应用自己的分组（[groupOf]），不能用卡片当前显示的分组；
     * 操作开始时取下 [adapter]，异步回来后只在那张卡片仍显示该分组时刷新它（[refreshCard]）。
     */
    class ViewHolder(
        private val binding: ItemAppBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        lateinit var adapter: GroupItemAdapter
        private val groupsHolder get() = adapter.groupsHolder
        private val viewModel get() = adapter.viewModel
        private val snapshotViewModel get() = adapter.snapshotViewModel
        private fun isBatchRunning() = adapter.batchRunning

        /** 扫描出 [item] 的那个分组的当前实例。 */
        private fun groupOf(item: ArchivedApp): SnapGroup =
            snapshotViewModel.resolveGroup(item.group.id, item.group) ?: item.group

        private fun refreshCard(host: GroupItemAdapter, item: ArchivedApp) {
            val group = groupOf(item)
            if (host.group.id != group.id) return
            host.groupsHolder.refresh(group, host.groupsHolder.binding.groupRecyclerView)
        }

        fun bindHighlight(snapshot: AppCellSnapshot) {
            val query = adapter.searchQuery().trim()
            binding.appName.text = TextHighlight.highlight(binding.root.context, snapshot.label, query)
        }

        /** 角标、运行标记和名称都取提交时的 [AppCellSnapshot]，bind 不发 IPC。 */
        fun bind(row: GroupAppRow) {
            val item = row.app
            bindHighlight(row.snapshot)
            binding.appIcon.loadAppIcon(item.appInfo)
            updateStatusIndicator(row.snapshot.packageStatus)
            updateRunningIndicator(row.snapshot.running)
            updateLockIndicator(item)
            setupClickListeners(item)
            val running = isBatchRunning()
            binding.root.alpha = if (running) 0.5f else 1f
            binding.root.isEnabled = !running
        }

        /** 恢复等操作结束后在后台重查这一项，结果经 [resubmit] 回到格子。 */
        private fun refreshAfterChange(item: ArchivedApp) {
            adapter.refreshStatuses(listOf(item))
        }

        /**
         * 设置点击监听器
         */
        private fun setupClickListeners(item: ArchivedApp) {
            binding.root.setOnClickListener { handleItemClick(item) }
            binding.root.setOnLongClickListener { handleItemLongClick(item) }
        }

        /**
         * 处理点击事件
         */
        private fun handleItemClick(item: ArchivedApp) {
            if (groupsHolder.isSortMode || isBatchRunning()) return
            val host = adapter

            viewModel.viewModelScope.launch {
                val state = withContext(Dispatchers.IO) { item.refreshRuntime().installState }
                if (host.groupsHolder.isSortMode || host.batchRunning) return@launch
                when (gridClickAction(state)) {
                    GridClickAction.LAUNCH -> launchApp(item.appInfo.packageName, item.appInfo.userId)
                    GridClickAction.RESTORE_LATEST -> performArchiveRestore(
                        ArchiveRestoreGesture.UNINSTALLED_GRID,
                        clickedArchiveName = null,
                        actions = restoreActions(item, null),
                    )
                    GridClickAction.REPORT_UNKNOWN -> Toast.makeText(
                        binding.root.context,
                        R.string.group_install_state_unknown,
                        Toast.LENGTH_LONG
                    ).show()
                }
                host.resubmit()
            }
        }

        private fun restoreActions(
            item: ArchivedApp,
            archiveItem: ArchiveItem?,
        ): ArchiveRestoreActions {
            return object : ArchiveRestoreActions {
                override fun restoreSelected(archiveName: String) {
                    val selected = archiveItem ?: return
                    viewModel.onArchiveRestoreClicked(
                        binding.root.context,
                        item,
                        selected,
                    ) { refreshAfterChange(item) }
                }

                override fun restoreLatest() {
                    val group = groupOf(item)
                    viewModel.onGroupItemClicked(
                        binding.root.context,
                        group.id,
                        group.mmkv,
                        item.appInfo.packageName,
                        item,
                    ) { refreshAfterChange(item) }
                }
            }
        }

        /**
         * 处理长按事件
         */
        private fun handleItemLongClick(item: ArchivedApp): Boolean {
            if (isBatchRunning()) return false
            if (!groupsHolder.isSortMode) {
                showPopupMenu(item)
            }
            return !groupsHolder.isSortMode
        }

        private fun updateStatusIndicator(status: PackageStatus) {
            binding.appStatusIndicator.visibility = android.view.View.VISIBLE
            val iconRes = when (status) {
                PackageStatus.NOT_INSTALLED -> R.drawable.ic_status_not_installed
                PackageStatus.INSTALLED -> R.drawable.ic_status_installed
                PackageStatus.CAN_UPDATE -> R.drawable.ic_status_can_update
                PackageStatus.UNKNOWN -> R.drawable.ic_status_unknown
            }
            binding.appStatusIndicator.setImageResource(iconRes)
        }

        /**
         * 更新运行状态指示器
         */
        private fun updateRunningIndicator(running: Boolean) {
            binding.appRunIndicator.visibility = if (running) {
                android.view.View.VISIBLE
            } else {
                android.view.View.GONE
            }
        }

        /**
         * 更新锁定状态指示器
         */
        private fun updateLockIndicator(item: ArchivedApp) {
            val isLocked = groupOf(item).config.isLocked(item.appInfo.packageName)
            binding.appLockIndicator.visibility = if (isLocked) {
                android.view.View.VISIBLE
            } else {
                android.view.View.GONE
            }
        }

        // 设置拖拽触摸监听
        fun setupDragOnTouch() {
            binding.root.setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_DOWN) {
                    adapter.itemTouchHelper?.startDrag(this)
                    true
                } else {
                    false
                }
            }
        }

        // 清除拖拽触摸监听
        fun clearDragOnTouch() {
            binding.root.setOnTouchListener(null)
        }

        private fun showPopupMenu(item: ArchivedApp) {
            val archiveItemPopupMenu = ArchiveItemPopupMenu(
                binding.root.context,
                groupsHolder.fragmentManager,
                viewModel.viewModelScope
            )

            archiveItemPopupMenu.showPopupMenu(
                anchor = binding.root,
                item = item,
                group = groupOf(item),
                callback = popupMenuCallback(adapter)
            )
        }

        private fun popupMenuCallback(host: GroupItemAdapter) = object : ArchiveItemPopupMenu.Callback {
            override fun onArchiveItemClick(
                item: ArchivedApp,
                archiveItem: ArchiveItem,
                needConfirm: Boolean,
                archiveAdapter: ArchiveItemAdapter
            ) {
                if (needConfirm) {
                    showRestoreConfirmDialog(item, archiveItem, archiveAdapter)
                } else {
                    performArchiveRestore(
                        ArchiveRestoreGesture.ICON,
                        archiveItem.name,
                        restoreActions(item, archiveItem),
                    )
                }
            }

            private fun showRestoreConfirmDialog(
                item: ArchivedApp,
                archiveItem: ArchiveItem,
                archiveAdapter: ArchiveItemAdapter
            ) {
                androidx.appcompat.app.AlertDialog.Builder(binding.root.context)
                    .setTitle(R.string.group_confirm_action)
                    .setMessage(binding.root.context.getString(R.string.group_restore_confirm, archiveItem.name))
                    .setPositiveButton(R.string.confirm) { _, _ ->
                        performArchiveRestore(
                            ArchiveRestoreGesture.CONFIRM,
                            archiveItem.name,
                            restoreActions(item, archiveItem),
                        )
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .setNeutralButton(R.string.delete) { _, _ ->
                        deleteArchive(item, archiveItem, archiveAdapter)
                    }
                    .show()
            }

            override fun deleteArchive(
                item: ArchivedApp,
                archiveItem: ArchiveItem,
                archiveAdapter: ArchiveItemAdapter
            ) {
                viewModel.viewModelScope.launch {
                    val result = ArchiveManager.deleteArchive(item, archiveItem)
                    val ui = archiveMutationUi(
                        result,
                        R.string.group_archive_deleted_success,
                        snapshotViewModel.batchBusyMessageRes(),
                    )
                    if (ui.refreshGrid) {
                        // 删除成功后从列表中移除该项
                        val currentList = archiveAdapter.currentList.toMutableList()
                        currentList.removeAll { it.name == archiveItem.name }
                        archiveAdapter.submitList(currentList) {
                            archiveAdapter.notifyDataSetChanged()
                        }
                        ArchiveManager.reloadArchives(item, true)
                    } else if (result == ArchiveMutation.Locked) {
                        // 菜单里的锁定状态过期了：按磁盘重载，让锁标记跟上。
                        ArchiveManager.reloadArchives(item, true)
                        archiveAdapter.submitList(ArchiveManager.getSortedArchives(item))
                    }
                    Toast.makeText(binding.root.context, ui.messageRes, Toast.LENGTH_SHORT).show()
                    if (ui.refreshGrid) refreshCard(host, item)
                }
            }

            override fun onAdvancedRestoreClick(
                item: ArchivedApp,
                archiveItem: ArchiveItem,
                selectedTypes: Set<String>
            ) {
                viewModel.onAdvancedRestoreClicked(
                    binding.root.context,
                    item,
                    archiveItem,
                    selectedTypes,
                    { refreshAfterChange(item) }
                )
            }

            override fun onCreateSnapshot(item: ArchivedApp) {
                viewModel.viewModelScope.launch {
                    val state = withContext(Dispatchers.IO) { item.refreshRuntime().installState }
                    if (state != InstallState.INSTALLED) {
                        Toast.makeText(
                            binding.root.context,
                            if (state == InstallState.UNKNOWN) R.string.group_install_state_unknown_no_snapshot
                            else R.string.group_app_not_installed_no_snapshot,
                            Toast.LENGTH_SHORT
                        ).show()
                        host.resubmit()
                        return@launch
                    }
                    createSnapshot(host, item)
                }
            }

            override fun onClearAllArchives(item: ArchivedApp, onComplete: () -> Unit) {
                clearAllArchives(host, item, onComplete)
            }

            override fun onDeleteApp(item: ArchivedApp, onComplete: () -> Unit) {
                deleteAppCompletely(host, item, onComplete)
            }

            override fun onLockStateChanged(item: ArchivedApp, isLocked: Boolean) {
                refreshCard(host, item)
                snapshotViewModel.loadGroups()
            }
        }


        private fun clearAllArchives(host: GroupItemAdapter, item: ArchivedApp, onComplete: () -> Unit) {
            viewModel.viewModelScope.launch {
                val result = ArchiveManager.clearAllArchives(item)
                val ui = archiveMutationUi(
                    result,
                    R.string.group_delete_archive_success,
                    snapshotViewModel.batchBusyMessageRes(),
                )
                Toast.makeText(binding.root.context, ui.messageRes, Toast.LENGTH_SHORT).show()
                if (result is ArchiveMutation.Done) ArchiveManager.reloadArchives(item, true)
                if (ui.refreshGrid) refreshCard(host, item)
                onComplete()
            }
        }

        private fun deleteAppCompletely(host: GroupItemAdapter, item: ArchivedApp, onComplete: () -> Unit) {
            viewModel.viewModelScope.launch {
                val group = groupOf(item)
                val result = ArchiveManager.deleteAppCompletely(item, group)
                val ui = archiveMutationUi(
                    result,
                    R.string.group_delete_app_success,
                    snapshotViewModel.batchBusyMessageRes(),
                )
                Toast.makeText(binding.root.context, ui.messageRes, Toast.LENGTH_SHORT).show()
                if (result !is ArchiveMutation.HasInstances) {
                    applyDeleteAppResult(
                        success = ui.refreshGrid,
                        group = group,
                        item = item,
                        refresh = { refreshCard(host, item) },
                        loadGroups = { snapshotViewModel.loadGroups() },
                    )
                }
                onComplete()
            }
        }

        private fun launchApp(packageName: String, userId: Int) {
            val context = binding.root.context
            val success = AppStatusHelper.launchApp(packageName, userId)
            if (!success) {
                Toast.makeText(context, R.string.group_cannot_launch_app, Toast.LENGTH_SHORT).show()
            }
        }

        /**
         * 创建应用快照
         */
        private fun createSnapshot(host: GroupItemAdapter, item: ArchivedApp) {
            val currentGroup = groupOf(item)
            val snapshotCreator = SnapshotCreator(binding.root.context, viewModel.viewModelScope)
            snapshotCreator.createSnapshot(item, currentGroup, object : SnapshotCreator.Callback {
                override fun onSuccess(warnings: List<SnapshotWarning>) {
                    val ctx = binding.root.context
                    if (warnings.isEmpty()) {
                        Toast.makeText(ctx, R.string.snapshot_single_success, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(
                            ctx,
                            ctx.getString(
                                R.string.snapshot_saved_with_warnings,
                                item.appInfo.packageName,
                                snapshotWarningsText(ctx, warnings),
                            ),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }

                override fun onError(e: Exception) {
                    Toast.makeText(
                        binding.root.context,
                        binding.root.context.getString(
                            R.string.snapshot_single_failed,
                            e.message ?: e.javaClass.simpleName
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                }

                override fun onFinish() {
                    refreshCard(host, item)
                    viewModel.rematerializeDisplayed()
                    snapshotViewModel.loadGroups()
                }
            })
        }
    }

    companion object {
        private const val PAYLOAD_HIGHLIGHT = "highlight"
        private const val STATUS_RECHECK_ATTEMPTS = 3
        private const val STATUS_RECHECK_DELAY_MS = 1500L
    }

    private class ItemDiffCallback : DiffUtil.ItemCallback<GroupAppRow>() {
        override fun areItemsTheSame(oldItem: GroupAppRow, newItem: GroupAppRow): Boolean {
            return appCellItemsTheSame(oldItem.snapshot, newItem.snapshot)
        }

        override fun areContentsTheSame(oldItem: GroupAppRow, newItem: GroupAppRow): Boolean {
            return appCellContentsTheSame(oldItem.snapshot, newItem.snapshot)
        }
    }
}

/** 删档、清空或完全删除成功才提交分组网格；失败不刷新角标；包目录被占用时只提示占用，不报删除失败。有实例时只提示先删实例。 */
internal data class ArchiveMutationUi(val refreshGrid: Boolean, @StringRes val messageRes: Int)

internal fun archiveMutationUi(
    result: ArchiveMutation,
    @StringRes successRes: Int,
    @StringRes busyRes: Int,
): ArchiveMutationUi = when (result) {
    ArchiveMutation.Busy -> ArchiveMutationUi(refreshGrid = false, messageRes = busyRes)
    ArchiveMutation.Locked -> ArchiveMutationUi(refreshGrid = false, messageRes = R.string.archive_delete_locked)
    ArchiveMutation.HasInstances ->
        ArchiveMutationUi(refreshGrid = false, messageRes = R.string.archive_delete_all_has_instances)
    is ArchiveMutation.Done ->
        if (result.success) ArchiveMutationUi(refreshGrid = true, messageRes = successRes)
        else ArchiveMutationUi(refreshGrid = false, messageRes = R.string.group_delete_failed)
}

/** 彻底删除失败时不改成员、不 refresh、不 loadGroups，因此也不会重写已保存的自定义排序。 */
internal fun applyDeleteAppResult(
    success: Boolean,
    group: SnapGroup,
    item: ArchivedApp,
    refresh: () -> Unit,
    loadGroups: () -> Unit,
) {
    if (!success) return
    group.removeApp(item)
    refresh()
    loadGroups()
}