package tiiehenry.android.app.snapshot.main.launch.makearchive

import android.content.Context
import android.text.format.Formatter
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.config.AppConfigManager
import tiiehenry.android.app.snapshot.config.ConfigReadFailedException
import tiiehenry.android.app.snapshot.config.ConfigReadGate
import tiiehenry.android.app.snapshot.archive.manage.ArchiveManager
import tiiehenry.android.app.snapshot.archive.manage.RetentionPolicyExecutor
import tiiehenry.android.app.snapshot.archive.make.ArchiveMaker
import tiiehenry.android.app.snapshot.archive.make.StagedSharedApk
import tiiehenry.android.app.snapshot.main.launch.launchUiContextUsable
import tiiehenry.android.app.snapshot.archive.make.TaskSession
import tiiehenry.android.app.snapshot.archive.make.SnapshotCancelledException
import tiiehenry.android.app.snapshot.archive.make.SnapshotCommitException
import tiiehenry.android.app.snapshot.archive.make.SnapshotCommitOutcome
import tiiehenry.android.app.snapshot.archive.make.SnapshotCommitStage
import tiiehenry.android.app.snapshot.archive.make.SnapshotCommitter
import tiiehenry.android.app.snapshot.archive.make.SnapshotWarning
import kotlinx.coroutines.job
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.appOpKey
import tiiehenry.android.app.snapshot.group.busyMessageRes
import tiiehenry.android.app.snapshot.group.packageDirInGroup
import tiiehenry.android.app.snapshot.main.launch.exception.ArchiveFailedException
import tiiehenry.android.app.snapshot.main.launch.makearchive.progress.IItemProgressDialog
import tiiehenry.android.app.snapshot.main.launch.makearchive.progress.ItemProgressDialog
import tiiehenry.android.app.snapshot.utils.AppStatusHelper
import tiiehenry.android.app.snapshot.utils.releaseSuspensionThenEndOp
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.task.ITaskHandler
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.collections.iterator

/**
 * 快照创建管理类
 * 负责应用快照的创建流程
 */
