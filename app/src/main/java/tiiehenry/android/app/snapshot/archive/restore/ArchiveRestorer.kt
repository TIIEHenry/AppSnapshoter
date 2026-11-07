package tiiehenry.android.app.snapshot.archive.restore

import android.content.Context
import android.content.pm.PackageManager
import android.text.format.Formatter
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.make.TaskSession
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.PackageOpGuard
import tiiehenry.android.app.snapshot.group.appOpKey
import tiiehenry.android.app.snapshot.group.busyMessageRes
import tiiehenry.android.app.snapshot.repository.AppDataRepository
import tiiehenry.android.app.snapshot.main.launch.makearchive.progress.IItemProgressDialog
import tiiehenry.android.app.snapshot.main.launch.makearchive.progress.ItemProgressDialog
import tiiehenry.android.app.snapshot.main.launch.batch.RestoreRecordWriter
import tiiehenry.android.app.snapshot.utils.ApksUtil
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType

/**
 * 存档恢复器 - 恢复流程编排入口
 * 内部职责已拆分为：
 * - [ApkInstaller] APK 安装
 * - [DataRestorer] 数据目录恢复
 * - [PermissionRestorer] 权限/AppOps/SSAID 恢复
 */
object ArchiveRestorer {

    private const val TAG = "ArchiveRestorer"

    private fun validateRestoreUserId(archiveItem: ArchiveItem) {
        val metaUserId = archiveItem.metaInfo.userId
        val targetUserId = archiveItem.appInfo.userId
        if (metaUserId != targetUserId) {
            throw IllegalStateException(
                SnapshotApp.getInstance().getString(
                    R.string.archive_user_mismatch,
                    metaUserId,
                    targetUserId
                )
            )
        }
    }

    private fun validateRestorePackage(context: Context, archivedApp: ArchivedApp, archiveItem: ArchiveItem) {
        try {
            RestorePreflight.requirePackageMatchesDir(
                archiveItem.metaInfo,
                archiveItem.appInfo.packageName,
                archivedApp.packageDir
            )
        } catch (e: ArchivePackageMismatchException) {
            throw IllegalStateException(
                context.getString(R.string.archive_package_mismatch, e.foundPackage, e.directoryPackage),
                e
            )
        }
    }

    /**
     * 调用方必须已持有 [ArchivedApp.packageDir] 的占用（全局批处理或该目录的包级锁）；
     * 这里不再取锁，因为锁不可重入，再取会拒绝调用方自己。
     *
     * 取消语义见 AS-07：改写起点前被取消抛 [RestoreCancelledException]；之后协程取消不中断，
     * [session] 的强制取消抛 [PartialRestoreException]。
     */
    suspend fun restoreArchiveSuspend(
        context: Context,
        archivedApp: ArchivedApp,
        archiveItem: ArchiveItem,
        recordRestore: Boolean = true,
        session: TaskSession = TaskSession(),
    ) {
        requirePackageOpHeld(AppDataRepository.getInstance().packageOpGuard, archivedApp.packageDir)
        val snapShotApp = SnapshotApp.getInstance()
        val fs = snapShotApp.fileSystem
        val appManager = snapShotApp.appManager
        val errorRef = AtomicReference<Exception?>(null)
        val noOpDialog = NoOpItemProgressDialog(errorRef)

        restoreArchive(
            context,
            fs,
            appManager,
            archivedApp,
            archiveItem,
            noOpDialog,
            recordRestore,
            session,
        )

        errorRef.get()?.let { throw it }
    }

    private class NoOpItemProgressDialog(
        private val errorRef: AtomicReference<Exception?>
    ) : IItemProgressDialog {
        override fun setItemMessage(message: String) {}
        override fun setItemStatus(message: String) {}
        override fun setItemProgress(progress: Int) {}
        override fun setCurrentItem(item: String) {}
        override fun showItem() {}
        override fun post(runnable: Runnable) { runnable.run() }
        override fun dismissItem() {}
        override fun setItemException(e: Exception) { errorRef.compareAndSet(null, e) }
    }

    fun restoreArchiveItem(
        context: Context,
        archivedApp: ArchivedApp,
        archiveItem: ArchiveItem,
        updateCurrent: () -> Unit,
        scope: CoroutineScope
    ) {
        val snapShotApp = SnapshotApp.getInstance()
        val fs = snapShotApp.fileSystem
        val appManager = snapShotApp.appManager

        launchSingleRestore(
            context, archivedApp, R.string.archive_preparing_restore, "恢复存档耗时", updateCurrent, scope,
        ) { loadingDialog ->
            restoreArchive(context, fs, appManager, archivedApp, archiveItem, loadingDialog)
        }
    }

