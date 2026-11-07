package tiiehenry.android.app.snapshot.main.launch.batch

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.bumptech.glide.Glide
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.archive.make.TaskSession
import tiiehenry.android.app.snapshot.archive.restore.ArchiveRestorer
import tiiehenry.android.app.snapshot.archive.restore.RestoreCancelledException
import tiiehenry.android.app.snapshot.databinding.ItemErrorAppBinding
import tiiehenry.android.app.snapshot.databinding.ItemSuccessAppBinding
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.main.launch.makearchive.progress.GroupItemsProgressDialog

class GroupBatchRestorer(
    private val context: Context,
    private val coroutineScope: CoroutineScope,
    private val snapshotViewModel: SnapshotViewModel,
    private val onRefresh: (SnapGroup) -> Unit
) {

    fun execute(group: SnapGroup, tasks: List<GroupRestoreTask>) {
        if (tasks.isEmpty()) return
        if (!snapshotViewModel.tryBeginBatchOperation()) {
            Toast.makeText(context, snapshotViewModel.batchBusyMessageRes(), Toast.LENGTH_SHORT).show()
            return
        }

        val loadingDialog = GroupItemsProgressDialog(context)
        loadingDialog.setTotalProgress(tasks.size)
        val succeeded = mutableListOf<ArchivedApp>()
        val failed = mutableMapOf<ArchivedApp, Exception>()
        val session = TaskSession()
        val startTime = System.currentTimeMillis()

        loadingDialog.setOnCancelListener {
            session.cancel()
            loadingDialog.setFinishButtonAsForceCancel { session.cancel(force = true) }
            loadingDialog.setLabel(context.getString(R.string.timeline_batch_cancelled))
        }
        loadingDialog.setOnFailListener {
            if (failed.isNotEmpty()) showErroredAppsDialog(failed)
            else Toast.makeText(context, R.string.timeline_batch_no_errors, Toast.LENGTH_SHORT).show()
        }
        loadingDialog.setOnSuccessListener {
            if (succeeded.isNotEmpty()) showSuccessAppsDialog(succeeded)
            else Toast.makeText(context, R.string.timeline_batch_no_success, Toast.LENGTH_SHORT).show()
        }

        launchGlobalBatch(
            coroutineScope,
            endBatch = snapshotViewModel::endBatchOperation,
            onFinished = {
                snapshotViewModel.loadGroups()
                onRefresh(group)
                updateDialogFinishState(
                    loadingDialog,
                    System.currentTimeMillis() - startTime,
                    succeeded.size,
                    failed.size,
                    session.isCancelled
                )
            },
        ) {
            runGroupRestoreLoop(
                taskCount = tasks.size,
                session = session,
                resolve = { index ->
                    GroupBatchRestorePlanner.resolveTaskAt(
                        tasks[index],
                        snapshotViewModel.groupList.value.orEmpty()
                    )
                },
                onItem = { index, task ->
                    withContext(Dispatchers.Main) {
                        loadingDialog.setProgress(index + 1)
                        loadingDialog.setLabel(task.app.appInfo.label)
                        loadingDialog.setPackageName(task.app.appInfo.packageName)
                        loadingDialog.setCurrentItem(task.archive.name)
                    }
                },
                onStale = { index ->
                    failed[tasks[index].app] = IllegalStateException(
                        context.getString(R.string.timeline_entry_stale)
                    )
                },
                restore = { task, taskSession ->
                    ArchiveRestorer.restoreArchiveSuspend(context, task.app, task.archive, session = taskSession)
                },
                onSucceeded = { _, task -> succeeded.add(task.app) },
                onFailed = { index, error -> failed[tasks[index].app] = error }
            )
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
        val timeStr = if (timeSeconds < 60) {
            context.getString(R.string.timeline_batch_time_seconds, timeSeconds)
        } else {
            context.getString(R.string.timeline_batch_time_minutes, timeSeconds / 60, timeSeconds % 60)
        }
        loadingDialog.setLabel(
            if (isCancelled) context.getString(R.string.timeline_batch_cancelled)
            else context.getString(R.string.timeline_batch_finished)
        )
        loadingDialog.setCurrentItem(context.getString(R.string.timeline_batch_total_time, timeStr))
        loadingDialog.setItemMessage(context.getString(R.string.timeline_batch_success_count, succeedCount))
        loadingDialog.setItemStatus(context.getString(R.string.timeline_batch_fail_count, errorCount))
        loadingDialog.setPackageName("")
        loadingDialog.setFinishButtonAsClose { loadingDialog.dismiss() }
    }

    private fun showErroredAppsDialog(erroredList: Map<ArchivedApp, Exception>) {
        val items = erroredList.entries.toList()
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
                val (archivedApp, exception) = items[position]
                Glide.with(context).load(archivedApp.appInfo).error(android.R.drawable.sym_def_app_icon).into(itemBinding.appIcon)
                itemBinding.appLabel.text = archivedApp.appInfo.label
                itemBinding.packageName.text = archivedApp.appInfo.packageName
                itemBinding.errorIcon.setOnClickListener {
                    MaterialAlertDialogBuilder(context)
                        .setTitle(
                            context.getString(
                                R.string.timeline_batch_error_detail_title,
                                archivedApp.appInfo.label
                            )
                        )
                        .setMessage(exception.toString())
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
                return itemBinding.root
            }
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.timeline_batch_error_title, items.size))
            .setAdapter(adapter) { _, _ -> }
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun showSuccessAppsDialog(succeededList: List<ArchivedApp>) {
        val items = succeededList.toList()
        val adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(position: Int) = items[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val itemBinding = ItemSuccessAppBinding.inflate(LayoutInflater.from(context), parent, false)
                val archivedApp = items[position]
                Glide.with(context).load(archivedApp.appInfo).error(android.R.drawable.sym_def_app_icon).into(itemBinding.appIcon)
                itemBinding.appLabel.text = archivedApp.appInfo.label
                itemBinding.packageName.text = archivedApp.appInfo.packageName
                itemBinding.successInfo.text = archivedApp.group.name
                return itemBinding.root
            }
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(context.getString(R.string.timeline_batch_success_title, items.size))
            .setAdapter(adapter) { _, _ -> }
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}

/**
 * 分组批量与时间线批量恢复共用的逐个恢复循环（AS-07）。[session] 取消后不再开始下一个应用；
 * 改写起点前被取消（[RestoreCancelledException]）的应用不进任何名单，部分恢复进失败名单。
 * 作用域被取消时当前应用由 [restore] 做完，循环在下一个应用之前停下。
 */
internal suspend fun <T> runGroupRestoreLoop(
    taskCount: Int,
    session: TaskSession,
    resolve: (Int) -> T?,
    onItem: suspend (Int, T) -> Unit,
    onStale: (Int) -> Unit,
    restore: suspend (T, TaskSession) -> Unit,
    onSucceeded: (Int, T) -> Unit,
    onFailed: (Int, Exception) -> Unit,
) {
    for (index in 0 until taskCount) {
        if (session.isCancelled) break
        currentCoroutineContext().ensureActive()
        val task = try {
            resolve(index)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onFailed(index, e)
            continue
        }
        if (task == null) {
            onStale(index)
            continue
        }
        onItem(index, task)
        try {
            restore(task, session)
            onSucceeded(index, task)
        } catch (e: RestoreCancelledException) {
            break
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onFailed(index, e)
        }
    }
}
