package tiiehenry.android.app.snapshot.instance

import android.content.Context
import android.text.format.Formatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.make.ArchiveMaker
import tiiehenry.android.app.snapshot.archive.make.SnapshotWarning
import tiiehenry.android.app.snapshot.archive.make.SnapshotCommitException
import tiiehenry.android.app.snapshot.archive.make.SnapshotCommitOutcome
import tiiehenry.android.app.snapshot.archive.make.SnapshotCommitter
import tiiehenry.android.app.snapshot.archive.make.SnapshotPrepareException
import tiiehenry.android.app.snapshot.archive.make.SnapshotPublishTarget
import tiiehenry.android.app.snapshot.archive.make.snapshotWarnings
import tiiehenry.android.app.snapshot.archive.make.snapshotWarningsText
import tiiehenry.android.app.snapshot.archive.make.withWarningLines
import tiiehenry.android.app.snapshot.archive.manage.ArchiveManager
import tiiehenry.android.app.snapshot.archive.restore.ArchiveRestorer
import tiiehenry.android.app.snapshot.archive.restore.RestorePreflight
import tiiehenry.android.app.snapshot.config.AppConfigManager
import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.app.snapshot.config.ConfigReadFailedException
import tiiehenry.android.app.snapshot.config.ConfigReadGate
import tiiehenry.android.app.snapshot.external.InstanceProtocol
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.appOpKey
import tiiehenry.android.app.snapshot.group.busyMessageRes
import tiiehenry.android.app.snapshot.main.launch.makearchive.progress.IItemProgressDialog
import tiiehenry.android.app.snapshot.repository.AppDataRepository
import tiiehenry.android.app.snapshot.utils.AppStatusHelper
import tiiehenry.android.app.snapshot.utils.releaseSuspensionThenEndOp
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.fs.IFileType
import tiiehenry.android.snapshot.task.ITaskHandler
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 固定实例：先记下名字和账号，再按普通快照把当前应用备份进 instances/。
 * 更新是再备份一次并替换这一份。普通存档的保留策略碰不到这里。
 */
