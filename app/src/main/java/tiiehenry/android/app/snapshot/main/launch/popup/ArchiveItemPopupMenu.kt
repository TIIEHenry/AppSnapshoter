package tiiehenry.android.app.snapshot.main.launch.popup

import android.app.AlertDialog
import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Process
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import android.widget.Toast
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.recyclerview.widget.LinearLayoutManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.main.launch.app.AppConfigFragment
import tiiehenry.android.app.snapshot.archive.manage.ArchiveManager
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.databinding.LayoutPopupMenuBinding
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.instance.InstanceSheet
import tiiehenry.android.app.snapshot.utils.AppDetailsLauncher
import tiiehenry.android.app.snapshot.utils.AppDetailsRoute
import tiiehenry.android.app.snapshot.utils.InstallState
import tiiehenry.android.app.snapshot.utils.resolveAppDetailsRoute
import tiiehenry.android.app.snapshot.utils.userIdFromHandleText
import tiiehenry.android.app.snapshot.utils.userIdFromUid

/**
 * 弹出菜单帮助类
 * 负责管理应用项的长按弹出菜单
 */
class ArchiveItemPopupMenu(
    private val context: Context,
    private val fragmentManager: FragmentManager,
    private val coroutineScope: CoroutineScope
) {

    /**
     * 弹出菜单回调接口
     */
    interface Callback {
        fun onArchiveItemClick(
            item: ArchivedApp,
            archiveItem: ArchiveItem,
            needConfirm: Boolean,
            archiveAdapter: ArchiveItemAdapter
        )
        fun onAdvancedRestoreClick(
            item: ArchivedApp,
            archiveItem: ArchiveItem,
            selectedTypes: Set<String>
        )

        fun onCreateSnapshot(item: ArchivedApp)
        fun onClearAllArchives(item: ArchivedApp, onComplete: () -> Unit)
        fun onDeleteApp(item: ArchivedApp, onComplete: () -> Unit)
        fun onLockStateChanged(item: ArchivedApp, isLocked: Boolean)
        fun deleteArchive(
            item: ArchivedApp,
            archiveItem: ArchiveItem,
            archiveAdapter: ArchiveItemAdapter
        )
    }

    /**
     * 显示弹出菜单
     * @param anchor 锚点视图
     * @param item 应用快照项
     * @param group 所属组
     * @param callback 菜单操作回调
     */
    fun showPopupMenu(
        anchor: View,
        item: ArchivedApp,
        group: SnapGroup,
        callback: Callback
    ) {
        val popupBinding = LayoutPopupMenuBinding.inflate(LayoutInflater.from(context))
        // PopupWindow has a separate view tree; pass the host lifetime to async actions.
        popupBinding.root.setViewTreeLifecycleOwner(anchor.findViewTreeLifecycleOwner())
        val popupWindow = PopupWindow(
            popupBinding.root,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

        // 设置背景和点击外部消失
        popupWindow.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popupWindow.isOutsideTouchable = true
        popupWindow.isFocusable = true
        popupWindow.elevation = 16f * context.resources.displayMetrics.density

        // 设置存档列表
        val archiveItemAdapter = setupArchiveList(popupBinding, item, callback, popupWindow) {
            reposition(popupWindow, popupBinding, anchor)
        }

        // 设置按钮点击事件
        setupButtonListeners(
            popupBinding,
            item,
            group,
            popupWindow,
            archiveItemAdapter,
            callback
        )

        val placement = measurePlacement(popupBinding, anchor)
        popupWindow.height = placement.height
        popupWindow.showAsDropDown(anchor, 0, dropDownYOffset(anchor, placement))
    }

    /** 列表异步重载后高度会变，重新决定朝向和列表高度。 */
    private fun reposition(popupWindow: PopupWindow, popupBinding: LayoutPopupMenuBinding, anchor: View) {
        if (!popupWindow.isShowing || !anchor.isAttachedToWindow) return
        val placement = measurePlacement(popupBinding, anchor)
        popupWindow.update(anchor, 0, dropDownYOffset(anchor, placement), -1, placement.height)
    }

    private fun dropDownYOffset(anchor: View, placement: PopupPlacement): Int =
        if (placement.above) -(anchor.height + placement.height) else 0

    private fun measurePlacement(popupBinding: LayoutPopupMenuBinding, anchor: View): PopupPlacement {
        val frame = Rect()
        anchor.getWindowVisibleDisplayFrame(frame)
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val list = popupBinding.archiveList
        list.layoutParams = list.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
        val content = popupBinding.root
        val widthSpec = View.MeasureSpec.makeMeasureSpec(frame.width(), View.MeasureSpec.AT_MOST)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        content.measure(widthSpec, heightSpec)
        val placement = placePopup(
            contentHeight = content.measuredHeight,
            listHeight = list.measuredHeight,
            spaceAbove = location[1] - frame.top,
            spaceBelow = frame.bottom - (location[1] + anchor.height),
            minListHeight = (MIN_LIST_HEIGHT_DP * context.resources.displayMetrics.density).toInt(),
        )
        placement.listHeight?.let { fixed ->
            list.layoutParams = list.layoutParams.apply { height = fixed }
        }
        return placement
    }

    /**
     * 设置按钮监听器
     */
    private fun setupButtonListeners(
        popupBinding: LayoutPopupMenuBinding,
        item: ArchivedApp,
        group: SnapGroup,
        popupWindow: PopupWindow,
        archiveItemAdapter: ArchiveItemAdapter,
        callback: Callback
    ) {
        // 锁定按钮 - 如果锁定在 GroupConfig.lockedList 中添加包名，否则移除
        val packageName = item.appInfo.packageName
        val isLocked = group.config.isLocked(packageName)
        fun updateLockIcon(isLocked: Boolean) {
            popupBinding.btnLock.setImageResource(
                if (isLocked) R.drawable.lock_open_minus_outline else R.drawable.lock_plus_outline
            )
        }
        updateLockIcon(isLocked)
        popupBinding.btnLock.setOnClickListener {
            val newLockState = !isLocked
            val config = group.config
            try {
                config.updateGroupData { data ->
                    if (data.lockedList == null) data.lockedList = java.util.ArrayList()
                    if (isLocked) {
                        data.lockedList.remove(packageName)
                    } else if (!data.lockedList.contains(packageName)) {
                        data.lockedList.add(packageName)
                    }
                }
            } catch (e: Exception) {
                Toast.makeText(context, R.string.archive_lock_save_failed, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (isLocked) {
                Toast.makeText(context, R.string.app_unlocked_auto_uninstall, Toast.LENGTH_SHORT)
                    .show()
            } else {
                Toast.makeText(context, R.string.app_locked_no_auto_uninstall, Toast.LENGTH_SHORT).show()
            }
            updateLockIcon(newLockState)
            callback.onLockStateChanged(item, newLockState)
            popupWindow.dismiss()
        }

        // 设置按钮
        popupBinding.btnSettings.setOnClickListener {
            val fragment = AppConfigFragment.Companion.newInstance(
                item.appInfo.packageName,
                item.appInfo.userId
            )
            fragment.show(fragmentManager, fragment.tag)
            popupWindow.dismiss()
        }

        // 先按已发布的安装状态启用，弹出后在后台重查一次再更新。
        // 信息按钮还要目标用户从本应用打得开；不可达时不打开别的用户。
        var isAppInstalled = false
        val detailsReachable = appDetailsUserReachable(context, item.appInfo.userId)
        fun applyInstallState(state: InstallState) {
            isAppInstalled = state == InstallState.INSTALLED
            popupBinding.btnInfo.isEnabled = isAppInstalled && detailsReachable
            popupBinding.btnShot.isEnabled = isAppInstalled
        }
        applyInstallState(item.runtime.installState)
        coroutineScope.launch {
            val state = withContext(Dispatchers.IO) { item.refreshRuntime().installState }
            if (popupWindow.isShowing) applyInstallState(state)
        }

        // 信息按钮
        popupBinding.btnInfo.setOnClickListener {
            if (isAppInstalled && detailsReachable) {
                AppDetailsLauncher.open(context, item.appInfo.packageName, item.appInfo.userId)
            }
            popupWindow.dismiss()
        }

        // 存档按钮
        popupBinding.btnShot.setOnClickListener {
            callback.onCreateSnapshot(item)
            popupWindow.dismiss()
        }

        popupBinding.btnInstances.setOnClickListener {
            InstanceSheet.show(fragmentManager, group.id, item.packageDir)
            popupWindow.dismiss()
        }

        // 删除按钮长按 - 显示删除确认对话框
        popupBinding.btnDelete.setOnLongClickListener {
            showDeleteConfirmationDialog(item, callback) {
                popupWindow.dismiss()
            }
            true
        }

        // 删除按钮点击 - 切换删除模式
        popupBinding.btnDelete.setOnClickListener {
            val newDeleteMode = archiveItemAdapter.toggleDeleteMode()

            // 更新删除按钮的外观
            if (newDeleteMode) {
                popupBinding.btnDelete.setImageResource(R.drawable.check)
            } else {
                popupBinding.btnDelete.setImageResource(R.drawable.delete_forever_outline)
            }
        }
    }

    /**
     * 设置存档列表
     */
    private fun setupArchiveList(
        popupBinding: LayoutPopupMenuBinding,
        item: ArchivedApp,
        callback: Callback,
        popupWindow: PopupWindow,
        onArchivesReloaded: () -> Unit,
    ): ArchiveItemAdapter {
        lateinit var archiveAdapter: ArchiveItemAdapter

        archiveAdapter = ArchiveItemAdapter(
            packageDir = item.packageDir,
            onItemClick = { archiveItem, needConfirm ->
                callback.onArchiveItemClick(item, archiveItem, needConfirm, archiveAdapter)
                popupWindow.dismiss()
            },
            onDeleteClick = { archiveItem ->
                callback.deleteArchive(item, archiveItem, archiveAdapter)
            },
            onRenameSuccess = { _, _ ->
                coroutineScope.launch {
                    ArchiveManager.reloadArchives(item, true)
                    archiveAdapter.submitList(ArchiveManager.getSortedArchives(item))
                }
            },
            onAdvancedRestoreClick = { archiveItem, selectedTypes ->
                callback.onAdvancedRestoreClick(item, archiveItem, selectedTypes)
                popupWindow.dismiss()
            }
        )

        popupBinding.archiveList.layoutManager = LinearLayoutManager(context)
        popupBinding.archiveList.adapter = archiveAdapter

        archiveAdapter.submitList(ArchiveManager.getSortedArchives(item))
        coroutineScope.launch {
            ArchiveManager.reloadArchives(item, true)
            archiveAdapter.submitList(ArchiveManager.getSortedArchives(item)) { onArchivesReloaded() }
        }
        return archiveAdapter
    }

    /**
     * 显示编辑名称提示
     */
    private fun showEditNameHint() {
        Toast.makeText(
            context,
            R.string.archive_rename_hint,
            Toast.LENGTH_LONG
        ).show()
    }

    /**
     * 显示删除确认对话框
     */
    private fun showDeleteConfirmationDialog(
        item: ArchivedApp,
        callback: Callback,
        onDismiss: () -> Unit
    ) {
        AlertDialog.Builder(context)
            .setTitle(R.string.archive_delete_all_title)
            .setMessage(R.string.archive_delete_all_message)
            .setPositiveButton(R.string.archive_clear_archives) { _, _ ->
                callback.onClearAllArchives(item, onDismiss)
            }
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.archive_delete_all) { _, _ ->
                callback.onDeleteApp(item, onDismiss)
            }
            .show()
    }

    /** 当前用户，或 [LauncherApps.getProfiles] 里能对上的同组资料。 */
    private fun appDetailsUserReachable(context: Context, userId: Int): Boolean {
        val profiles = try {
            context.getSystemService(LauncherApps::class.java)?.profiles.orEmpty()
        } catch (e: Exception) {
            emptyList()
        }
        val reachable = profiles.mapNotNull { userIdFromHandleText(it.toString()) }.toSet()
        return resolveAppDetailsRoute(userId, userIdFromUid(Process.myUid()), reachable) !=
            AppDetailsRoute.Unreachable
    }

    private companion object {
        const val MIN_LIST_HEIGHT_DP = 56
    }
}
