package tiiehenry.android.app.snapshot.main.launch

import android.content.Context
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.resolveSnapshotConfig
import tiiehenry.android.app.snapshot.config.AppConfigManager
import tiiehenry.android.app.snapshot.config.ConfigReadFailedException
import tiiehenry.android.app.snapshot.config.ConfigReadGate
import tiiehenry.android.app.snapshot.config.ConfigReadState
import tiiehenry.android.app.snapshot.main.launch.exception.ArchiveFailedException
import tiiehenry.android.app.snapshot.repository.AppDataRepository
import tiiehenry.android.app.snapshot.databinding.ItemErrorAppBinding
import tiiehenry.android.app.snapshot.databinding.ItemSuccessAppBinding
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.group.BusyReason
import tiiehenry.android.app.snapshot.group.appOpKey
import tiiehenry.android.app.snapshot.archive.make.SnapshotWarning
import tiiehenry.android.app.snapshot.archive.make.snapshotWarningsText
import tiiehenry.android.app.snapshot.main.launch.batch.BatchArchiveOutcome
import tiiehenry.android.app.snapshot.main.launch.batch.ItemPackageOp
import tiiehenry.android.app.snapshot.main.launch.batch.archiveSequentially
import tiiehenry.android.app.snapshot.main.launch.batch.batchArchiveOutcome
import tiiehenry.android.app.snapshot.ui.loadAppIcon
import tiiehenry.android.app.snapshot.archive.make.TaskSession
import tiiehenry.android.app.snapshot.main.launch.makearchive.SnapshotCreator
import tiiehenry.android.app.snapshot.main.launch.makearchive.SuccessSnapshotInfo
import tiiehenry.android.app.snapshot.main.launch.makearchive.progress.GroupItemsProgressDialog
import tiiehenry.android.app.snapshot.utils.AppStatusHelper
import tiiehenry.android.app.snapshot.utils.InstallState
import tiiehenry.android.snapshot.file.IFileSystem