    fun restoreAdvanced(
        context: Context,
        archivedApp: ArchivedApp,
        archiveItem: ArchiveItem,
        selectedTypes: Set<String>,
        updateCurrent: () -> Unit,
        viewModelScope: CoroutineScope
    ) {
        val snapShotApp = SnapshotApp.getInstance()
        val fs = snapShotApp.fileSystem
        val appManager = snapShotApp.appManager

        launchSingleRestore(
            context, archivedApp, R.string.archive_preparing_advanced_restore, "高级恢复存档耗时",
            updateCurrent, viewModelScope,
        ) { loadingDialog ->
            restoreArchiveWithSelectedTypes(
                context,
                fs,
                appManager,
                archivedApp,
                archiveItem,
                loadingDialog,
                selectedTypes
            )
        }
    }

    fun restoreLatest(
        archivedApp: ArchivedApp,
        context: Context,
        updateCurrent: () -> Unit,
        viewModelScope: CoroutineScope
    ) {
        val snapShotApp = SnapshotApp.getInstance()
        val fs = snapShotApp.fileSystem
        val appManager = snapShotApp.appManager

        val archiveItem = archivedApp.latestArchive
        if (archiveItem == null) {
            Toast.makeText(context, R.string.archive_no_available, Toast.LENGTH_SHORT).show()
            return
        }

        launchSingleRestore(
            context, archivedApp, R.string.archive_preparing_restore, "恢复存档耗时", updateCurrent, viewModelScope,
        ) { loadingDialog ->
            restoreArchive(context, fs, appManager, archivedApp, archiveItem, loadingDialog)
        }
    }

