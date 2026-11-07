package tiiehenry.android.app.snapshot.main.timeline

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.bumptech.glide.Glide
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.make.TaskSession
import tiiehenry.android.app.snapshot.archive.manage.ArchiveManager
import tiiehenry.android.app.snapshot.archive.manage.SharedApkReclaim
import tiiehenry.android.app.snapshot.archive.manage.succeeded
import tiiehenry.android.app.snapshot.archive.restore.ArchiveRestorer
import tiiehenry.android.app.snapshot.databinding.ItemErrorAppBinding
import tiiehenry.android.app.snapshot.databinding.ItemSuccessAppBinding
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.main.launch.batch.launchGlobalBatch
import tiiehenry.android.app.snapshot.main.launch.batch.runGroupRestoreLoop
import tiiehenry.android.app.snapshot.main.launch.makearchive.progress.GroupItemsProgressDialog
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
        if (!snapshotViewModel.tryBeginBatchOperation()) {
            Toast.makeText(context, snapshotViewModel.batchBusyMessageRes(), Toast.LENGTH_SHORT).show()
            return
        }
        onStarted()
        val loadingDialog = GroupItemsProgressDialog(context)
        loadingDialog.setTotalProgress(entries.size)
        val result = BatchResult()
        val session = TaskSession()
        val startTime = System.currentTimeMillis()

        loadingDialog.setOnCancelListener {
            session.cancel()
            loadingDialog.setFinishButtonAsForceCancel { session.cancel(force = true) }
            loadingDialog.setLabel(context.getString(R.string.timeline_batch_cancelled))
        }
        bindResultListeners(loadingDialog, result)

        launchGlobalBatch(
            coroutineScope,
            endBatch = snapshotViewModel::endBatchOperation,
            onFinished = {
                snapshotViewModel.loadGroups()
                updateDialogFinishState(
                    loadingDialog,
                    System.currentTimeMillis() - startTime,
                    result.succeeded.size,
                    result.failed.size,
                    session.isCancelled
                )
            },
        ) {
            runGroupRestoreLoop(
                taskCount = entries.size,
                session = session,
                resolve = { index ->
                    TimelineRepository.resolveEntry(entries[index].key, groups, timeRange)
                        ?.let { (archivedApp, matchingArchives) ->
                            archivedApp to TimelineRepository.resolveArchive(matchingArchives, strategy)
                        }
                },
                onItem = { index, _ ->
                    val entry = entries[index]
                    withContext(Dispatchers.Main) {
                        loadingDialog.setProgress(index + 1)
                        loadingDialog.setLabel(entry.appLabel)
                        loadingDialog.setPackageName(entry.key.packageName)
                        loadingDialog.setCurrentItem(entry.groupName)
                    }
                },
                onStale = { index ->
                    result.failed.add(entries[index].key to IllegalStateException(context.getString(R.string.timeline_entry_stale)))
                },
                restore = { (archivedApp, archive), taskSession ->
                    ArchiveRestorer.restoreArchiveSuspend(context, archivedApp, archive, session = taskSession)
                },
                onSucceeded = { index, (archivedApp, _) -> result.succeeded.add(entries[index].key to archivedApp) },
                onFailed = { index, error -> result.failed.add(entries[index].key to error) },
            )
        }
        loadingDialog.show()
    }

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
                    isLocked = { it.metaInfo.isLocked },
                    // Batch delete already holds the global package op.
                    delete = {
                        ArchiveManager.deleteArchive(archivedApp, it, packageOpHeld = true, reclaim = reclaim).succeeded
                    },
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
        if (!snapshotViewModel.tryBeginBatchOperation()) {
            Toast.makeText(context, snapshotViewModel.batchBusyMessageRes(), Toast.LENGTH_SHORT).show()
            return
        }
        onStarted()
        val loadingDialog = GroupItemsProgressDialog(context)
        loadingDialog.setTotalProgress(entries.size)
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
                Toast.makeText(
                    context,
                    context.getString(R.string.timeline_export_done, result.succeeded.size, result.failed.size),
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
            val fs = try {
                SnapshotApp.getInstance().fileSystem.also { it.mkdirs(destinationPath) }
            } catch (e: Exception) {
                entries.forEach { result.failed.add(it.key to e) }
                return@launchGlobalBatch
            }
            var currentIndex = 0
            while (currentIndex < entries.size && !session.isCancelled) {
                val entry = entries[currentIndex]
                withContext(Dispatchers.Main) {
                    loadingDialog.setProgress(currentIndex + 1)
                    loadingDialog.setLabel(entry.appLabel)
                    loadingDialog.setPackageName(entry.key.packageName)
                    loadingDialog.setCurrentItem(entry.groupName)
                }

                try {
                    val resolved = TimelineRepository.resolveEntry(entry.key, groups, timeRange)
                    if (resolved == null) {
                        result.failed.add(entry.key to IllegalStateException(context.getString(R.string.timeline_entry_stale)))
                    } else {
                        val (archivedApp, matchingArchives) = resolved
                        val copies = matchingArchives.map { archive ->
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
                        recordExportEntry(
                            allCopied = allCopied,
                            success = entry.key to archivedApp,
                            failure = entry.key to exportCopyFailure(session.isCancelled),
                            succeeded = result.succeeded,
                            failed = result.failed,
                        )
                    }
                } catch (e: Exception) {
                    result.failed.add(entry.key to e)
                }

                currentIndex++
            }
        }
        loadingDialog.show()
    }

    private fun exportCopyFailure(cancelled: Boolean): Exception {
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
                Glide.with(context).load(archivedApp.appInfo).error(android.R.drawable.sym_def_app_icon).into(itemBinding.appIcon)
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

internal suspend fun <A> deleteEntryArchives(
    archives: List<A>,
    isCancelled: () -> Boolean,
    isLocked: (A) -> Boolean,
    delete: suspend (A) -> Boolean,
    deleteFailed: () -> Exception,
): EntryDeleteOutcome {
    var deletedAny = false
    var skippedLocked = 0
    var failure: Exception? = null
    for (archive in archives) {
        if (isCancelled()) break
        if (isLocked(archive)) {
            skippedLocked++
            continue
        }
        try {
            if (delete(archive)) deletedAny = true
            else if (failure == null) failure = deleteFailed()
        } catch (e: Exception) {
            if (failure == null) failure = e
        }
    }
    return EntryDeleteOutcome(deletedAny, skippedLocked, failure)
}

internal fun <S, F> recordExportEntry(
    allCopied: Boolean,
    success: S,
    failure: F,
    succeeded: MutableList<S>,
    failed: MutableList<F>,
) {
    if (allCopied) succeeded.add(success) else failed.add(failure)
}
