package tiiehenry.android.app.snapshot.main.timeline

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.SharedApks
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.archive.make.TaskSession
import tiiehenry.android.app.snapshot.archive.manage.ArchiveManager
import tiiehenry.android.app.snapshot.archive.manage.ArchiveMutation
import tiiehenry.android.app.snapshot.archive.manage.SharedApkReclaim
import tiiehenry.android.app.snapshot.archive.manage.succeeded
import tiiehenry.android.app.snapshot.archive.restore.ArchiveRestorer
import tiiehenry.android.app.snapshot.databinding.ItemErrorAppBinding
import tiiehenry.android.app.snapshot.databinding.ItemSuccessAppBinding
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.main.launch.batch.BatchProgressCenter
import tiiehenry.android.app.snapshot.main.launch.batch.BatchProgressState
import tiiehenry.android.app.snapshot.main.launch.batch.BatchResultRow
import tiiehenry.android.app.snapshot.main.launch.batch.launchGlobalBatch
import tiiehenry.android.app.snapshot.main.launch.batch.runGroupRestoreLoop
import tiiehenry.android.app.snapshot.main.launch.makearchive.progress.GroupItemsProgressDialog
import tiiehenry.android.app.snapshot.ui.loadAppIcon
class TimelineBatchOperator(
    private val context: Context,
    private val coroutineScope: CoroutineScope,
    private val snapshotViewModel: SnapshotViewModel,
) {

    data class BatchResult(
        val succeeded: MutableList<Pair<TimelineEntryKey, ArchivedApp>> = mutableListOf(),
        val failed: MutableList<Pair<TimelineEntryKey, Exception>> = mutableListOf(),
        var skippedLocked: Int = 0
    )

    /** [onStarted] 只在取得全局批处理锁后调用；被拒时用户的多选保持不变。 */
    fun batchRestore(
        entries: List<TimelineEntry>,
        groups: List<SnapGroup>,
        timeRange: TimeRange,
        strategy: RestoreStrategy,
        onStarted: () -> Unit = {},
    ) {
        val apps = TimelineRepository.restoreSelection(entries, groups, timeRange).apps
        if (!snapshotViewModel.tryBeginBatchOperation()) {
            Toast.makeText(context, snapshotViewModel.batchBusyMessageRes(), Toast.LENGTH_SHORT).show()
            return
        }
        onStarted()
        val appContext = context.applicationContext
        val progress = BatchProgressCenter.store
        val session = TaskSession()
        val id = progress.start(apps.size, session, forceCancel = true)
        val startTime = System.currentTimeMillis()

        launchGlobalBatch(
            BatchProgressCenter.scope,
            endBatch = snapshotViewModel::endBatchOperation,
            onFinished = {
                snapshotViewModel.loadGroups()
                progress.finish(id, System.currentTimeMillis() - startTime, session.isCancelled)
            },
        ) {
            runGroupRestoreLoop(
                taskCount = apps.size,
                session = session,
                resolve = { index -> apps[index].pick(strategy) },
                onItem = { index, candidate ->
                    progress.update(id) { progressAt(it, index, candidate.entry) }
                },
                onStale = { index ->
                    progress.addFailed(
                        id,
                        failedRow(
                            apps[index].entries.first(),
                            IllegalStateException(appContext.getString(R.string.timeline_entry_stale)),
                        ),
                    )
                },
                restore = { candidate, taskSession ->
                    ArchiveRestorer.restoreArchiveSuspend(
                        appContext,
                        candidate.app,
                        candidate.archive,
                        session = taskSession,
                    )
                },
                onSucceeded = { _, candidate ->
                    progress.addSucceeded(id, succeededRow(candidate.entry, candidate.app))
                },
                onFailed = { index, error ->
                    val entry = apps[index].pick(strategy)?.entry ?: apps[index].entries.first()
                    progress.addFailed(id, failedRow(entry, error))
                },
            )
        }
    }

    private fun progressAt(state: BatchProgressState, index: Int, entry: TimelineEntry) = state.copy(
        position = index + 1,
        label = entry.appLabel,
        packageName = entry.key.packageName,
        currentItem = entry.groupName,
    )

    private fun succeededRow(entry: TimelineEntry, app: ArchivedApp) =
        BatchResultRow(app, app.appInfo.label, entry.key.packageName, app.group.name)

    private fun failedRow(entry: TimelineEntry, error: Exception) =
        BatchResultRow(null, entry.appLabel, entry.key.packageName, entry.key.packageName, error)

    fun batchDelete(
        entries: List<TimelineEntry>,
        groups: List<SnapGroup>,
        timeRange: TimeRange,
        onStarted: () -> Unit = {}
    ) {
        var totalArchives = 0
        var lockedCount = 0
        val deletePlan = mutableListOf<Triple<TimelineEntry, ArchivedApp, List<ArchiveItem>>>()

        for (entry in entries) {
            val resolved = TimelineRepository.resolveEntry(entry.key, groups, timeRange) ?: continue
            val (archivedApp, archives) = resolved
            val locked = archives.count { it.metaInfo.isLocked }
            lockedCount += locked
            totalArchives += archives.size
            deletePlan.add(Triple(entry, archivedApp, archives))
        }

        val message = context.getString(
            R.string.timeline_delete_confirm,
            deletePlan.size,
            totalArchives,
            lockedCount
        )

        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.timeline_delete)
            .setMessage(message)
            .setPositiveButton(R.string.timeline_delete) { _, _ ->
                executeBatchDelete(deletePlan, onStarted)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun executeBatchDelete(
        deletePlan: List<Triple<TimelineEntry, ArchivedApp, List<ArchiveItem>>>,
        onStarted: () -> Unit,
    ) {
        if (!snapshotViewModel.tryBeginBatchOperation()) {
            Toast.makeText(context, snapshotViewModel.batchBusyMessageRes(), Toast.LENGTH_SHORT).show()
            return
        }
        onStarted()
        val loadingDialog = GroupItemsProgressDialog(context)
        loadingDialog.setTotalProgress(deletePlan.size)
        val result = BatchResult()
        val session = TaskSession()
        val startTime = System.currentTimeMillis()

        loadingDialog.setOnCancelListener {
            session.cancel()
            // Delete and export have no interruptible task yet; force cancel equals cancel.
            loadingDialog.setFinishButtonAsForceCancel { session.cancel() }
            loadingDialog.setLabel(context.getString(R.string.timeline_batch_cancelled))
        }
        bindResultListeners(loadingDialog, result)

        launchGlobalBatch(
            coroutineScope,
            endBatch = snapshotViewModel::endBatchOperation,
            onFinished = {
                snapshotViewModel.loadGroups()
                val skippedMsg = if (result.skippedLocked > 0) context.getString(R.string.timeline_batch_skipped_locked, result.skippedLocked) else ""
                Toast.makeText(
                    context,
                    context.getString(R.string.timeline_batch_delete_done, result.succeeded.size, result.failed.size, skippedMsg),
                    Toast.LENGTH_LONG
                ).show()
                updateDialogFinishState(
                    loadingDialog,
                    System.currentTimeMillis() - startTime,
                    result.succeeded.size,
                    result.failed.size,
                    session.isCancelled
                )
            },
        ) {
            var currentIndex = 0
            while (currentIndex < deletePlan.size && !session.isCancelled) {
                val (entry, archivedApp, archives) = deletePlan[currentIndex]
                withContext(Dispatchers.Main) {
                    loadingDialog.setProgress(currentIndex + 1)
                    loadingDialog.setLabel(entry.appLabel)
                    loadingDialog.setPackageName(entry.key.packageName)
                }

                val reclaim = SharedApkReclaim(archivedApp.packageDir)
                val outcome = deleteEntryArchives(
                    archives,
                    isCancelled = { session.isCancelled },
                    // Batch delete already holds the global package op; the lock is read from disk there.
                    delete = { ArchiveManager.deleteArchive(archivedApp, it, packageOpHeld = true, reclaim = reclaim) },
                    deleteFailed = { IllegalStateException(context.getString(R.string.group_delete_failed)) },
                )
                ArchiveManager.reclaimSharedApks(reclaim)
                result.skippedLocked += outcome.skippedLocked
                val failure = outcome.failure
                if (failure != null) {
                    result.failed.add(entry.key to failure)
                } else if (outcome.deletedAny) {
                    result.succeeded.add(entry.key to archivedApp)
                }

                currentIndex++
            }
        }
        loadingDialog.show()
    }

    private fun updateDialogFinishState(
        loadingDialog: GroupItemsProgressDialog,
        totalTime: Long,
        succeedCount: Int,
        errorCount: Int,
        isCancelled: Boolean
    ) {
        val timeSeconds = totalTime / 1000
        val timeStr = if (timeSeconds < 60) context.getString(R.string.timeline_batch_time_seconds, timeSeconds) else context.getString(R.string.timeline_batch_time_minutes, timeSeconds / 60, timeSeconds % 60)
        loadingDialog.setLabel(if (isCancelled) context.getString(R.string.timeline_batch_cancelled) else context.getString(R.string.timeline_batch_finished))
        loadingDialog.setCurrentItem(context.getString(R.string.timeline_batch_total_time, timeStr))
        loadingDialog.setItemMessage(context.getString(R.string.timeline_batch_success_count, succeedCount))
        loadingDialog.setItemStatus(context.getString(R.string.timeline_batch_fail_count, errorCount))
        loadingDialog.setPackageName("")
        loadingDialog.setFinishButtonAsClose { loadingDialog.dismiss() }
    }

    private fun showErroredAppsDialog(erroredList: List<Pair<TimelineEntryKey, Exception>>) {
        val items = erroredList.toList()
        val adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(position: Int) = items[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val itemBinding = if (convertView != null) {
                    ItemErrorAppBinding.bind(convertView)
                } else {
                    ItemErrorAppBinding.inflate(LayoutInflater.from(context), parent, false)
                }
                val (key, exception) = items[position]
                itemBinding.appLabel.text = key.packageName
                itemBinding.packageName.text = exception.message ?: exception.toString()
                itemBinding.errorIcon.setOnClickListener {
                    MaterialAlertDialogBuilder(context)
                        .setTitle(context.getString(R.string.timeline_batch_error_detail_title, key.packageName))
                        .setMessage(exception.toString())
                        .setPositiveButton(android.R.string.ok, null).show()
                }
                return itemBinding.root
            }
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.timeline_batch_error_title, items.size))
            .setAdapter(adapter) { _, _ -> }
            .setPositiveButton(android.R.string.ok, null).show()
    }

    fun batchExport(
        entries: List<TimelineEntry>,
        groups: List<SnapGroup>,
        timeRange: TimeRange,
        destinationPath: String,
        onStarted: () -> Unit = {},
    ) {
        if (entries.isEmpty()) return
        if (!snapshotViewModel.tryBeginBatchOperation()) {
            Toast.makeText(context, snapshotViewModel.batchBusyMessageRes(), Toast.LENGTH_SHORT).show()
            return
        }
        onStarted()
        val appContext = context.applicationContext
        val progress = BatchProgressCenter.store
        val session = TaskSession()
        // Export has no interruptible task yet; force cancel equals cancel.
        val id = progress.start(entries.size, session, forceCancel = false)
        val startTime = System.currentTimeMillis()

        launchGlobalBatch(
            BatchProgressCenter.scope,
            endBatch = snapshotViewModel::endBatchOperation,
            onFinished = {
                progress.state.value?.takeIf { it.id == id }?.let { state ->
                    Toast.makeText(
                        appContext,
                        appContext.getString(R.string.timeline_export_done, state.succeeded.size, state.failed.size),
                        Toast.LENGTH_LONG
                    ).show()
                }
                progress.finish(id, System.currentTimeMillis() - startTime, session.isCancelled)
            },
        ) {
            val fs = try {
                SnapshotApp.getInstance().fileSystem.also { it.mkdirs(destinationPath) }
            } catch (e: Exception) {
                entries.forEach { progress.addFailed(id, failedRow(it, e)) }
                return@launchGlobalBatch
            }
            var currentIndex = 0
            while (currentIndex < entries.size && !session.isCancelled) {
                val entry = entries[currentIndex]
                progress.update(id) { progressAt(it, currentIndex, entry) }

                try {
                    val resolved = TimelineRepository.resolveEntry(entry.key, groups, timeRange)
                    if (resolved == null) {
                        progress.addFailed(id, failedRow(entry, IllegalStateException(appContext.getString(R.string.timeline_entry_stale))))
                    } else {
                        val (archivedApp, matchingArchives) = resolved
                        val apkCopies = timelineExportApkCopies(
                            archivedApp.packageDir,
                            timelineExportPackageDir(destinationPath, entry.key),
                            matchingArchives.mapNotNull { it.metaInfo.packageInfo },
                            fs::listDirOrNull,
                        )
                        apkCopies.map { (_, target) -> target.substringBeforeLast('/') }.distinct().forEach { fs.mkdirs(it) }
                        val copies = apkCopies + matchingArchives.map { archive ->
                            archive.path to timelineExportTargetPath(
                                destinationPath,
                                entry.key,
                                archive.name,
                            )
                        }
                        val allCopied = copyExportArchives(
                            copies,
                            isCancelled = { session.isCancelled },
                            copyRecursively = fs::copyRecursively,
                        )
                        if (allCopied) progress.addSucceeded(id, succeededRow(entry, archivedApp))
                        else progress.addFailed(id, failedRow(entry, exportCopyFailure(appContext, session.isCancelled)))
                    }
                } catch (e: Exception) {
                    progress.addFailed(id, failedRow(entry, e))
                }

                currentIndex++
            }
        }
    }

    private fun exportCopyFailure(context: Context, cancelled: Boolean): Exception {
        val message = if (cancelled) {
            context.getString(R.string.timeline_batch_cancelled)
        } else {
            context.getString(R.string.timeline_export_copy_failed)
        }
        return IllegalStateException(message)
    }

    private fun bindResultListeners(loadingDialog: GroupItemsProgressDialog, result: BatchResult) {
        loadingDialog.setOnFailListener {
            if (result.failed.isNotEmpty()) showErroredAppsDialog(result.failed)
            else Toast.makeText(context, R.string.timeline_batch_no_errors, Toast.LENGTH_SHORT).show()
        }
        loadingDialog.setOnSuccessListener {
            if (result.succeeded.isNotEmpty()) showSuccessAppsDialog(result.succeeded)
            else Toast.makeText(context, R.string.timeline_batch_no_success, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showSuccessAppsDialog(successedList: List<Pair<TimelineEntryKey, ArchivedApp>>) {
        val items = successedList.toList()
        val adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(position: Int) = items[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val itemBinding = ItemSuccessAppBinding.inflate(LayoutInflater.from(context), parent, false)
                val (key, archivedApp) = items[position]
                itemBinding.appIcon.loadAppIcon(archivedApp.appInfo)
                itemBinding.appLabel.text = archivedApp.appInfo.label
                itemBinding.packageName.text = key.packageName
                itemBinding.successInfo.text = archivedApp.group.name
                return itemBinding.root
            }
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.timeline_batch_success_title, items.size))
            .setAdapter(adapter) { _, _ -> }
            .setPositiveButton(android.R.string.ok, null).show()
    }
}