    /**
     * 存档页单次恢复的共同入口：在 IO 协程里占住 [ArchivedApp.packageDir] 和该应用（用户+包名）再恢复，
     * 全局批处理、同目录的快照/删除/恢复或同一应用在别的分组里的快照/恢复进行中则提示占用、不恢复。
     * 批量恢复和实例恢复已在外层持锁，走 [restoreArchiveSuspend]，不经过这里。
     */
    private fun launchSingleRestore(
        context: Context,
        archivedApp: ArchivedApp,
        @StringRes preparingMessage: Int,
        logLabel: String,
        updateCurrent: () -> Unit,
        scope: CoroutineScope,
        restore: suspend (IItemProgressDialog) -> Unit,
    ) {
        val loadingDialog = ItemProgressDialog(context)
        loadingDialog.setItemMessage(context.getString(preparingMessage))
        loadingDialog.setItemStatus(context.getString(R.string.ellipsis))
        loadingDialog.showItem()

        scope.launch(Dispatchers.IO) {
            finishSingleRestore(
                restore = {
                    val startTime = System.currentTimeMillis()
                    restoreUnderPackageOp(
                        AppDataRepository.getInstance().packageOpGuard,
                        archivedApp.packageDir,
                        appOpKey(archivedApp.appInfo.userId, archivedApp.appInfo.packageName),
                        restore = {
                            restore(loadingDialog)
                            Log.i(TAG, "$logLabel: ${System.currentTimeMillis() - startTime} ms")
                        },
                        onBusy = { busyMessage ->
                            withContext(Dispatchers.Main) {
                                loadingDialog.dismissItem()
                                Toast.makeText(context, busyMessage, Toast.LENGTH_SHORT).show()
                            }
                        },
                    )
                },
                onFailure = { e ->
                    e.printStackTrace()
                    withContext(Dispatchers.Main) {
                        loadingDialog.dismissItem()
                        Toast.makeText(
                            context,
                            context.getString(R.string.archive_restore_failed, e.message ?: ""),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                },
                updateCurrent = updateCurrent,
            )
        }
    }

    private suspend fun restoreArchive(
        context: Context,
        fs: IFileSystem,
        appManager: IAppManager,
        archivedApp: ArchivedApp,
        archiveItem: ArchiveItem,
        loadingDialog: IItemProgressDialog,
        recordRestore: Boolean = true,
        session: TaskSession = TaskSession(),
    ) {
        validateRestoreUserId(archiveItem)
        validateRestorePackage(context, archivedApp, archiveItem)

        val appInfo = archiveItem.appInfo
        val packageName = appInfo.packageName
        val userId = appInfo.userId

        val callback = itemCallback(loadingDialog, context)
        val installed = appManager.isInstalled(packageName, userId)

        var needInstallApk = true
        if (installed) {
            val archiveVersionCode = archiveItem.metaInfo.packageInfo.versionCode
            val archiveApkSize = archiveItem.metaInfo.packageInfo.size

            val installedPackageInfo =
                appManager.getPackageInfo(packageName, PackageManager.GET_META_DATA, userId)
            if (installedPackageInfo != null) {
                val installedVersionCode = installedPackageInfo.longVersionCode
                val installedApkInfo = installedPackageInfo.applicationInfo
                val installedApkSize = if (installedApkInfo != null) {
                    ApksUtil.calculateInstalledApkSize(fs, installedApkInfo)
                } else {
                    0L
                }

                if (installedVersionCode == archiveVersionCode && installedApkSize == archiveApkSize) {
                    needInstallApk = false
                }
            }
        }
        val plan = prepareRestore(context, fs, archivedApp, archiveItem, null, needInstallApk, checkPermissions = true)
        val sideWarnings = rewriteFromStart(
            session,
            cancelledMessage = { context.getString(R.string.archive_restore_cancelled_untouched) },
        ) {
            stopBeforeRestore(context, appManager, packageName, userId, installed, plan)
            if (!restoreItems(
                    context,
                    plan.dataItems,
                    plan.extraItems,
                    loadingDialog,
                    fs,
                    appManager,
                    archivedApp,
                    archiveItem,
                    appInfo,
                    packageName,
                    userId,
                    callback,
                    session,
                )
            ) return@rewriteFromStart null

            completeRestore(
                recordRestore,
                writeRecord = { RestoreRecordWriter.onRestoreSuccess(archivedApp, archiveItem) },
            ) {
                PermissionRestorer.restorePermissions(loadingDialog, archiveItem, plan.permissions, appManager, packageName, userId)
            }
        } ?: return
        withContext(Dispatchers.Main) {
            loadingDialog.dismissItem()
            showRestoreSuccess(context, R.string.archive_restore_success, plan.warnings + sideWarnings)
        }
    }

    private fun showRestoreSuccess(context: Context, successRes: Int, warnings: List<RestoreWarning>) {
        if (warnings.isEmpty()) {
            Toast.makeText(context, successRes, Toast.LENGTH_SHORT).show()
            return
        }
        val text = warnings.joinToString("\n") { warning ->
            context.getString(
                when (warning) {
                    RestoreWarning.PERMISSIONS_MISSING -> R.string.archive_warning_permissions_missing
                    RestoreWarning.PERMISSIONS_UNREADABLE -> R.string.archive_warning_permissions_unreadable
                    RestoreWarning.PERMISSIONS_NOT_BACKED_UP -> R.string.archive_warning_permissions_not_backed_up
                    RestoreWarning.SSAID_NOT_BACKED_UP -> R.string.archive_warning_ssaid_not_backed_up
                    RestoreWarning.SSAID_RESTORE_FAILED -> R.string.archive_ssaid_restore_failed
                }
            )
        }
        Toast.makeText(
            context,
            context.getString(R.string.archive_restore_success_with_warnings, context.getString(successRes), text),
            Toast.LENGTH_LONG
        ).show()
    }

    private suspend fun restoreArchiveWithSelectedTypes(
        context: Context,
        fs: IFileSystem,
        appManager: IAppManager,
        archivedApp: ArchivedApp,
        archiveItem: ArchiveItem,
        loadingDialog: IItemProgressDialog,
        selectedTypes: Set<String>
    ) {
        validateRestoreUserId(archiveItem)
        validateRestorePackage(context, archivedApp, archiveItem)

        val appInfo = archiveItem.appInfo
        val packageName = appInfo.packageName
        val userId = appInfo.userId

        val callback = itemCallback(loadingDialog, context)

        if (selectedTypes.isEmpty()) {
            throw IllegalArgumentException(context.getString(R.string.archive_no_selected_data))
        }

        val needRestoreApk = selectedTypes.contains(CompressItems.COMPRESS_ITEM_APK)
        val installed = appManager.isInstalled(packageName, userId)

        // Computed even when APK is not selected: a full restore would install it.
        var installedApkMatches = false
        if (installed) {
            val archiveVersionCode = archiveItem.metaInfo.packageInfo.versionCode
            val archiveApkSize = archiveItem.metaInfo.packageInfo.size

            val installedPackageInfo =
                appManager.getPackageInfo(packageName, PackageManager.GET_META_DATA, userId)
            if (installedPackageInfo != null) {
                val installedVersionCode = installedPackageInfo.longVersionCode
                val installedApkInfo = installedPackageInfo.applicationInfo
                val installedApkSize = if (installedApkInfo != null) {
                    ApksUtil.calculateInstalledApkSize(fs, installedApkInfo)
                } else {
                    0L
                }
                installedApkMatches =
                    installedVersionCode == archiveVersionCode && installedApkSize == archiveApkSize
            }
        }
        val needInstallApk = needRestoreApk && !installedApkMatches
        if (needRestoreApk && installedApkMatches) Log.i(TAG, "高级恢复: 跳过APK安装，版本相同")

        val hasDataTypes = selectedTypes.any { it != CompressItems.COMPRESS_ITEM_APK }
        if (hasDataTypes && !installed && !needInstallApk) {
            withContext(Dispatchers.Main) {
                loadingDialog.dismissItem()
                Toast.makeText(context, R.string.archive_app_not_installed_restore_apk, Toast.LENGTH_LONG)
                    .show()
            }
            return
        }

        val restorePermissions = needInstallApk || selectedTypes.any {
            it == CompressItems.COMPRESS_ITEM_USER || it == CompressItems.COMPRESS_ITEM_USER_DE
        }
        val plan = prepareRestore(
            context, fs, archivedApp, archiveItem, selectedTypes, needInstallApk, restorePermissions
        )
        val session = TaskSession()
        val sideWarnings = rewriteFromStart(
            session,
            cancelledMessage = { context.getString(R.string.archive_restore_cancelled_untouched) },
        ) {
            stopBeforeRestore(context, appManager, packageName, userId, installed, plan)
            if (!restoreItems(
                    context,
                    plan.dataItems,
                    plan.extraItems,
                    loadingDialog,
                    fs,
                    appManager,
                    archivedApp,
                    archiveItem,
                    appInfo,
                    packageName,
                    userId,
                    callback,
                    session,
                )
            ) return@rewriteFromStart null

            completeRestore(
                recordRestore = coversAllSnapshotItems(archiveItem.metaInfo, selectedTypes, apkRequired = !installedApkMatches),
                writeRecord = { RestoreRecordWriter.onRestoreSuccess(archivedApp, archiveItem) },
            ) {
                if (restorePermissions) {
                    PermissionRestorer.restorePermissions(loadingDialog, archiveItem, plan.permissions, appManager, packageName, userId)
                } else {
                    emptyList()
                }
            }
        } ?: return
        withContext(Dispatchers.Main) {
            loadingDialog.dismissItem()
            showRestoreSuccess(context, R.string.archive_advanced_restore_success, plan.warnings + sideWarnings)
        }
    }

    private fun prepareRestore(
        context: Context,
        fs: IFileSystem,
        archivedApp: ArchivedApp,
        archiveItem: ArchiveItem,
        selectedTypes: Set<String>?,
        needInstallApk: Boolean,
        checkPermissions: Boolean,
    ): PreparedRestore = try {
        RestorePreflight.prepare(
            archiveItem.metaInfo, archiveItem.path, archivedApp.packageDir,
            selectedTypes, needInstallApk,
            readItem = { name, dir -> MetaInfoHelper.readDataItem(fs, name, dir) },
            verifyFile = { item, dir ->
                val path = RestorePreflight.childPath(dir, item.file)
                fs.fileType(path) == IFileType.TYPE_FILE &&
                    fs.length(path) == item.targetSize && fs.md5(path).equals(item.md5, ignoreCase = true)
            },
            checkPermissions = checkPermissions,
            readPermissions = { path -> MetaInfoHelper.readPermissions(fs, path) },
            targetUserId = archiveItem.appInfo.userId,
        )
    } catch (e: ArchiveValidationException) {
        val message = e.extraItemName?.let { context.getString(R.string.extra_item_path_not_allowed, it, e.invalidPath) }
            ?: context.getString(R.string.archive_validation_failed, e.invalidPath)
        throw IllegalStateException(message, e)
    }

    private fun stopBeforeRestore(
        context: Context,
        appManager: IAppManager,
        packageName: String,
        userId: Int,
        installed: Boolean,
        plan: PreparedRestore
    ) {
        // Each decompressor replaces only its selected target. pm clear would also
        // erase USER/USER_DE and permissions when only MEDIA/OBB/extra was selected.
        if (installed && (plan.dataItems.isNotEmpty() || plan.extraItems.isNotEmpty()) &&
            !appManager.forceStopPackage(packageName, userId)) {
            throw IllegalStateException(context.getString(R.string.archive_stop_failed, packageName))
        }
    }

    /** 返回 false 表示失败已交给 [loadingDialog]；强制取消抛 [PartialRestoreException]，不经对话框。 */
    private suspend fun restoreItems(
        context: Context,
        needRestoreDataItems: MutableList<MetaDataItem>,
        extraItems: Map<MetaDataItem, String>,
        loadingDialog: IItemProgressDialog,
        fs: IFileSystem,
        appManager: IAppManager,
        archivedApp: ArchivedApp,
        archiveItem: ArchiveItem,
        appInfo: AppInfo,
        packageName: String,
        userId: Int,
        callback: DataItemCallback,
        session: TaskSession,
    ): Boolean {
        val dataSteps = needRestoreDataItems.map { dataItem ->
            RestoreStep(dataItem.name) {
                restoreDataItem(
                    fs,
                    appManager,
                    archivedApp,
                    archiveItem,
                    dataItem,
                    appInfo,
                    packageName,
                    userId,
                    callback,
                    loadingDialog,
                    session,
                )
            }
        }
        val extraSteps = extraItems.map { (extraDataItem, extraPath) ->
            RestoreStep(extraDataItem.name) {
                DataRestorer.restoreExtraItem(
                    fs,
                    archiveItem,
                    extraDataItem,
                    extraPath,
                    callback,
                    session,
                )
            }
        }
        val steps = dataSteps + extraSteps
        if (extraItems.isNotEmpty()) Log.i(TAG, "恢复 ${extraItems.size} 个额外项目")

        try {
            runRestoreSteps(
                steps,
                session,
                onStep = { index, step ->
                    val label = if (index < dataSteps.size) step.name else context.getString(
                        R.string.archive_restore_extra_progress,
                        step.name,
                        extraItems.values.elementAt(index - dataSteps.size),
                    )
                    withContext(Dispatchers.Main) {
                        loadingDialog.setCurrentItem(label)
                        loadingDialog.setItemProgress(((index + 1) * 100) / steps.size)
                    }
                },
                partial = { replaced, notReplaced ->
                    val none = context.getString(R.string.archive_restore_partial_none)
                    PartialRestoreException(
                        context.getString(
                            R.string.archive_restore_partial,
                            replaced.joinToString(", ").ifEmpty { none },
                            notReplaced.joinToString(", ").ifEmpty { none },
                        ),
                        replaced,
                        notReplaced,
                    )
                },
            )
        } catch (e: PartialRestoreException) {
            throw e
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                loadingDialog.setItemException(e)
            }
            return false
        }
        return true
    }

    private suspend fun restoreDataItem(
        fs: IFileSystem,
        appManager: IAppManager,
        archivedApp: ArchivedApp,
        archiveItem: ArchiveItem,
        dataItem: MetaDataItem,
        appInfo: AppInfo,
        packageName: String,
        userId: Int,
        callback: DataItemCallback,
        loadingDialog: IItemProgressDialog,
        session: TaskSession,
    ) {
        when (dataItem.name) {
            CompressItems.COMPRESS_ITEM_APK -> {
                ApkInstaller.installApks(
                    fs,
                    appManager,
                    archivedApp,
                    archiveItem,
                    dataItem,
                    packageName,
                    userId,
                    callback,
                    session,
                )
            }

            CompressItems.COMPRESS_ITEM_DATA -> {
                DataRestorer.restoreData(
                    fs,
                    appManager,
                    archiveItem,
                    dataItem,
                    appInfo.getPackageDataDir(),
                    callback,
                    session,
                )
            }

            CompressItems.COMPRESS_ITEM_USER -> {
                DataRestorer.restoreData(fs, appManager, archiveItem, dataItem, appInfo.getUserDir(), callback, session)
            }

            CompressItems.COMPRESS_ITEM_USER_DE -> {
                DataRestorer.restoreData(fs, appManager, archiveItem, dataItem, appInfo.getUserDeDir(), callback, session)
            }

            CompressItems.COMPRESS_ITEM_OBB -> {
                DataRestorer.restoreData(
                    fs,
                    appManager,
                    archiveItem,
                    dataItem,
                    appInfo.getPackageObbDir(),
                    callback,
                    session,
                )
            }

            CompressItems.COMPRESS_ITEM_MEDIA -> {
                DataRestorer.restoreData(
                    fs,
                    appManager,
                    archiveItem,
                    dataItem,
                    appInfo.getPackageMediaDir(),
                    callback,
                    session,
                )
            }

            else -> {}
        }
    }

    private fun itemCallback(
        loadingDialog: IItemProgressDialog,
        context: Context
    ): DataItemCallback {
        return object : DataItemCallback {
            override fun onStart(dataItem: MetaDataItem) {
                loadingDialog.post {
                    loadingDialog.setItemStatus(context.getString(R.string.ellipsis))
                }
            }

            override fun onProgress(dataItem: MetaDataItem, bytesWritten: Long, bytesPerS: Long) {
                loadingDialog.post {
                    val fileSize = Formatter.formatFileSize(context, bytesWritten)
                    loadingDialog.setItemMessage(context.getString(R.string.archive_read_progress, fileSize))
                    if (bytesPerS == 0L) {
                        loadingDialog.setItemStatus(context.getString(R.string.ellipsis))
                    } else {
                        val speed = Formatter.formatFileSize(context, bytesPerS)
                        loadingDialog.setItemStatus("$speed/s")
                    }
                }
            }

            override fun onDone(
                dataItem: MetaDataItem,
                originSize: Long,
                targetSize: Long,
                md5: String
            ) {
            }

            override fun onError(dataItem: MetaDataItem, e: Exception) {
                loadingDialog.post {
                    loadingDialog.setItemException(e)
                }
            }
        }
    }
}

/**
 * Call once every data item has been applied. The restore record means the snapshot's data
 * reached the device, so it is written before permissions and SSAID: a later failure there
 * must not leave the app in the "since last restore" scope to be overwritten again.
 */
internal suspend fun completeRestore(
    recordRestore: Boolean,
    writeRecord: () -> Unit,
    restoreSide: suspend () -> List<RestoreWarning>,
): List<RestoreWarning> {
    if (recordRestore) writeRecord()
    return restoreSide()
}

/**
 * Whether an advanced restore of [selectedTypes] applied everything a full restore of this
 * snapshot would. Only then may it write the restore record; a partial extraction must not
 * take the app out of the "since last restore" scope. [apkRequired]: the installed APK
 * differs from the snapshot's, so a full restore would install it.
 */
internal fun coversAllSnapshotItems(metaInfo: MetaInfo, selectedTypes: Set<String>, apkRequired: Boolean): Boolean {
    val suffix = MetaInfoHelper.DATA_ITEM_FILE_EXTENSION
    val required = metaInfo.dataItems.orEmpty()
        .filter { it != "${CompressItems.COMPRESS_ITEM_APK}$suffix" }
        .map { it.removeSuffix(suffix) } +
        metaInfo.extraItems.orEmpty().keys.map { it.removeSuffix(suffix) } +
        listOfNotNull(CompressItems.COMPRESS_ITEM_APK.takeIf { apkRequired })
    return selectedTypes.containsAll(required)
}

/**
 * 占住 [packageDir] 和 [appKey] 执行 [restore]；任一被占用时不执行，改为把提示资源交给 [onBusy]。
 * [restore] 抛出的异常原样传出，锁在此之前已释放。
 */
internal suspend fun restoreUnderPackageOp(
    guard: PackageOpGuard,
    packageDir: String,
    appKey: String,
    restore: suspend () -> Unit,
    onBusy: suspend (Int) -> Unit,
) {
    val restored = guard.withPackageOp(packageDir, busy = false, appKey = appKey) {
        restore()
        true
    }
    if (!restored) onBusy(guard.busyMessageRes())
}

/** 锁不可重入，[ArchiveRestorer.restoreArchiveSuspend] 不自己取锁，只确认调用方已持有全局锁或该目录的锁。 */
internal fun requirePackageOpHeld(guard: PackageOpGuard, packageDir: String) {
    check(guard.isBusy(packageDir)) {
        "restoreArchiveSuspend requires PackageOpGuard to hold $packageDir"
    }
}

/** Success and failure both refresh [updateCurrent] on [mainDispatcher], after [onFailure] when [restore] throws. */
internal suspend fun finishSingleRestore(
    restore: suspend () -> Unit,
    onFailure: suspend (Exception) -> Unit,
    updateCurrent: () -> Unit,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    try {
        restore()
    } catch (e: Exception) {
        onFailure(e)
    } finally {
        withContext(mainDispatcher) { updateCurrent() }
    }
}