class InstanceStore(
    private val context: Context,
    private val archivedApp: ArchivedApp,
    private val dialog: IItemProgressDialog,
) {
    // Resolving the providers may wait for a Root service rebind, which throws on the
    // main thread; touch them only from IO work.
    private val fs by lazy { SnapshotApp.getInstance().fileSystem }
    private val appManager by lazy { SnapshotApp.getInstance().appManager }
    private val catalog by lazy { InstanceCatalog(fs, archivedApp.packageDir) }
    private val packageName = archivedApp.appInfo.packageName
    private val userId = archivedApp.appInfo.userId

    fun list() = catalog.list()

    suspend fun create(
        name: String,
        account: String,
        note: String,
        externalId: String = "",
    ): InstanceBackupResult = guarded {
        val info = requireInfo(name, account, note, exceptId = null, externalId = externalId)
        val warnings = backup(existing = null, info = info)
        backupResult(context.getString(R.string.instance_created, info.name), warnings)
    }

    /**
     * @param expectedExternalId 非空时要求实例仍绑定在该调用方名下。检查放在
     * packageOpGuard 内，避免校验后被另一个调用方重新绑定。
     */
    suspend fun update(id: String, expectedExternalId: String? = null): InstanceBackupResult = guarded {
        val current = requireOwned(id, expectedExternalId)
        val warnings = backup(
            existing = current,
            info = InstanceInfo(current.name, current.account, current.note, current.externalId),
        )
        backupResult(context.getString(R.string.instance_updated, current.name), warnings)
    }

    private fun backupResult(message: String, warnings: List<SnapshotWarning>) =
        InstanceBackupResult(withWarningLines(message, snapshotWarningsText(context, warnings)), warnings)

    /** 只改名称、账号、备注；绑定以锁内读到的为准，只经 [bind] / [unbind] 改写。 */
    suspend fun edit(
        id: String,
        name: String,
        account: String,
        note: String,
    ): String = guarded {
        val current = catalog.read(id)
            ?: throw InstanceException(context.getString(R.string.instance_missing), InstanceError.NOT_FOUND)
        val info = requireInfo(name, account, note, exceptId = id, externalId = current.externalId)
        catalog.writeCommitted(
            catalog.slotPath(id),
            current.copy(
                name = info.name,
                account = info.account,
                note = info.note,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        context.getString(R.string.instance_edited, info.name)
    }

    suspend fun bind(id: String, externalId: String): String = guarded {
        val requested = externalId.trim()
        if (requested.isEmpty()) {
            throw InstanceException(context.getString(R.string.instance_external_invalid), InstanceError.VALIDATION)
        }
        val current = catalog.read(id)
            ?: throw InstanceException(context.getString(R.string.instance_missing), InstanceError.NOT_FOUND)
        if (!InstanceProtocol.mayBind(current.externalId, requested)) {
            throw InstanceException(context.getString(R.string.instance_missing), InstanceError.NOT_FOUND)
        }
        val info = requireInfo(current.name, current.account, current.note, exceptId = id, externalId = requested)
        writeExternalId(current, info.externalId)
    }

    suspend fun unbind(id: String, expectedExternalId: String): String = guarded {
        val current = catalog.read(id)
            ?: throw InstanceException(context.getString(R.string.instance_missing), InstanceError.NOT_FOUND)
        if (!InstanceProtocol.mayUnbind(current.externalId, expectedExternalId.trim())) {
            throw InstanceException(context.getString(R.string.instance_missing), InstanceError.NOT_FOUND)
        }
        writeExternalId(current, "")
    }

    private fun writeExternalId(current: AppInstance, externalId: String): String {
        catalog.writeCommitted(
            catalog.slotPath(current.id),
            current.copy(externalId = externalId, updatedAt = System.currentTimeMillis()),
        )
        return context.getString(R.string.instance_edited, current.name)
    }

    suspend fun restore(id: String, expectedExternalId: String? = null): String = guarded {
        requireInstalled()
        val current = requireOwned(id, expectedExternalId)
        status(context.getString(R.string.instance_progress_restore, current.name))
        try {
            val item = InstanceSlot.loadArchiveItem(
                fs,
                appManager,
                archivedApp,
                catalog.slotPath(id),
                current.name,
            )
            ArchiveRestorer.restoreArchiveSuspend(context, archivedApp, item, recordRestore = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: InstanceException) {
            throw InstanceException(context.getString(R.string.instance_restore_failed), InstanceError.RESTORE_FAILED)
        } catch (e: Exception) {
            throw InstanceException(
                context.getString(R.string.instance_restore_failed),
                InstanceError.RESTORE_FAILED,
            )
        }
        context.getString(R.string.instance_restored, current.name)
    }

    suspend fun delete(id: String, expectedExternalId: String? = null): String = guarded {
        if (expectedExternalId == null) {
            // In-app deletion must still remove a slot whose metadata is corrupt;
            // there is no external owner to check in that path.
            if (!catalog.hasSlot(id)) {
                throw InstanceException(context.getString(R.string.instance_missing), InstanceError.NOT_FOUND)
            }
        } else {
            requireOwned(id, expectedExternalId)
        }
        if (!catalog.deleteSlot(id)) {
            throw InstanceException(
                context.getString(R.string.instance_delete_failed),
                InstanceError.DELETE_FAILED,
            )
        }
        context.getString(R.string.instance_deleted)
    }

    /** 返回待提交清单里记下的读取告警（SSAID、权限）。 */
    private suspend fun backup(existing: AppInstance?, info: InstanceInfo): List<SnapshotWarning> {
        requireInstalled()
        val groupConfig = archivedApp.group.config
        val appConfig = AppConfigManager.getInstance().getConfig(packageName, userId)
        groupConfig.reloadIfChanged()
        appConfig.reloadIfChanged()
        try {
            ConfigReadGate.rejectIfUnreadable(groupConfig, appConfig)
        } catch (e: ConfigReadFailedException) {
            throw InstanceException(
                e.message ?: context.getString(R.string.config_read_failed, ""),
            )
        }
        AppStatusHelper.preparePackageForSnapshot(packageName, userId)
        status(context.getString(R.string.instance_progress_save))
        val id = existing?.id ?: InstanceNames.newId()
        val now = System.currentTimeMillis()
        val instance = AppInstance(
            id = id,
            name = info.name,
            account = info.account,
            note = info.note,
            externalId = info.externalId,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
        )
        val committingDir = catalog.committingPath(id)
        if (fs.exists(committingDir) && !fs.delete(committingDir)) {
            throw InstanceException(context.getString(R.string.instance_save_failed))
        }
        val relative = InstancePaths.ROOT_DIR + "/" + id + InstancePaths.COMMITTING_SUFFIX
        val failed = AtomicBoolean(false)
        val error = AtomicReference<String?>(null)
        val tasks = try {
            ArchiveMaker.makeSnapshot(
                fs,
                appManager,
                archivedApp,
                archivedApp.appInfo,
                compressCallback(failed, error),
                groupConfig,
                appConfig,
                archiveName = relative,
            )
        } catch (e: SnapshotPrepareException) {
            throw InstanceException(e.message ?: context.getString(R.string.instance_save_failed))
        }
        if (tasks.finalDir != committingDir) {
            runCatching { fs.delete(tasks.dir) }
            throw InstanceException(context.getString(R.string.instance_save_failed))
        }
        var ownsCommittingDir = false
        val committer = SnapshotCommitter(
            fs,
            archivedApp.packageDir,
            failed = failed::get,
            beforeTask = { _, _, name -> withContext(Dispatchers.Main) { dialog.setCurrentItem(name) } },
        )
        val outcome = try {
            // 不执行快照配置里的「备份后卸载」。那是普通存档的任务，实例备份不执行它。
            committer.commit(
                tasks,
                target = SnapshotPublishTarget(
                    // The payload was staged beside the package's normal archives,
                    // so instances/ may not exist until this first publication.
                    prepare = {
                        val instanceRoot = catalog.rootPath()
                        fs.mkdirs(instanceRoot) || fs.fileType(instanceRoot) == IFileType.TYPE_DIR
                    },
                    onMoved = { ownsCommittingDir = true },
                    afterManifest = { catalog.publishCommit(id) },
                    deleteMovedOnFailure = false,
                ),
                afterMetadata = { catalog.writeCommitted(tasks.dir, instance) },
                // Cleanup must never replace the real failure with a filesystem one.
                // A leftover recovery directory is retried by the next guarded reconcile.
                beforeApkDiscard = {
                    // The caller is told this backup failed, so neither this reconcile
                    // nor a later one may publish it. A new id has no older copy to keep.
                    if (!ownsCommittingDir || catalog.discardCommit(id)) {
                        if (ownsCommittingDir && existing == null) catalog.deleteSlot(id)
                        if (ownsCommittingDir || fs.exists(catalog.previousPath(id))) {
                            catalog.reconcileDetailed(id)
                        }
                    }
                },
            )
        } catch (e: SnapshotCommitException) {
            throw InstanceException(error.get() ?: context.getString(R.string.instance_save_failed))
        }
        val reconcileResult = runCatching { catalog.reconcileDetailed(id) }.getOrDefault(ReconcileResult.Failed)
        if (reconcileResult == ReconcileResult.Failed) {
            throw InstanceException(context.getString(R.string.instance_save_failed))
        }
        return (outcome as SnapshotCommitOutcome.Published).warnings
    }

    private fun compressCallback(
        failed: AtomicBoolean,
        error: AtomicReference<String?>,
    ): ICompressCallback {
        return object : ICompressCallback.Stub() {
            override fun onStart() {}

            override fun onProgress(bytesWritten: Long, bytesPerS: Long) {
                if (failed.get()) return
                dialog.post {
                    val size = Formatter.formatFileSize(context, bytesWritten)
                    dialog.setItemMessage(context.getString(R.string.progress_written, size))
                    if (bytesPerS == 0L) {
                        dialog.setItemStatus(context.getString(R.string.ellipsis))
                    } else {
                        val speed = Formatter.formatFileSize(context, bytesPerS)
                        dialog.setItemStatus("$speed/s")
                    }
                }
            }

            override fun onDone(originSize: Long, targetSize: Long, md5: String) {}

            override fun onError(code: Int, msg: String?) {
                failed.set(true)
                error.compareAndSet(null, msg ?: context.getString(R.string.instance_save_failed))
            }
        }
    }

    private fun requireInstalled() {
        if (!appManager.isInstalled(packageName, userId)) {
            throw InstanceException(
                context.getString(R.string.instance_not_installed),
                InstanceError.VALIDATION,
            )
        }
    }

    private fun requireOwned(id: String, expectedExternalId: String?): AppInstance {
        val current = catalog.read(id)
            ?: throw InstanceException(context.getString(R.string.instance_missing), InstanceError.NOT_FOUND)
        if (expectedExternalId != null && !InstanceProtocol.ownsInstance(current.externalId, expectedExternalId)) {
            throw InstanceException(context.getString(R.string.instance_missing), InstanceError.NOT_FOUND)
        }
        return current
    }

    private fun requireInfo(
        name: String,
        account: String,
        note: String,
        exceptId: String?,
        externalId: String = "",
    ): InstanceInfo {
        return when (val check = InstanceNames.check(name, account, note, catalog.list(), exceptId, externalId)) {
            is InstanceInfoCheck.Ok -> check.info
            InstanceInfoCheck.NameInvalid ->
                throw InstanceException(context.getString(R.string.instance_name_invalid), InstanceError.VALIDATION)
            InstanceInfoCheck.AccountInvalid ->
                throw InstanceException(context.getString(R.string.instance_account_invalid), InstanceError.VALIDATION)
            InstanceInfoCheck.NoteInvalid ->
                throw InstanceException(context.getString(R.string.instance_note_invalid), InstanceError.VALIDATION)
            InstanceInfoCheck.NameTaken ->
                throw InstanceException(context.getString(R.string.instance_name_taken), InstanceError.VALIDATION)
            InstanceInfoCheck.AccountTaken ->
                throw InstanceException(context.getString(R.string.instance_account_taken), InstanceError.VALIDATION)
            InstanceInfoCheck.ExternalInvalid ->
                throw InstanceException(context.getString(R.string.instance_external_invalid), InstanceError.VALIDATION)
            InstanceInfoCheck.ExternalTaken ->
                throw InstanceException(context.getString(R.string.instance_external_taken), InstanceError.VALIDATION)
        }
    }

    private suspend fun status(message: String) {
        withContext(Dispatchers.Main) {
            dialog.setItemMessage(message)
            dialog.setItemStatus(context.getString(R.string.ellipsis))
        }
    }

    private suspend fun <T> guarded(block: suspend InstanceStore.() -> T): T {
        val guard = AppDataRepository.getInstance().packageOpGuard
        val dir = archivedApp.packageDir
        val appKey = appOpKey(userId, packageName)
        if (guard.isGlobalBatchRunning() || !guard.tryBeginPackageOp(dir, appKey)) {
            throw InstanceException(context.getString(guard.busyMessageRes()), InstanceError.BUSY)
        }
        try {
            return withContext(Dispatchers.IO) {
                catalog.reconcileAll()
                block()
            }
        } catch (e: InstanceException) {
            if (e.code == InstanceError.META_WRITE_FAILED) {
                throw InstanceException(context.getString(R.string.instance_save_failed), e.code)
            }
            throw e
        } finally {
            releaseSuspensionThenEndOp(
                release = { AppStatusHelper.releasePackageAfterSnapshot(packageName, userId) },
                endOp = { guard.endPackageOp(dir, appKey) },
            )
        }
    }
}