internal fun timelineExportTargetPath(
    destinationPath: String,
    key: TimelineEntryKey,
    archiveName: String,
): String {
    return "$destinationPath/${key.groupId}/${key.userId}/${key.packageName}/$archiveName"
}

/** 导出里一个应用的包目录：快照在它下面，共享 APK 在它的 `apks/` 下，和分组里的包目录同构。 */
internal fun timelineExportPackageDir(destinationPath: String, key: TimelineEntryKey): String =
    timelineExportTargetPath(destinationPath, key, "").trimEnd('/')

/**
 * 导出的快照恢复时要读的共享 APK 文件，(源, 目标) 逐文件列出，目标在 [exportPackageDir] 的 `apks/` 下（AS-12.3）。
 * 每个清单取 `{size}-{摘要}` 的描述文件和载荷；版本目录里只有旧名 `{size}` 的描述文件时取旧名（AS-02.4 的退路）。
 * 版本目录读不到或没有对应文件时不列，导出照常，和源快照一样缺 APK。
 */
internal fun timelineExportApkCopies(
    packageDir: String,
    exportPackageDir: String,
    packages: List<MetaPackageInfo>,
    listDir: (String) -> List<String>?,
): List<Pair<String, String>> {
    val copies = LinkedHashSet<Pair<String, String>>()
    val listings = HashMap<Long, List<String>>()
    for (pkg in packages) {
        val sourceDir = SharedApks.dir(packageDir, pkg.versionCode)
        val names = listings.getOrPut(pkg.versionCode) {
            try { listDir(sourceDir) } catch (_: Exception) { null }.orEmpty()
        }
        val stem = SharedApks.stem(pkg)
        val legacyStem = pkg.size.toString()
        val chosen = when {
            SharedApks.descriptorName(pkg) in names -> stem
            !pkg.apkDigest.isNullOrBlank() && SharedApks.legacyDescriptorName(pkg) in names -> legacyStem
            else -> continue
        }
        val targetDir = SharedApks.dir(exportPackageDir, pkg.versionCode)
        names.filter { SharedApks.belongsTo(it, chosen) }.forEach { copies += "$sourceDir/$it" to "$targetDir/$it" }
    }
    return copies.toList()
}