class SnapshotCreator(
    private val context: Context,
    private val viewModelScope: CoroutineScope
) {

    companion object {
        private const val TAG = "SnapshotCreator"
    }

    /**
     * 创建快照的回调接口
     */
    interface Callback {
        /** [warnings] 只经这里交给调用方，由调用方决定逐项提示还是汇总。 */
        fun onSuccess(warnings: List<SnapshotWarning>)
        fun onError(e: Exception)
        fun onFinish()
    }

    /**
     * 创建应用快照
     * @param item 应用快照项
     * @param group 所属组
     * @param callback 回调
     */
    fun createSnapshot(item: ArchivedApp, group: SnapGroup, callback: Callback? = null) {
        val loadingDialog = ItemProgressDialog(context)
        loadingDialog.setItemMessage(context.getString(R.string.progress_creating_archive))
        loadingDialog.setItemStatus(context.getString(R.string.ellipsis))
        loadingDialog.showItem()
        createSnapshot(loadingDialog, item, group, TaskSession(), callback)
    }

    /**
     * 创建应用快照
     * @param item 应用快照项
     * @param group 所属组
     * @param session 只看强制取消：它中断正在运行的压缩任务，结果按未创建处理（AS-25）；
     *   普通取消由批处理在应用之间处理。
     * @param callback 回调
     */
    fun createSnapshot(
        loadingDialog: IItemProgressDialog,
        item: ArchivedApp,
        group: SnapGroup,
        session: TaskSession,
        callback: Callback? = null,
        callerHoldsPackageOp: Boolean = false
    ) {
        val failed = AtomicBoolean(false)
        val errorMessage = AtomicReference<String?>(null)

        val reportError = { msg: Exception ->
            failed.set(true)
            errorMessage.compareAndSet(null, msg.message)
            loadingDialog.setItemException(msg)
        }
        val reportErrorMessage = { msg: String ->
            reportError(ArchiveFailedException(msg))
        }

        launchWithFinish(
            viewModelScope,
            Dispatchers.IO,
            Dispatchers.Main,
            onFinish = { callback?.onFinish() },
        ) {
            val packageDir = item.packageDir
            val packageName = item.appInfo.packageName
            val userId = item.appInfo.userId
            val groupRoot = group.path
            if (!packageDirInGroup(packageDir, groupRoot)) {
                Log.e(TAG, "createSnapshot refused: dir=$packageDir not under group=${group.id} root=$groupRoot")
                withContext(Dispatchers.Main) {
                    val ex = ArchiveFailedException(context.getString(R.string.snapshot_group_mismatch, packageDir, group.name))
                    reportError(ex)
                    callback?.onError(ex)
                }
                return@launchWithFinish
            }
            val guard = tiiehenry.android.app.snapshot.repository.AppDataRepository.getInstance().packageOpGuard
            val packageOp = beginSnapshotPackageOp(
                packageDir,
                appOpKey(userId, packageName),
                callerHoldsPackageOp,
                guard::tryBeginPackageOp
            )
            if (!snapshotPackagingAllowed(packageOp)) {
                val busyMessage = guard.busyMessageRes()
                withContext(Dispatchers.Main) {
                    val ex = ArchiveFailedException(context.getString(busyMessage))
                    reportError(ex)
                    callback?.onError(ex)
                }
                return@launchWithFinish
            }
            var fs: IFileSystem? = null
            var pendingDir: String? = null
            var stagedApk: StagedSharedApk? = null
            var published = false
            try {
                val snapShotApp = SnapshotApp.getInstance()
                val resolvedFs = snapShotApp.fileSystem
                fs = resolvedFs
                val appManager = snapShotApp.appManager

                // 获取应用配置（使用 AppConfigManager 复用实例）
                val appConfig = AppConfigManager.getInstance().getConfig(packageName, userId)
                val groupConfig = group.config
                groupConfig.reloadIfChanged()
                appConfig.reloadIfChanged()
                ConfigReadGate.rejectIfUnreadable(groupConfig, appConfig)
                Log.i(
                    TAG,
                    "createSnapshot pkg=$packageName user=$userId dir=${item.packageDir} group=${group.id}"
                )

                // 挂起应用，减少备份期间数据变更（不做 forceStop）
                if (!AppStatusHelper.preparePackageForSnapshot(packageName, userId)) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.snapshot_suspend_failed, packageName),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }

                // 创建压缩回调
                val compressCallback =
                    createCompressCallback(context, loadingDialog, failed, reportErrorMessage)

                val job = coroutineContext.job
                val snapshotTasks = try {
                    ArchiveMaker.makeSnapshot(
                        resolvedFs, appManager, item, item.appInfo, compressCallback, groupConfig, appConfig,
                        checkCancelled = {
                            if (session.isForceCancelled || !job.isActive) throw SnapshotCancelledException()
                        },
                    )
                } catch (_: SnapshotCancelledException) {
                    return@launchWithFinish
                }
                pendingDir = snapshotTasks.dir
                stagedApk = snapshotTasks.stagedApk
                val committer = SnapshotCommitter(
                    resolvedFs,
                    packageDir,
                    isCancelled = { session.isForceCancelled },
                    failed = failed::get,
                    startTask = session::startAttached,
                    beforeTask = { index, total, name ->
                        withContext(Dispatchers.Main) {
                            if (failed.get()) return@withContext
                            loadingDialog.setItemProgress(index * 100 / total)
                            loadingDialog.setCurrentItem(name)
                            loadingDialog.setItemMessage(context.getString(R.string.progress_processing))
                            loadingDialog.setItemStatus("...")
                        }
                    },
                )
                val outcome = try {
                    committer.commit(snapshotTasks, runUninstall = true)
                } catch (e: SnapshotCommitException) {
                    val reason = errorMessage.get() ?: snapshotCommitFailureMessage(context, e)
                    Log.e(TAG, "snapshot aborted: $reason", e)
                    withContext(Dispatchers.Main) {
                        val ex = ArchiveFailedException(reason)
                        if (!failed.get()) {
                            reportError(ex)
                        } else {
                            // 已通过回调写入对话框；仍要通知上层
                            loadingDialog.setItemException(ex)
                        }
                        callback?.onError(ex)
                    }
                    return@launchWithFinish
                }
                val backupWarnings = when (outcome) {
                    is SnapshotCommitOutcome.Published -> {
                        published = true
                        outcome.warnings
                    }
                    SnapshotCommitOutcome.Cancelled -> return@launchWithFinish
                }
                // 重新加载应用数据
                ArchiveManager.reloadArchives(item, true)
                // 异步执行保留策略清理（不阻塞UI）
                RetentionPolicyExecutor.applyPolicy(item, groupConfig, appConfig)
                withContext(Dispatchers.Main) {
                    callback?.onSuccess(backupWarnings)
                    loadingDialog.dismissItem()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ConfigReadFailedException) {
                withContext(Dispatchers.Main) {
                    val ex = ArchiveFailedException(
                        context.getString(R.string.snapshot_config_unreadable, e.message.orEmpty()),
                    )
                    if (launchUiContextUsable(context)) {
                        reportError(ex)
                    } else {
                        failed.set(true)
                        errorMessage.compareAndSet(null, ex.message)
                    }
                    callback?.onError(ex)
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    callback?.onError(e)
                    reportError(e)
                }
            } finally {
                withContext(NonCancellable) {
                    finishSnapshotAttempt(
                        fs = fs,
                        pendingDir = pendingDir,
                        packageDir = packageDir,
                        stagedApk = stagedApk,
                        published = published,
                        release = {
                            if (!AppStatusHelper.releasePackageAfterSnapshot(packageName, userId)) {
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.snapshot_unsuspend_failed, packageName),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        },
                        endOp = { endSnapshotPackageOp(packageOp, guard::endPackageOp) },
                        reload = { ArchiveManager.reloadArchives(item, true) },
                    )
                }
            }
        }
    }

    /**
     * 创建压缩回调
     */
    private fun createCompressCallback(
        context: Context,
        loadingDialog: IItemProgressDialog,
        failed: AtomicBoolean,
        onErrorCallback: (String) -> Unit
    ): ICompressCallback {
        return object : ICompressCallback.Stub() {
            override fun onStart() {
                // 可选：显示开始状态
            }

            override fun onProgress(bytesWritten: Long, bytesPerS: Long) {
                if (failed.get()) return
                viewModelScope.launch(Dispatchers.Main) {
                    if (failed.get()) return@launch
                    val fileSize = Formatter.formatFileSize(context, bytesWritten)
                    loadingDialog.setItemMessage(
                        context.getString(R.string.progress_written, fileSize)
                    )
                    if (bytesPerS == 0L) {
                        loadingDialog.setItemStatus("...")
                    } else {
                        val speed = Formatter.formatFileSize(context, bytesPerS)
                        loadingDialog.setItemStatus("$speed/s")
                    }
                }
            }

            override fun onDone(originSize: Long, targetSize: Long, md5: String) {
                // 任务完成时的回调
            }

            override fun onError(code: Int, msg: String?) {
                // A force cancel is not a failure of this app; the committer reports it as cancelled.
                if (code == CompressErrorCode.ERR_CANCELLED) return
                val message = msg ?: "unknown"
                // 同步标记，避免后续任务继续；UI 更新仍切主线程
                failed.set(true)
                viewModelScope.launch(Dispatchers.Main) {
                    onErrorCallback(message)
                }
            }
        }
    }
}