class GroupBatchArchiver(
    private val context: Context,
    private val coroutineScope: CoroutineScope,
    private val snapshotViewModel: SnapshotViewModel,
    private val onRefresh: (SnapGroup) -> Unit
) {

    fun archiveAllApps(group: SnapGroup) {
        coroutineScope.launch {
            val members = group.apps
            val installedApps = try {
                withContext(Dispatchers.IO) { appsReadyToArchive(group, members) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ConfigReadFailedException) {
                withContext(Dispatchers.Main) {
                    if (!launchUiContextUsable(context)) return@withContext
                    Toast.makeText(
                        context,
                        context.getString(R.string.snapshot_config_unreadable, e.message.orEmpty()),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                return@launch
            }
            if (!launchUiContextUsable(context)) return@launch
            if (installedApps.isEmpty()) {
                Toast.makeText(context, R.string.group_batch_no_installed_apps, Toast.LENGTH_SHORT).show()
                return@launch
            }
            confirmArchive(group, members, installedApps)
        }
    }

    /** 确认框之前重读配置；任一份读失败就拒绝，不挂起、不卸载。 */
    private fun appsReadyToArchive(group: SnapGroup, members: List<ArchivedApp>): List<ArchivedApp> {
        group.config.reloadIfChanged()
        AppStatusHelper.refreshRuntimes(members)
        val installed = members.filter { it.runtime.installState == InstallState.INSTALLED }
        val configs = installed.map { app ->
            AppConfigManager.getInstance()
                .getConfig(app.appInfo.packageName, app.appInfo.userId)
                .also { it.reloadIfChanged() }
        }
        val sources = Array<ConfigReadState>(configs.size + 1) { index ->
            if (index == 0) group.config else configs[index - 1]
        }
        ConfigReadGate.rejectIfUnreadable(*sources)
        return installed.filterIndexed { index, _ ->
            resolveSnapshotConfig(group.config, configs[index]).action.isAutoSnapshot
        }
    }

    private fun confirmArchive(group: SnapGroup, members: List<ArchivedApp>, installedApps: List<ArchivedApp>) {
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.group_batch_menu_archive)
            .setMessage(
                context.getString(
                    R.string.group_batch_archive_confirm,
                    group.name,
                    installedApps.size,
                    members.size
                )
            )
            .setPositiveButton(R.string.confirm) { _, _ ->
                if (!snapshotViewModel.tryBeginBatchOperation()) {
                    Toast.makeText(context, snapshotViewModel.batchBusyMessageRes(), Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val loadingDialog = GroupItemsProgressDialog(context)
                loadingDialog.setTotalProgress(installedApps.size)
                val erroredList = mutableMapOf<ArchivedApp, Exception>()
                val succeedList = mutableListOf<SuccessSnapshotInfo>()
                val session = TaskSession()
                val startTime = System.currentTimeMillis()
                loadingDialog.setOnCancelListener {
                    session.cancel()
                    loadingDialog.setFinishButtonAsForceCancel { session.cancel(force = true) }
                    loadingDialog.setLabel(context.getString(R.string.group_batch_archive_stopping))
                }
                loadingDialog.setOnFailListener {
                    if (erroredList.isNotEmpty()) showErroredAppsDialog(erroredList)
                    else Toast.makeText(context, R.string.timeline_batch_no_errors, Toast.LENGTH_SHORT).show()
                }
                loadingDialog.setOnSuccessListener {
                    if (succeedList.isNotEmpty()) showSuccessAppsDialog(succeedList)
                    else Toast.makeText(context, R.string.timeline_batch_no_success, Toast.LENGTH_SHORT).show()
                }
                loadingDialog.setOnSuccessLongClickListener {
                    if (succeedList.isNotEmpty()) showSuccessStatistics(succeedList)
                    else Toast.makeText(context, R.string.timeline_batch_no_success, Toast.LENGTH_SHORT).show()
                }
                createSnapshotsSequentially(
                    loadingDialog, installedApps, group, erroredList, succeedList,
                    session, startTime
                )
                loadingDialog.show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun createSnapshotsSequentially(
        loadingDialog: GroupItemsProgressDialog,
        apps: List<ArchivedApp>,
        group: SnapGroup,
        erroredList: MutableMap<ArchivedApp, Exception>,
        succeedList: MutableList<SuccessSnapshotInfo>,
        session: TaskSession,
        totalStartTime: Long
    ) {
        archiveSequentially(
            items = apps,
            guard = AppDataRepository.getInstance().packageOpGuard,
            packageOp = { ItemPackageOp(it.packageDir, appOpKey(it.appInfo.userId, it.appInfo.packageName)) },
            isCancelled = { session.isCancelled || !coroutineScope.isActive },
            onItem = { index, item ->
                loadingDialog.setProgress(index + 1)
                loadingDialog.setLabel(item.appInfo.label)
                loadingDialog.setPackageName(item.appInfo.packageName)
            },
            onBusy = { item ->
                erroredList[item] = ArchiveFailedException(context.getString(BusyReason.PACKAGE.messageRes))
            },
            startSnapshot = { item, release ->
                val startTime = System.currentTimeMillis()
                SnapshotCreator(context, coroutineScope).createSnapshot(
                    loadingDialog, item, group, session,
                    object : SnapshotCreator.Callback {
                        override fun onSuccess(warnings: List<SnapshotWarning>) {
                            val timeMillis = System.currentTimeMillis() - startTime
                            val archiveSize = calculateArchiveSize(item)
                            synchronized(succeedList) {
                                succeedList.add(SuccessSnapshotInfo(item, timeMillis, archiveSize, warnings))
                            }
                        }

                        override fun onError(e: Exception) {
                            erroredList[item] = e
                        }

                        // SnapshotCreator delivers this even when coroutineScope is cancelled; it is the only release point.
                        override fun onFinish() = release()
                    },
                    callerHoldsPackageOp = true
                )
            },
            endBatch = snapshotViewModel::endBatchOperation,
            onFinished = { stoppedEarly ->
                val outcome = batchArchiveOutcome(
                    total = apps.size,
                    succeeded = synchronized(succeedList) { succeedList.size },
                    failed = erroredList.size,
                    stoppedEarly = stoppedEarly,
                    cancelRequested = session.isCancelled,
                )
                finishBatch(loadingDialog, group, succeedList, totalStartTime, outcome)
            },
        )
    }

    private fun finishBatch(
        loadingDialog: GroupItemsProgressDialog,
        group: SnapGroup,
        succeedList: List<SuccessSnapshotInfo>,
        totalStartTime: Long,
        outcome: BatchArchiveOutcome,
    ) {
        onRefresh(group)
        snapshotViewModel.loadGroups()
        updateDialogFinishState(
            loadingDialog, System.currentTimeMillis() - totalStartTime,
            outcome.succeeded, outcome.failed, outcome.cancelled,
        )
        val stoppedSummary = if (outcome.cancelled) {
            context.getString(R.string.group_batch_archive_stopped_summary, outcome.finished, outcome.unfinished)
        } else {
            null
        }
        val warned = succeedList.count { it.warnings.isNotEmpty() }
        val warningSummary = if (warned > 0) {
            context.getString(R.string.group_batch_archive_warning_summary, warned)
        } else {
            null
        }
        loadingDialog.setPackageName(listOfNotNull(stoppedSummary, warningSummary).joinToString("\n"))
        Toast.makeText(
            context,
            stoppedSummary ?: context.getString(R.string.group_batch_archive_complete),
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun calculateArchiveSize(item: ArchivedApp): Long {
        return try {
            item.latestArchive?.let { archive ->
                archive.dataItems.sumOf { it.targetSize } + archive.extraItems.keys.sumOf { it.targetSize }
            } ?: 0L
        } catch (e: Exception) { 0L }
    }

    private fun showErroredAppsDialog(erroredList: Map<ArchivedApp, Exception>) {
        val items = erroredList.entries.toList()
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(position: Int) = items[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val itemBinding = if (convertView != null) {
                    ItemErrorAppBinding.bind(convertView)
                } else {
                    ItemErrorAppBinding.inflate(LayoutInflater.from(context), parent, false)
                }
                val (snapedApp, exception) = items[position]
                loadAppIcon(itemBinding.appIcon, snapedApp)
                itemBinding.appLabel.text = snapedApp.appInfo.label
                itemBinding.packageName.text = snapedApp.appInfo.packageName
                itemBinding.errorIcon.setOnClickListener {
                    MaterialAlertDialogBuilder(context)
                        .setTitle(context.getString(R.string.snapshot_error_detail_title, snapedApp.appInfo.label))
                        .setMessage(exception.toString())
                        .setPositiveButton(R.string.confirm, null).show()
                }
                return itemBinding.root
            }
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.snapshot_create_failed_title, items.size))
            .setAdapter(adapter) { _, _ -> }
            .setPositiveButton(R.string.confirm, null).show()
    }

    private fun updateDialogFinishState(
        loadingDialog: GroupItemsProgressDialog, totalTime: Long,
        succeedCount: Int, errorCount: Int, isCancelled: Boolean
    ) {
        val timeStr = formatDuration(totalTime)
        loadingDialog.setLabel(
            context.getString(if (isCancelled) R.string.timeline_batch_cancelled else R.string.timeline_batch_finished)
        )
        loadingDialog.setCurrentItem(context.getString(R.string.timeline_batch_total_time, timeStr))
        loadingDialog.setItemMessage(context.getString(R.string.timeline_batch_success_count, succeedCount))
        loadingDialog.setItemStatus(context.getString(R.string.timeline_batch_fail_count, errorCount))
        loadingDialog.setPackageName("")
        loadingDialog.setFinishButtonAsClose { loadingDialog.dismiss() }
    }

    private fun showSuccessAppsDialog(successedList: List<SuccessSnapshotInfo>) {
        val items = successedList.toList()
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(position: Int) = items[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val itemBinding = ItemSuccessAppBinding.inflate(LayoutInflater.from(context), parent, false)
                val info = items[position]
                loadAppIcon(itemBinding.appIcon, info.archivedApp)
                itemBinding.appLabel.text = info.archivedApp.appInfo.label
                itemBinding.packageName.text = info.archivedApp.appInfo.packageName
                val timeStr = formatDuration(info.timeMillis)
                itemBinding.successInfo.text = context.getString(
                    R.string.snapshot_success_item_info,
                    timeStr,
                    Formatter.formatFileSize(context, info.archiveSize)
                )
                itemBinding.warningInfo.text = snapshotWarningsText(context, info.warnings)
                itemBinding.warningInfo.visibility = if (info.warnings.isEmpty()) View.GONE else View.VISIBLE
                return itemBinding.root
            }
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.snapshot_create_success_title, items.size))
            .setAdapter(adapter) { _, _ -> }
            .setPositiveButton(R.string.confirm, null).show()
    }

    private fun showSuccessStatistics(successedList: List<SuccessSnapshotInfo>) {
        val totalCount = successedList.size
        val totalTimeMillis = successedList.sumOf { it.timeMillis }
        val totalSize = successedList.sumOf { it.archiveSize }
        val avgTimeMillis = if (totalCount > 0) totalTimeMillis / totalCount else 0L
        val avgSize = if (totalCount > 0) totalSize / totalCount else 0L
        fun formatTime(ms: Long): String = formatDuration(ms)
        val message = buildString {
            appendLine(context.getString(R.string.snapshot_success_stats_count, totalCount))
            appendLine(context.getString(R.string.snapshot_success_stats_total_time, formatTime(totalTimeMillis)))
            appendLine(context.getString(R.string.snapshot_success_stats_avg_time, formatTime(avgTimeMillis)))
            appendLine(context.getString(R.string.snapshot_success_stats_total_size, Formatter.formatFileSize(context, totalSize)))
            appendLine(context.getString(R.string.snapshot_success_stats_avg_size, Formatter.formatFileSize(context, avgSize)))
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.snapshot_success_stats_title)
            .setMessage(message)
            .setPositiveButton(R.string.confirm, null).show()
    }

    fun showGroupStatistics(group: SnapGroup) {
        coroutineScope.launch {
            val apps = group.apps
            val outcome = withContext(Dispatchers.IO) {
                try {
                    val fs = SnapshotApp.getInstance().fileSystem
                    AppStatusHelper.refreshRuntimes(apps)
                    val installed = apps.count { it.runtime.installState == InstallState.INSTALLED }
                    Result.success(installed to groupStoredSize(fs, apps))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            outcome.fold(
                onSuccess = { (installed, totalSize) ->
                    withContext(Dispatchers.Main) {
                        if (!launchUiContextUsable(context)) return@withContext
                        showGroupStatistics(group, apps, installed, totalSize)
                    }
                },
                onFailure = { error ->
                    withContext(Dispatchers.Main) {
                        if (!launchUiContextUsable(context)) return@withContext
                        Toast.makeText(
                            context,
                            context.getString(
                                R.string.provider_check_service_connect_failed,
                                error.message ?: error.javaClass.simpleName,
                            ),
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
            )
        }
    }

    /** 共享 APK 的描述文件经 Root 服务读取，只在 IO 线程调用。 */
    private fun groupStoredSize(fs: IFileSystem, apps: List<ArchivedApp>): Long {
        return apps.sumOf { app ->
            MetaInfoHelper.storedSize(app.archives.values.toList()) {
                MetaInfoHelper.readSharedApkDataItem(fs, it.metaInfo, app.packageDir)
            }
        }
    }

    private fun showGroupStatistics(group: SnapGroup, apps: List<ArchivedApp>, installedApps: Int, totalSize: Long) {
        val totalApps = apps.size
        val archivedApps = apps.count { it.archives.isNotEmpty() }
        val totalArchives = apps.sumOf { it.archives.size }
        val avgArchives = if (archivedApps > 0) totalArchives.toDouble() / archivedApps else 0.0
        val message = buildString {
            appendLine(context.getString(R.string.group_stats_total_apps, totalApps))
            appendLine(context.getString(R.string.group_stats_installed_apps, installedApps))
            appendLine(context.getString(R.string.group_stats_archived_apps, archivedApps))
            appendLine(context.getString(R.string.group_stats_total_archives, totalArchives))
            appendLine(context.getString(R.string.group_stats_avg_archives, String.format("%.1f", avgArchives)))
            appendLine(context.getString(R.string.group_stats_total_size, Formatter.formatFileSize(context, totalSize)))
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.group_stats_title, group.name))
            .setMessage(message)
            .setPositiveButton(R.string.confirm, null).show()
    }

    private fun loadAppIcon(view: android.widget.ImageView, app: ArchivedApp) {
        view.loadAppIcon(app.appInfo)
    }

    private fun formatDuration(ms: Long): String {
        val timeMillis = ms
        val timeSeconds = timeMillis / 1000
        return when {
            timeSeconds < 1 -> context.getString(R.string.time_format_millis, timeMillis)
            timeSeconds < 60 -> context.getString(R.string.timeline_batch_time_seconds, timeSeconds)
            else -> context.getString(
                R.string.timeline_batch_time_minutes,
                timeSeconds / 60,
                timeSeconds % 60
            )
        }
    }
}