/** 覆盖已有目标：同一目录再次导出，或重试上次中途失败、留下半成品的快照，都必须能成功。 */
internal fun copyExportArchives(
    copies: List<Pair<String, String>>,
    isCancelled: () -> Boolean,
    copyRecursively: (source: String, target: String, overwrite: Boolean) -> Boolean,
): Boolean {
    for ((source, target) in copies) {
        if (isCancelled()) return false
        if (!copyRecursively(source, target, true)) return false
    }
    return true
}

internal class EntryDeleteOutcome(
    val deletedAny: Boolean,
    val skippedLocked: Int,
    /** 该条目第一次删除失败的原因；一个应用无论几份存档删不掉，都只记一条失败。 */
    val failure: Exception?,
)

/** 是否锁定只看 [delete] 在包级锁内读到的磁盘清单（[ArchiveMutation.Locked]），不看内存里的副本。 */
internal suspend fun <A> deleteEntryArchives(
    archives: List<A>,
    isCancelled: () -> Boolean,
    delete: suspend (A) -> ArchiveMutation,
    deleteFailed: () -> Exception,
): EntryDeleteOutcome {
    var deletedAny = false
    var skippedLocked = 0
    var failure: Exception? = null
    for (archive in archives) {
        if (isCancelled()) break
        try {
            when (val result = delete(archive)) {
                ArchiveMutation.Locked -> skippedLocked++
                else -> if (result.succeeded) deletedAny = true else if (failure == null) failure = deleteFailed()
            }
        } catch (e: Exception) {
            if (failure == null) failure = e
        }
    }
    return EntryDeleteOutcome(deletedAny, skippedLocked, failure)
}
