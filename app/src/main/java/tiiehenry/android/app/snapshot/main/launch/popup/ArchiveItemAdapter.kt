package tiiehenry.android.app.snapshot.main.launch.popup

import android.content.Context
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.ManifestUpdate
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.manage.ArchiveManager
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.app.snapshot.databinding.ItemArchiveBinding
import tiiehenry.android.app.snapshot.group.busyMessageRes
import tiiehenry.android.app.snapshot.repository.AppDataRepository
import tiiehenry.android.app.snapshot.utils.ArchiveRenameHelper
import tiiehenry.android.snapshot.file.IFileSystem
import java.text.SimpleDateFormat
import java.io.File
import java.util.Date
import java.util.Locale

/**
 * 存档列表适配器
 * @param onItemClick 存档点击回调 (archiveItem, needConfirm)
 * @param onDeleteClick 删除按钮点击回调
 * @param onRenameSuccess 重命名成功回调 (oldName, newName)
 * @param onAdvancedRestoreClick 高级恢复点击回调 (archiveItem, selectedTypes)
 * @param packageDir 这些存档所属的应用目录；锁定和重命名在它的包级占用下执行
 */
class ArchiveItemAdapter(
    private val packageDir: String,
    private val onItemClick: (ArchiveItem, Boolean) -> Unit,
    private val onDeleteClick: (ArchiveItem) -> Unit,
    private val onRenameSuccess: ((String, String) -> Unit)? = null,
    private val onAdvancedRestoreClick: ((ArchiveItem, Set<String>) -> Unit)? = null
) : ListAdapter<ArchiveItem, ArchiveItemAdapter.ViewHolder>(ArchiveItemDiffCallback()) {

    private var deleteMode = false

    fun setDeleteMode(mode: Boolean) {
        deleteMode = mode
        notifyDataSetChanged()
    }

    fun toggleDeleteMode(): Boolean {
        deleteMode = !deleteMode
        notifyDataSetChanged()
        return deleteMode
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemArchiveBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(
        private val binding: ItemArchiveBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private val btnLock: ImageView = binding.btnLock

        fun bind(item: ArchiveItem) {
            binding.archiveName.text = item.name
            updateLockButtonUI(item)
            setupClickListeners(item)
            updateUIMode(item)
            setupLongClickListeners(item)
        }

        /**
         * 设置点击事件监听器
         */
        private fun setupClickListeners(item: ArchiveItem) {
            btnLock.setOnClickListener { toggleArchiveLock(item) }
            btnLock.setOnLongClickListener {
                showRenameDialog(item, it.context)
                true
            }
        }

        /**
         * 根据模式更新 UI
         */
        private fun updateUIMode(item: ArchiveItem) {
            if (deleteMode) {
                setupDeleteModeUI(item)
            } else {
                setupNormalModeUI(item)
            }
        }

        /**
         * 设置删除模式的 UI
         */
        private fun setupDeleteModeUI(item: ArchiveItem) {
            val context = binding.root.context
            binding.archiveIcon.setImageResource(R.drawable.delete_forever_outline)
            binding.archiveIcon.setColorFilter(ContextCompat.getColor(context, R.color.status_error))
            binding.archiveName.setTextColor(ContextCompat.getColor(context, R.color.status_error))
            btnLock.setColorFilter(ContextCompat.getColor(context, R.color.icon_secondary))
            btnLock.isEnabled = false

            binding.archiveIcon.setOnClickListener { onDeleteClick.invoke(item) }
            binding.archiveIcon.setOnLongClickListener(null)
            binding.root.setOnClickListener {
                showDeleteConfirmDialog(item, binding.root.context, item.name)
            }
        }

        /**
         * 设置正常模式的 UI
         */
        private fun setupNormalModeUI(item: ArchiveItem) {
            val context = binding.root.context
            val onSurface = MaterialColors.getColor(
                context,
                com.google.android.material.R.attr.colorOnSurface,
                0
            )
            binding.archiveIcon.setImageResource(R.drawable.archive_arrow_up_outline)
            binding.archiveIcon.setColorFilter(onSurface)
            binding.archiveName.setTextColor(onSurface)
            btnLock.isEnabled = true

            binding.archiveIcon.setOnClickListener { onItemClick.invoke(item, false) }
            binding.archiveIcon.setOnLongClickListener {
                showAdvancedRestoreDialog(item, it.context)
                true
            }
            binding.root.setOnClickListener { onItemClick.invoke(item, true) }
        }

        /**
         * 设置长按事件监听器
         */
        private fun setupLongClickListeners(item: ArchiveItem) {
            binding.root.setOnLongClickListener {
                showArchiveInfoDialog(item, it.context)
                true
            }
        }

        /**
         * 更新锁定按钮 UI
         */
        private fun updateLockButtonUI(item: ArchiveItem) {
            val context = binding.root.context
            if (item.metaInfo.isLocked) {
                btnLock.setImageResource(R.drawable.lock_outline)
                btnLock.setColorFilter(ContextCompat.getColor(context, R.color.status_warning))
            } else {
                btnLock.setImageResource(R.drawable.lock_outline)
                btnLock.setColorFilter(ContextCompat.getColor(context, R.color.icon_secondary))
            }
        }

        private fun showDeleteConfirmDialog(item: ArchiveItem, context: Context, itemName: String) {
            AlertDialog.Builder(context)
                .setTitle(R.string.archive_delete_confirm_title)
                .setMessage(context.getString(R.string.archive_delete_confirm_message, itemName))
                .setPositiveButton(R.string.delete) { _, _ -> onDeleteClick.invoke(item) }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        private fun showArchiveInfoDialog(item: ArchiveItem, context: Context) {
            val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val makeTimeStr = dateFormat.format(Date(item.metaInfo.makeTime))

            val dataSize = item.dataItems.size
            val totalSize = item.dataItems.sumOf { it.targetSize }
            val uncompressedSize = item.dataItems.sumOf { it.originSize }

            val message = buildString {
                appendLine(context.getString(R.string.archive_info_app_name, item.appInfo.label))
                appendLine(context.getString(R.string.archive_info_package, item.metaInfo.packageInfo.packageName))
                appendLine(
                    context.getString(
                        R.string.archive_info_version,
                        item.metaInfo.packageInfo.versionName,
                        item.metaInfo.packageInfo.versionCode
                    )
                )
                appendLine(context.getString(R.string.archive_info_user_id, item.metaInfo.userId))
                appendLine(context.getString(R.string.archive_info_backup_time, makeTimeStr))
                appendLine(context.getString(R.string.archive_info_data_count, dataSize))
                appendLine(context.getString(R.string.archive_info_compressed_size, formatFileSize(totalSize)))
                appendLine(context.getString(R.string.archive_info_original_size, formatFileSize(uncompressedSize)))
                appendLine(
                    context.getString(
                        R.string.archive_info_compression_ratio,
                        calculateCompressionRatio(totalSize, uncompressedSize)
                    )
                )
                appendLine()

                if (item.dataItems.isNotEmpty()) {
                    appendLine(context.getString(R.string.archive_info_data_items_detail))
                    item.dataItems.forEachIndexed { index, dataItem ->
                        val sizeStr = formatFileSize(dataItem.targetSize)
                        if (dataItem.algorithm.isNotBlank()) {
                            append(
                                context.getString(
                                    R.string.archive_info_data_item_with_algo,
                                    index + 1,
                                    dataItem.name,
                                    sizeStr,
                                    dataItem.algorithm
                                )
                            )
                            append('\n')
                        } else {
                            appendLine(
                                context.getString(
                                    R.string.archive_info_data_item_line,
                                    index + 1,
                                    dataItem.name,
                                    sizeStr
                                )
                            )
                        }
                    }
                }

                if (item.extraItems.isNotEmpty()) {
                    appendLine()
                    appendLine(context.getString(R.string.archive_info_extra_items_detail))
                    item.extraItems.toList().forEachIndexed { index, (key, value) ->
                        val sizeStr = formatFileSize(key.targetSize)
                        if (key.algorithm.isNotBlank()) {
                            append(
                                context.getString(
                                    R.string.archive_info_data_item_with_algo,
                                    index + 1,
                                    key.name,
                                    sizeStr,
                                    key.algorithm
                                )
                            )
                            append('\n')
                        } else {
                            appendLine(
                                context.getString(
                                    R.string.archive_info_data_item_line,
                                    index + 1,
                                    key.name,
                                    sizeStr
                                )
                            )
                        }
                        appendLine(value)
                    }
                }
            }

            MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.archive_info_title, item.name))
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.more) { _, _ ->
                    showMorePopupMenu(binding.root, item)
                }
                .show()
        }

        /**
         * 显示更多操作弹出菜单
         */
        private fun showMorePopupMenu(anchor: View, item: ArchiveItem) {
            val popupMenu = PopupMenu(anchor.context, anchor).apply {
                menu.add(0, 1, 0, anchor.context.getString(R.string.archive_rename))
                menu.add(0, 2, 1, anchor.context.getString(R.string.archive_advanced_restore))
                setOnMenuItemClickListener { menuItem: MenuItem ->
                    when (menuItem.itemId) {
                        1 -> {
                            showRenameDialog(item, anchor.context)
                            true
                        }
                        2 -> {
                            showAdvancedRestoreDialog(item, anchor.context)
                            true
                        }
                        else -> false
                    }
                }
                show()
            }
        }

        private fun formatFileSize(bytes: Long): String {
            return when {
                bytes >= 1024 * 1024 * 1024 -> String.format(
                    "%.2f GB",
                    bytes / (1024.0 * 1024.0 * 1024.0)
                )

                bytes >= 1024 * 1024 -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
                bytes >= 1024 -> String.format("%.2f KB", bytes / 1024.0)
                else -> "$bytes B"
            }
        }

        private fun calculateCompressionRatio(compressedSize: Long, originalSize: Long): String {
            return if (originalSize > 0) {
                val ratio = (1 - compressedSize.toDouble() / originalSize) * 100
                String.format("%.1f%%", ratio)
            } else {
                "0%"
            }
        }

        /**
         * 显示重命名对话框
         */
        private fun showRenameDialog(item: ArchiveItem, context: Context) {
            val input = EditText(context).apply {
                setText(item.name)
                setSelection(item.name.length)
            }

            AlertDialog.Builder(context)
                .setTitle(R.string.archive_rename_title)
                .setView(input)
                .setPositiveButton(R.string.confirm) { _, _ ->
                    val newName = input.text.toString().trim()
                    when {
                        newName.isNotEmpty() && newName != item.name -> {
                            executeRename(item, context, newName)
                        }
                        newName == item.name -> {
                            Toast.makeText(context, R.string.archive_rename_same_name, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        /**
         * 执行重命名操作
         */
        private fun executeRename(item: ArchiveItem, context: Context, newName: String) {
            (binding.root.context as? LifecycleOwner)?.lifecycleScope?.launch {
                val guard = AppDataRepository.getInstance().packageOpGuard
                val success = withContext(Dispatchers.IO) {
                    try {
                        guard.withPackageOp(packageDir, busy = null) {
                            ArchiveRenameHelper.renameArchive(
                                SnapshotApp.getInstance().fileSystem,
                                item.path,
                                item.name,
                                newName,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        false
                    }
                }

                withContext(Dispatchers.Main) {
                    if (success == null) {
                        Toast.makeText(context, guard.busyMessageRes(), Toast.LENGTH_SHORT).show()
                    } else if (success) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.archive_renamed, item.name, newName),
                            Toast.LENGTH_SHORT
                        ).show()
                        onRenameSuccess?.invoke(item.name, newName)
                    } else {
                        Toast.makeText(context, R.string.archive_rename_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        /**
         * 切换存档锁定状态
         */
        private fun toggleArchiveLock(item: ArchiveItem) {
            val newLockState = !item.metaInfo.isLocked
            val context = binding.root.context

            (binding.root.context as? LifecycleOwner)?.lifecycleScope?.launch {
                val guard = AppDataRepository.getInstance().packageOpGuard
                val result = ArchiveManager.setArchiveLocked(packageDir, item, newLockState)

                withContext(Dispatchers.Main) {
                    when (result) {
                        null -> Toast.makeText(context, guard.busyMessageRes(), Toast.LENGTH_SHORT).show()
                        is ManifestUpdate.Updated -> {
                            item.metaInfo.setLocked(result.meta.isLocked)
                            updateLockButtonUI(item)
                            val message = if (newLockState) {
                                context.getString(R.string.archive_locked_no_auto_cleanup)
                            } else {
                                context.getString(R.string.archive_unlocked)
                            }
                            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        }
                        is ManifestUpdate.NewerFormat -> Toast.makeText(
                            context, R.string.archive_manifest_newer_format, Toast.LENGTH_LONG
                        ).show()
                        ManifestUpdate.Failed -> Toast.makeText(
                            context, R.string.archive_lock_save_failed, Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        }

        /**
         * 显示高级恢复对话框，让用户选择要恢复的数据类型
         */
        private fun showAdvancedRestoreDialog(item: ArchiveItem, context: Context) {
            if (onAdvancedRestoreClick == null) {
                Toast.makeText(context, R.string.archive_advanced_restore_not_configured, Toast.LENGTH_SHORT).show()
                return
            }

            val owner = binding.root.findViewTreeLifecycleOwner() ?: return
            owner.lifecycleScope.launch {
                val allRestoreOptions = withContext(Dispatchers.IO) {
                    try {
                        buildRestoreOptions(item, SnapshotApp.getInstance().fileSystem)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        buildRestoreOptions(item, null)
                    }
                }
                if (!binding.root.isAttachedToWindow ||
                    !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                ) return@launch
                showAdvancedRestoreOptions(item, context, allRestoreOptions)
            }
        }

        private fun showAdvancedRestoreOptions(
            item: ArchiveItem,
            context: Context,
            allRestoreOptions: List<Pair<MetaDataItem, String?>>,
        ) {

            if (allRestoreOptions.isEmpty()) {
                Toast.makeText(context, R.string.archive_no_restorable_data, Toast.LENGTH_SHORT).show()
                return
            }

            val options = buildRestoreOptionNames(context, allRestoreOptions)
            val checkedItems = BooleanArray(options.size) { true }

            AlertDialog.Builder(context)
                .setTitle(R.string.archive_select_data_to_restore)
                .setMultiChoiceItems(options, checkedItems) { _, which, isChecked ->
                    checkedItems[which] = isChecked
                }
                .setPositiveButton(R.string.timeline_restore_strategy_confirm) { _, _ ->
                    val selectedTypes = collectSelectedTypes(allRestoreOptions, checkedItems)
                    if (selectedTypes.isEmpty()) {
                        Toast.makeText(context, R.string.archive_select_at_least_one, Toast.LENGTH_SHORT).show()
                    } else {
                        onAdvancedRestoreClick?.invoke(item, selectedTypes)
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }

        /**
         * 构建恢复选项列表
         */
        private fun buildRestoreOptions(
            item: ArchiveItem,
            fileSystem: IFileSystem?,
        ): MutableList<Pair<MetaDataItem, String?>> {
            val allRestoreOptions = mutableListOf<Pair<MetaDataItem, String?>>()

            val sharedApk = if (fileSystem == null) {
                null
            } else {
                File(item.path).parent?.let { dir ->
                    MetaInfoHelper.readSharedApkDataItem(fileSystem, item.metaInfo, dir)
                }
            }
            val apkItem = sharedApk ?: item.dataItems.firstOrNull {
                it.name == CompressItems.COMPRESS_ITEM_APK
            }
            apkItem?.let { allRestoreOptions.add(Pair(it, null)) }

            item.dataItems.filter { it.name != CompressItems.COMPRESS_ITEM_APK }.forEach { dataItem ->
                allRestoreOptions.add(Pair(dataItem, null))
            }

            item.extraItems.forEach { (dataItem, path) ->
                allRestoreOptions.add(Pair(dataItem, path))
            }

            return allRestoreOptions
        }

        /**
         * 构建恢复选项名称数组
         */
        private fun buildRestoreOptionNames(
            context: Context,
            allRestoreOptions: List<Pair<MetaDataItem, String?>>
        ): Array<String> {
            val dataTypeNames = mapOf(
                "apk" to context.getString(R.string.archive_data_type_apk),
                "data" to context.getString(R.string.archive_data_type_data),
                "user" to context.getString(R.string.archive_data_type_user),
                "user_de" to context.getString(R.string.archive_data_type_user_de),
                "obb" to context.getString(R.string.archive_data_type_obb),
                "media" to context.getString(R.string.archive_data_type_media)
            )

            return allRestoreOptions.map { (dataItem, extraPath) ->
                var displayName = dataTypeNames[dataItem.name] ?: dataItem.name
                val sizeStr = formatFileSize(dataItem.targetSize)

                if (extraPath != null) {
                    val shortPath = extraPath.substringAfterLast("/").take(20)
                    "$displayName [$shortPath] ($sizeStr)"
                } else {
                    "$displayName ($sizeStr)"
                }
            }.toTypedArray()
        }

        /**
         * 收集选中的数据类型
         */
        private fun collectSelectedTypes(
            allRestoreOptions: List<Pair<MetaDataItem, String?>>,
            checkedItems: BooleanArray
        ): MutableSet<String> {
            val selectedTypes = mutableSetOf<String>()
            checkedItems.forEachIndexed { index, isChecked ->
                if (isChecked) {
                    selectedTypes.add(allRestoreOptions[index].first.name)
                }
            }
            return selectedTypes
        }
    }

    private class ArchiveItemDiffCallback : DiffUtil.ItemCallback<ArchiveItem>() {
        override fun areItemsTheSame(oldItem: ArchiveItem, newItem: ArchiveItem): Boolean {
            return oldItem.name == newItem.name
        }

        override fun areContentsTheSame(oldItem: ArchiveItem, newItem: ArchiveItem): Boolean {
            return oldItem == newItem
        }
    }
}
