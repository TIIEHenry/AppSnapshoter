package tiiehenry.android.app.snapshot.main.launch

import android.view.View
import android.widget.PopupMenu
import android.widget.Toast
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.config.SortConfig
import tiiehenry.android.app.snapshot.databinding.ItemGroupBinding
import tiiehenry.android.app.snapshot.group.AddAppsResultUi
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.main.launch.batch.GroupBatchRestoreDialog
import tiiehenry.android.app.snapshot.main.launch.batch.GroupBatchRestorer
import tiiehenry.android.app.snapshot.main.launch.group.GroupConfigFragment
import tiiehenry.android.app.snapshot.main.launch.group.GroupSettingFragment
import tiiehenry.android.app.snapshot.main.selectapp.SelectAppFragment
import tiiehenry.android.app.snapshot.utils.AppStatusHelper

/**
 * GroupViewHolder 的动作控制器
 * 负责处理按钮点击、导航、批量操作等 UI 事件
 */
class GroupActionsController(
    private val binding: ItemGroupBinding,
    private val viewModel: LauncherViewModel,
    private val snapshotViewModel: SnapshotViewModel,
    private val fragmentManager: androidx.fragment.app.FragmentManager,
    private val onRefresh: (SnapGroup) -> Unit
) {

    private var archiver: GroupBatchArchiver? = null
    private var restorer: GroupBatchRestorer? = null

    private fun resolveGroup(fallback: SnapGroup): SnapGroup =
        snapshotViewModel.resolveGroup(fallback.id, fallback) ?: fallback

    fun setupActions(group: SnapGroup, groupsAdapter: GroupsAdapter, groupViewHolder: GroupsAdapter.GroupViewHolder) {
        archiver = GroupBatchArchiver(binding.root.context, viewModel.viewModelScope, snapshotViewModel) { g ->
            notifyRefreshed(g)
        }
        restorer = GroupBatchRestorer(binding.root.context, snapshotViewModel) { g ->
            notifyRefreshed(g)
        }

        // 标题点击 - 有应用时折叠/展开；空组始终显示加号，不切换折叠。
        // 有查询时不写 MMKV、不改 displayCollapsed。
        binding.groupTitle.setOnClickListener {
            if (groupsAdapter.isBatchRunning) return@setOnClickListener
            if (group.apps.isEmpty()) return@setOnClickListener
            if (groupsAdapter.searchQuery.isNotBlank()) return@setOnClickListener
            group.isCollapsed = !group.isCollapsed
            groupViewHolder.updateCollapseState(group.isCollapsed)
        }

        // 标题长按 - 打开分组设置
        binding.groupTitle.setOnLongClickListener {
            if (groupsAdapter.isBatchRunning) return@setOnLongClickListener true
            GroupSettingFragment.newInstance(resolveGroup(group)) {
                notifyRefreshed(resolveGroup(group))
            }.show(fragmentManager, "GroupConfigFragment")
            true
        }

        // 展开按钮
        binding.expandGroup.setOnClickListener {
            if (groupsAdapter.isBatchRunning) return@setOnClickListener
            if (groupsAdapter.searchQuery.isNotBlank()) return@setOnClickListener
            group.isCollapsed = false
            groupViewHolder.updateCollapseState(group.isCollapsed)
        }

        // 刷新按钮
        binding.btnRefresh.setOnClickListener {
            if (groupsAdapter.isBatchRunning) return@setOnClickListener
            groupViewHolder.refreshItemStatuses()
            snapshotViewModel.refreshGroup(group.id)
        }
        binding.btnRefresh.setOnLongClickListener {
            if (groupsAdapter.isBatchRunning) return@setOnLongClickListener true
            archiver?.showGroupStatistics(resolveGroup(group))
            true
        }

        // 添加应用按钮
        binding.btnAdd.setOnClickListener {
            if (groupsAdapter.isBatchRunning) return@setOnClickListener
            val targetGroupId = group.id
            SelectAppFragment.newInstance(targetGroupId) { appInfos ->
                snapshotViewModel.addAppsToGroup(targetGroupId, appInfos) { result ->
                    notifyRefreshed(resolveGroup(group))
                    AddAppsResultUi.handle(
                        context = binding.root.context,
                        snapshotViewModel = snapshotViewModel,
                        targetGroupId = targetGroupId,
                        result = result,
                        onMembershipChanged = { notifyRefreshed(resolveGroup(group)) },
                    )
                }
            }.show(fragmentManager, "SelectAppFragment")
        }

        // 排序按钮。复用卡片时非自定义排序必须清掉上一组留下的长按。
        binding.btnMove.setOnClickListener { v ->
            if (groupsAdapter.isBatchRunning) return@setOnClickListener
            showSortTypePopupMenu(v, group, groupViewHolder)
        }
        val sortTarget = group
        bindSortLongPress(
            sortTarget.config.sortConfig.sortType,
            sortTarget.id,
            bind = {
                binding.btnMove.setOnLongClickListener {
                    if (groupsAdapter.isBatchRunning) return@setOnLongClickListener true
                    groupViewHolder.toggleSortMode(
                        sortTarget,
                        binding.groupRecyclerView.adapter as GroupItemAdapter,
                    )
                    true
                }
            },
            clear = { binding.btnMove.setOnLongClickListener(null) },
        )

        // 配置按钮。只传 groupId，不把 GroupConfig 或保存回调注进 Fragment 字段。
        binding.btnTune.setOnClickListener {
            if (groupsAdapter.isBatchRunning) return@setOnClickListener
            val targetId = group.id
            listenForGroupConfigSaved(targetId) { notifyRefreshed(resolveGroup(group)) }
            GroupConfigFragment.newInstance(targetId)
                .show(fragmentManager, "GroupShotConfigFragment")
        }

        // 批量操作菜单
        binding.btnBatch.setOnClickListener { anchor ->
            if (groupsAdapter.isBatchRunning) {
                Toast.makeText(anchor.context, R.string.batch_operation_in_progress, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            PopupMenu(anchor.context, anchor).apply {
                menu.add(0, R.id.menu_batch_archive, 0, R.string.group_batch_menu_archive)
                menu.add(0, R.id.menu_batch_restore, 1, R.string.group_batch_menu_restore)
                setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        R.id.menu_batch_archive -> archiver?.archiveAllApps(resolveGroup(group))
                        R.id.menu_batch_restore -> {
                            val current = resolveGroup(group)
                            viewModel.viewModelScope.launch {
                                val members = current.apps
                                withContext(Dispatchers.IO) { AppStatusHelper.refreshRuntimes(members) }
                                GroupBatchRestoreDialog.show(anchor.context, current) { tasks ->
                                    restorer?.execute(current, tasks)
                                }
                            }
                        }
                    }
                    true
                }
                show()
            }
        }
    }

    private fun showSortTypePopupMenu(
        anchor: View,
        group: SnapGroup,
        groupViewHolder: GroupsAdapter.GroupViewHolder
    ) {
        val popup = PopupMenu(anchor.context, anchor)
        val menu = popup.menu
        val sortTypes = listOf(
            SortConfig.SORT_TYPE_DEFAULT to anchor.context.getString(R.string.sort_default),
            SortConfig.SORT_TYPE_NAME_ASC to anchor.context.getString(R.string.sort_name_asc),
            SortConfig.SORT_TYPE_NAME_DESC to anchor.context.getString(R.string.sort_name_desc),
            SortConfig.SORT_TYPE_INSTALL_TIME_ASC to anchor.context.getString(R.string.sort_install_time_asc),
            SortConfig.SORT_TYPE_INSTALL_TIME_DESC to anchor.context.getString(R.string.sort_install_time_desc),
            SortConfig.SORT_TYPE_CUSTOM to anchor.context.getString(R.string.sort_custom)
        )
        val currentSortType = group.config.sortConfig.sortType
        sortTypes.forEachIndexed { index, (type, label) ->
            val item = menu.add(0, type, index, label)
            item.isCheckable = true
            item.isChecked = (type == currentSortType)
        }
        popup.setOnMenuItemClickListener { menuItem ->
            val newSortType = menuItem.itemId
            val current = resolveGroup(group)
            val saved = try {
                current.config.updateGroupData { data ->
                    data.sortConfig.sortType = newSortType
                }
                if (current !== group) group.config.sortConfig.sortType = newSortType
                true
            } catch (e: Exception) {
                Toast.makeText(anchor.context, R.string.group_sort_save_failed, Toast.LENGTH_SHORT).show()
                false
            }
            if (!saved) return@setOnMenuItemClickListener true
            if (newSortType == SortConfig.SORT_TYPE_CUSTOM) {
                binding.btnMove.setOnLongClickListener {
                    val adapter = binding.groupRecyclerView.adapter as GroupItemAdapter
                    groupViewHolder.toggleSortMode(group, adapter)
                    true
                }
            } else {
                binding.btnMove.setOnLongClickListener(null)
                if (groupViewHolder.isSortMode) {
                    val adapter = binding.groupRecyclerView.adapter as GroupItemAdapter
                    groupViewHolder.toggleSortMode(group, adapter)
                }
            }
            notifyRefreshed(resolveGroup(group))
            true
        }
        popup.show()
    }

    private fun notifyRefreshed(group: SnapGroup) {
        onRefresh(group)
        if (viewModel.isSearching) {
            viewModel.rematerializeDisplayed()
        }
    }

    fun updateButtonVisibility(show: Boolean, isEmpty: Boolean = false) {
        binding.btnMove.visibility = if (show) View.VISIBLE else View.GONE
        // 空组加号入口在 empty_layout，toolbar btnAdd 必须 GONE，避免双加号
        binding.btnAdd.visibility = if (show && !isEmpty) View.VISIBLE else View.GONE
        binding.btnTune.visibility = if (show) View.VISIBLE else View.GONE
        binding.btnRefresh.visibility = if (show) View.VISIBLE else View.GONE
        binding.btnBatch.visibility = if (show) View.VISIBLE else View.GONE
        binding.btnConfirm.visibility = if (show) View.GONE else View.VISIBLE
    }

    fun setBatchRunning(running: Boolean) {
        binding.btnBatch.isEnabled = !running
        binding.btnRefresh.isEnabled = !running
        binding.btnAdd.isEnabled = !running
        binding.btnMove.isEnabled = !running
        binding.btnTune.isEnabled = !running
        binding.root.alpha = if (running) 0.7f else 1f
    }

    /**
     * 保存结果走 Fragment Result，不把回调写进 [GroupConfigFragment] 的字段。
     * 同一 FragmentManager 上只有一个监听，各卡片的刷新放在 [groupConfigRefreshers]。
     */
    private fun listenForGroupConfigSaved(groupId: String, refresh: () -> Unit) {
        val owner = binding.root.findViewTreeLifecycleOwner() ?: return
        groupConfigRefreshers[groupId] = refresh
        fragmentManager.setFragmentResultListener(
            GroupConfigFragment.REQUEST_KEY,
            owner,
        ) { _, result ->
            val savedId = result.getString(GroupConfigFragment.RESULT_GROUP_ID)
                ?: return@setFragmentResultListener
            groupConfigRefreshers[savedId]?.invoke()
        }
    }

}

private val groupConfigRefreshers = mutableMapOf<String, () -> Unit>()

/** 自定义排序绑定本次分组；其它排序类型必须清空长按，避免复用卡片写到上一组。 */
internal fun bindSortLongPress(
    sortType: Int,
    groupId: String,
    bind: (groupId: String) -> Unit,
    clear: () -> Unit,
) {
    if (sortType == SortConfig.SORT_TYPE_CUSTOM) {
        bind(groupId)
    } else {
        clear()
    }
}