/**
 * [onFinish] 在 [mainDispatcher] 上恰好执行一次：[scope] 在启动前已取消（[body] 不执行）、
 * 执行中被取消、正常或异常结束都一样。调用方在 launch 之前取的锁（如批量存档的包目录锁）
 * 只能在 onFinish 里释放，所以这里用 ATOMIC 启动，不能因为取消而跳过整个协程。
 */
@OptIn(DelicateCoroutinesApi::class)
internal fun launchWithFinish(
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher,
    mainDispatcher: CoroutineDispatcher,
    onFinish: () -> Unit,
    body: suspend CoroutineScope.() -> Unit,
): Job = scope.launch(dispatcher, start = CoroutineStart.ATOMIC) {
    try {
        if (isActive) body()
    } finally {
        withContext(NonCancellable + mainDispatcher) { onFinish() }
    }
}

internal fun snapshotCommitFailureMessage(context: Context, e: SnapshotCommitException): String = when (e.stage) {
    SnapshotCommitStage.PAYLOAD -> e.taskName?.let { "task $it failed (code=${e.taskCode})" }
        ?: context.getString(R.string.snapshot_payload_failed)
    SnapshotCommitStage.METADATA -> context.getString(R.string.snapshot_metadata_failed)
    SnapshotCommitStage.VALIDATE, SnapshotCommitStage.PUBLISH -> e.message.orEmpty()
}

internal sealed class SnapshotPackageOp {
    data object HeldByCaller : SnapshotPackageOp()
    data object Denied : SnapshotPackageOp()
    data class Acquired(val packageDir: String, val appKey: String) : SnapshotPackageOp()
}

internal fun beginSnapshotPackageOp(
    packageDir: String,
    appKey: String,
    callerHoldsPackageOp: Boolean,
    tryBeginPackageOp: (String, String) -> Boolean
): SnapshotPackageOp {
    if (callerHoldsPackageOp) return SnapshotPackageOp.HeldByCaller
    return if (tryBeginPackageOp(packageDir, appKey)) {
        SnapshotPackageOp.Acquired(packageDir, appKey)
    } else {
        SnapshotPackageOp.Denied
    }
}

internal fun snapshotPackagingAllowed(op: SnapshotPackageOp): Boolean =
    op !is SnapshotPackageOp.Denied

internal fun endSnapshotPackageOp(
    op: SnapshotPackageOp,
    endPackageOp: (String, String) -> Unit
) {
    if (op is SnapshotPackageOp.Acquired) {
        endPackageOp(op.packageDir, op.appKey)
    }
}

/**
 * 收尾复用尝试开始时解析好的 [fs]。删除 pending 失败只记在 runCatching 里，
 * [release] 和 [endOp] 仍然执行。已发布的快照不删目录、不回收共享 APK。
 */
internal suspend fun finishSnapshotAttempt(
    fs: IFileSystem?,
    pendingDir: String?,
    packageDir: String,
    stagedApk: StagedSharedApk?,
    published: Boolean,
    release: suspend () -> Unit,
    endOp: () -> Unit,
    reload: suspend () -> Unit,
) {
    if (!published && fs != null) {
        if (pendingDir != null) {
            runCatching { fs.delete(pendingDir) }
        }
        ArchiveManager.discardUnpublishedSharedApk(fs, packageDir, stagedApk)
    }
    releaseSuspensionThenEndOp(release = release, endOp = endOp)
    reload()
}
