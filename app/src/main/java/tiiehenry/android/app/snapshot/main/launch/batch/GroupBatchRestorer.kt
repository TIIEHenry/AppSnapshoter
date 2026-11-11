package tiiehenry.android.app.snapshot.main.launch.batch

import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotViewModel
import tiiehenry.android.app.snapshot.archive.make.TaskSession
import tiiehenry.android.app.snapshot.archive.restore.ArchiveRestorer
import tiiehenry.android.app.snapshot.archive.restore.RestoreCancelledException
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.SnapGroup

/** 批量恢复跑在 [BatchProgressCenter.scope]，进度与结果经 [BatchProgressCenter.store] 交给界面（AS-39）。 */
class GroupBatchRestorer(
    private val context: Context,
    private val snapshotViewModel: SnapshotViewModel,
    private val onRefresh: (SnapGroup) -> Unit
) {

    fun execute(group: SnapGroup, tasks: List<GroupRestoreTask>) {
        if (tasks.isEmpty()) return
        if (!snapshotViewModel.tryBeginBatchOperation()) {
            Toast.makeText(context, snapshotViewModel.batchBusyMessageRes(), Toast.LENGTH_SHORT).show()
            return
        }

        val appContext = context.applicationContext
        val progress = BatchProgressCenter.store
        val session = TaskSession()
        val id = progress.start(tasks.size, session, forceCancel = true)
        val startTime = System.currentTimeMillis()

        launchGlobalBatch(
            BatchProgressCenter.scope,
            endBatch = snapshotViewModel::endBatchOperation,
            onFinished = {
                snapshotViewModel.loadGroups()
                onRefresh(group)
                progress.finish(id, System.currentTimeMillis() - startTime, session.isCancelled)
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
                    progress.update(id) {
                        it.copy(
                            position = index + 1,
                            label = task.app.appInfo.label,
                            packageName = task.app.appInfo.packageName,
                            currentItem = task.archive.name,
                        )
                    }
                },
                onStale = { index ->
                    progress.addFailed(
                        id, failedRow(tasks[index].app, IllegalStateException(appContext.getString(R.string.timeline_entry_stale)))
                    )
                },
                restore = { task, taskSession ->
                    ArchiveRestorer.restoreArchiveSuspend(appContext, task.app, task.archive, session = taskSession)
                },
                onSucceeded = { _, task -> progress.addSucceeded(id, succeededRow(task.app)) },
                onFailed = { index, error -> progress.addFailed(id, failedRow(tasks[index].app, error)) }
            )
        }
    }

    private fun succeededRow(app: ArchivedApp) =
        BatchResultRow(app, app.appInfo.label, app.appInfo.packageName, app.group.name)

    private fun failedRow(app: ArchivedApp, error: Exception) =
        BatchResultRow(app, app.appInfo.label, app.appInfo.packageName, app.appInfo.packageName, error)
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
