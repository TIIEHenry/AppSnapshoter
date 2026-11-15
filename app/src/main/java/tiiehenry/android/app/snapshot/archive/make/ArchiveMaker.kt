package tiiehenry.android.app.snapshot.archive.make

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.util.Log
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.config.AppConfig
import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.app.snapshot.config.ConfigReadFailedException
import tiiehenry.android.app.snapshot.config.ConfigReadGate
import tiiehenry.android.app.snapshot.config.GroupConfig
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.PackageDirLayout
import tiiehenry.android.app.snapshot.archive.SharedApks
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.archive.ExtraItemNameException
import tiiehenry.android.app.snapshot.archive.ExtraItemPathRejectedException
import tiiehenry.android.app.snapshot.archive.MmkvApkDigestCache
import tiiehenry.android.app.snapshot.archive.PlannedSnapshotItem
import tiiehenry.android.app.snapshot.archive.dataItemDir
import tiiehenry.android.app.snapshot.archive.planSnapshotItems
import tiiehenry.android.app.snapshot.archive.prepareExtraItemCompression
import tiiehenry.android.app.snapshot.archive.requireExtraItemTarget
import tiiehenry.android.app.snapshot.archive.resolveSnapshotConfig
import kotlinx.coroutines.CancellationException
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPermission
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.ExclusiveOwnerLookup
import tiiehenry.android.app.snapshot.group.GroupMembershipResolver
import tiiehenry.android.app.snapshot.repository.AppDataRepository
import tiiehenry.android.app.snapshot.utils.ApksUtil
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType
import tiiehenry.android.snapshot.provider.filesystem.FileMd5
import tiiehenry.android.snapshot.task.ITaskHandler
import java.nio.file.Paths
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.io.IOException
import kotlin.io.path.absolutePathString

object ArchiveMaker {

    fun makeSnapshot(
        fileSystem: IFileSystem,
        appManager: IAppManager,
        archivedApp: ArchivedApp,
        appInfo: AppInfo,
        callback: ICompressCallback,
        groupConfig: GroupConfig,
        appConfig: AppConfig,
        archiveName: String? = null,
        checkCancelled: () -> Unit = {},
    ): SnapshotTasks {
        var pendingDir: String? = null
        try {
            ConfigReadGate.rejectIfUnreadable(groupConfig, appConfig)
            val rootPath = groupConfig.rootPath
            val packageDir = snapshotWritePackageDir(archivedApp.packageDir)
            val group = archivedApp.group
            if (snapshotWritePathMismatch(packageDir, rootPath, appInfo.packageName)) {
                Log.w(
                    "ArchiveMaker",
                    "write to card packageDir=$packageDir (not $rootPath/${appInfo.packageName})"
                )
            }

            if (fileSystem.fileType(packageDir) == IFileType.TYPE_NONE) {
                if (group.isExclusive) {
                    val lookup = GroupMembershipResolver.queryExclusiveOwners(
                        AppDataRepository.getInstance().groupList.value.orEmpty(),
                        appInfo.packageName,
                        group.userId,
                    )
                    val conflict = when (lookup) {
                        ExclusiveOwnerLookup.Unknown -> true
                        is ExclusiveOwnerLookup.Known -> {
                            val foreign = lookup.owners.any { it.id != group.id }
                            foreign || lookup.owners.size > 1
                        }
                    }
                    if (conflict) {
                        Log.w(
                            "ArchiveMaker",
                            "refuse mkdir for exclusive conflict: ${appInfo.packageName} in ${group.id}"
                        )
                        throw SnapshotPrepareException(
                            SnapshotPrepareReason.EXCLUSIVE_CONFLICT,
                            SnapshotApp.getInstance().getString(R.string.snapshot_exclusive_conflict, appInfo.packageName),
                        )
                    }
                }
                fileSystem.mkdirs(packageDir)
            }

            // 生成存档名称
            val name = archiveName ?: generateArchiveName()
            val finalDir = Paths.get(packageDir, name).absolutePathString()
            if (fileSystem.exists(finalDir)) throw IOException(finalDir)
            val archiveDir = Paths.get(packageDir, PackageDirLayout.newPendingName()).absolutePathString()
            if (!fileSystem.mkdirs(archiveDir)) throw IOException(archiveDir)
            pendingDir = archiveDir
            val effective = resolveSnapshotConfig(groupConfig, appConfig)
            val actionConfig = effective.action
            val compressAlgorithm = actionConfig.compressAlgorithm

            val compressLevel = actionConfig.compressLevel
            val tasks = LinkedHashMap<String, ITaskHandler>()
            val appInfoUnavailable = {
                SnapshotPrepareException(
                    SnapshotPrepareReason.APP_INFO_UNAVAILABLE,
                    SnapshotApp.getInstance().getString(R.string.snapshot_app_info_unavailable, appInfo.packageName),
                )
            }
            val applicationInfo = appInfo.getApplicationInfo(appManager) ?: throw appInfoUnavailable()
            val packageInfo = appInfo.getPackageInfo(appManager) ?: throw appInfoUnavailable()
            val compressor = fileSystem.compressor
            val algorithm = compressAlgorithm.ifEmpty {
                compressor.supportedAlgorithms().first()
            }
            val dataItems = mutableListOf<MetaDataItem>()
            val extraItemsMap = mutableMapOf<String, String>()

            val realCompressItems = mutableSetOf<String>()
            val installedApks = ApksUtil.installedApkPaths(applicationInfo)
            // Recorded even when the APK item is off: an APK-less snapshot still installs
            // the shared APK of the same content when the app is missing.
            val apkDigest = SharedApks.installedDigest(
                installedApks,
                fileKey = { apk ->
                    SharedApks.apkFileKey(apk, fileSystem.length(apk), fileSystem.getLastModifiedTime(apk))
                },
                md5 = fileSystem::md5,
                cache = MmkvApkDigestCache,
                checkCancelled = checkCancelled,
            )
            if (apkDigest == null) Log.w("ArchiveMaker", "cannot hash installed APKs of ${appInfo.packageName}")
            var stagedApk: StagedSharedApk? = null
            val handler =
                createMetaInfoTask(
                    fileSystem,
                    appInfo,
                    appManager,
                    packageInfo,
                    applicationInfo,
                    apkDigest,
                    realCompressItems,
                    extraItemsMap,
                    archiveDir,
                    beforeManifest = { stagedApk?.let { publishStagedSharedApk(fileSystem, it) } },
                )
            // 处理额外压缩项目。重名、会逃出存档目录的名称和允许域外的路径在压缩前失败。
            val enabledExtras = appConfig.extraItems.filter { it.isEnabled }
            prepareExtraItemCompression(
                archiveDir,
                enabledExtras.map { it.getName() },
                requireAllowedPath = { extraName ->
                    val path = enabledExtras.first { it.getName() == extraName }.getPath()
                    requireExtraItemTarget(extraName, path, appInfo.userId, appInfo.packageName, archiveDir)
                },
            ) { extraName ->
                val extraItem = enabledExtras.first { it.getName() == extraName }
                val path = extraItem.getPath()
                val excludes = extraItem.getExcludePatterns()

                if (fileSystem.fileType(path) != IFileType.TYPE_NONE) {
                    val extension = compressor.fileExtension(algorithm, extraName, path)
                    val fileName = "$extraName$extension"
                    val task = compressor.compress(
                        algorithm,
                        path,
                        Paths.get(archiveDir, fileName).absolutePathString(),
                        excludes,
                        arrayListOf(),
                        compressLevel,
                        createCompressCallback(
                            fileSystem,
                            callback,
                            dataItems,
                            algorithm,
                            compressLevel,
                            fileName,
                            extraName,
                            archiveDir,
                            sourceFile = fileSystem.fileType(path) == IFileType.TYPE_FILE
                        )
                    )
                    tasks[extraName] = task
                    extraItemsMap["$extraName.json"] = path
                }
            }

            val plan = planSnapshotItems(
                effective.items,
                effective.excludePatterns,
                sourceOf = { appInfo.dataItemDir(it) },
                exists = { fileSystem.fileType(it) != IFileType.TYPE_NONE },
            )
            for (planned in plan) {
                val item = planned.item
                when (planned) {
                    PlannedSnapshotItem.Apk -> {
                        val apkDataItemDir = SharedApks.dir(
                            archivedApp.packageDir,
                            packageInfo.longVersionCode
                        )
                        val apkPath = installedApks.firstOrNull()
                            ?: throw IOException("APK path unavailable: ${appInfo.packageName}")
                        val extension = compressor.fileExtension(algorithm, item, apkPath)
                        val size = ApksUtil.calculateInstalledApkSize(fileSystem, applicationInfo)
                        if (apkDigest == null) throw IOException("APK digest unavailable: $apkPath")
                        val id = SharedApks.stem(size, apkDigest)
                        val fileName = "$id$extension"
                        realCompressItems.add(item)
                        val savedApk = MetaInfoHelper.readSharedApkDataItem(
                            fileSystem,
                            MetaInfo().also { meta ->
                                meta.packageInfo = MetaPackageInfo().also {
                                    it.versionCode = packageInfo.longVersionCode
                                    it.size = size
                                    it.apkDigest = apkDigest
                                }
                            }, archivedApp.packageDir
                        )
                        // Reuse the payload the descriptor names, whatever extension this algorithm would write.
                        if (SharedApks.reusablePayloadName(
                                savedApk,
                                apkDataItemDir,
                                id,
                                payloadIsFile = { name ->
                                    fileSystem.fileType(Paths.get(apkDataItemDir, name).absolutePathString()) ==
                                        IFileType.TYPE_FILE
                                },
                                payloadLength = { name ->
                                    fileSystem.length(Paths.get(apkDataItemDir, name).absolutePathString())
                                },
                                payloadMd5 = { name ->
                                    val path = Paths.get(apkDataItemDir, name).absolutePathString()
                                    FileMd5.of(fileSystem, path) { checkCancelled(); false }
                                },
                            ) != null
                        ) {
                            continue
                        }
                        // Packed inside the pending snapshot and moved into apks/ only when the
                        // manifest is written, so a failed or cancelled snapshot leaves nothing there.
                        val stagingDir = Paths.get(archiveDir, APK_STAGING_DIR).absolutePathString()
                        if (!fileSystem.mkdirs(stagingDir)) throw IOException(stagingDir)
                        stagedApk = StagedSharedApk(
                            stagingDir, apkDataItemDir, fileName,
                            "$id${MetaInfoHelper.DATA_ITEM_FILE_EXTENSION}",
                            packageInfo.longVersionCode, id, size,
                        )
                        val compressLevel = 3// apk use static compress level 高level 压缩不了太多内存了
                        val apks = installedApks.toMutableList()
                        val task = compressor.compressMultiple(
                            algorithm,
                            apks,
                            Paths.get(stagingDir, fileName).absolutePathString(),
                            compressLevel,
                            createCompressCallback(
                                fileSystem,
                                callback,
                                dataItems,
                                algorithm,
                                compressLevel,
                                fileName,
                                id,
                                stagingDir
                            )
                        )
                        tasks[item] = task
                        realCompressItems.add(item)
                    }

                    is PlannedSnapshotItem.Directory -> {
                        val extension = compressor.fileExtension(algorithm, item, planned.source)
                        val fileName = "$item$extension"
                        val task = compressor.compress(
                            algorithm,
                            planned.source,
                            Paths.get(archiveDir, fileName).absolutePathString(),
                            ArrayList(planned.excludes),
                            arrayListOf(),
                            compressLevel,
                            createCompressCallback(
                                fileSystem,
                                callback,
                                dataItems,
                                algorithm,
                                compressLevel,
                                fileName,
                                item,
                                archiveDir
                            )
                        )
                        tasks[item] = task
                        realCompressItems.add(item)
                    }
                }
            }

            val uninstall = if (!groupConfig.isLocked(appInfo.packageName) && actionConfig.isUninstallArchived) {
                createUninstallAppTask(appInfo, appManager)
            } else {
                null
            }

            return SnapshotTasks(archiveDir, tasks, finalDir, stagedApk, meta = handler, uninstall = uninstall)
        } catch (e: Exception) {
            e.printStackTrace()
            pendingDir?.let { fileSystem.delete(it) }
            throw snapshotPrepareFailure(e)
        }
    }

    private fun snapshotPrepareFailure(e: Exception): Exception {
        val app = SnapshotApp.getInstance()
        return when (e) {
            is SnapshotPrepareException, is SnapshotCancelledException, is CancellationException -> e
            is ExtraItemPathRejectedException -> SnapshotPrepareException(
                SnapshotPrepareReason.EXTRA_ITEM_PATH,
                app.getString(R.string.extra_item_path_not_allowed, e.itemName, e.path),
                e,
            )
            is ExtraItemNameException -> SnapshotPrepareException(
                SnapshotPrepareReason.EXTRA_ITEM_NAME,
                app.getString(R.string.snapshot_extra_item_name_invalid, e.names),
                e,
            )
            is ConfigReadFailedException -> SnapshotPrepareException(
                SnapshotPrepareReason.OTHER,
                e.message ?: app.getString(R.string.snapshot_prepare_failed, e.javaClass.simpleName),
                e,
            )
            else -> SnapshotPrepareException(
                SnapshotPrepareReason.OTHER,
                app.getString(R.string.snapshot_prepare_failed, e.message ?: e.javaClass.simpleName),
                e,
            )
        }
    }

    private fun createMetaInfoTask(
        fileSystem: IFileSystem,
        appInfo: AppInfo,
        appManager: IAppManager,
        packageInfo: PackageInfo,
        applicationInfo: ApplicationInfo,
        apkDigest: String?,
        compressItems: Set<String>,
        extraItemsMap: Map<String, String>,
        archiveDir: String,
        beforeManifest: () -> Unit,
    ): ITaskHandler {
        val makeTime = System.currentTimeMillis()
        return localTask("meta-info") {
            // 这里只创建meta-info.json
            val metaPackageInfo = MetaPackageInfo(
                appInfo.loadLabel(appManager) ?: appInfo.packageName,
                appInfo.packageName,
                packageInfo.longVersionCode,
                packageInfo.versionName,
                packageInfo.firstInstallTime,
                applicationInfo.flags,
                packageInfo.lastUpdateTime,
                ApksUtil.calculateInstalledApkSize(appInfo.fs, applicationInfo)
            )
            metaPackageInfo.apkDigest = apkDigest
            val logReadFailure = { what: String, e: Exception ->
                Log.e("SnapShotMaker", "$what read failed for ${appInfo.packageName}", e)
            }
            val permissions = readPermissionsForSnapshot({ logReadFailure("permissions", it) }) {
                appManager.getPermissions(appInfo.packageName, appInfo.userId)
                    .filterNotNull()
                    .map { MetaPermission.fromAppPermission(it) }
            }
            val dataItems = compressItems.map { "${it}.json" }
            val ssaid = readSsaidForSnapshot(
                readUid = { appManager.getPackageUid(appInfo.packageName, appInfo.userId) },
                onError = { logReadFailure("ssaid", it) },
            ) { uid ->
                appManager.getPackageSsaidAsUser(appInfo.packageName, uid, appInfo.userId)
            }
            val metaInfo = MetaInfo(
                metaPackageInfo,
                appInfo.userId,
                ssaid.value,
                dataItems,
                extraItemsMap,
                permissions,
                makeTime,
                false
            )
            metaInfo.ssaidState = ssaid.state
            metaInfo.permissionsState = if (permissions != null) {
                MetaInfoHelper.SIDE_STATE_SAVED
            } else {
                MetaInfoHelper.SIDE_STATE_READ_FAILED
            }

            beforeManifest()
            // 分别保存 meta-info.json（使用 compressItems）、permissions.json 和各个 data-item.json
            MetaInfoHelper.writePendingMetaInfo(fileSystem, metaInfo, archiveDir)
            if (permissions != null) {
                MetaInfoHelper.writePermissions(fileSystem, permissions, archiveDir)
            }
            true
        }
    }

    private fun generateArchiveName(): String {
        val dateFormat = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.getDefault())
        return dateFormat.format(Date())
    }

    private fun createCompressCallback(
        fileSystem: IFileSystem,
        callback: ICompressCallback,
        dataItems: MutableList<MetaDataItem>,
        algorithm: String,
        compressLevel: Int,
        fileName: String,
        itemType: String,
        archiveDir: String,
        sourceFile: Boolean = false
    ): ICompressCallback {
        return object : ICompressCallback.Stub() {
            var startTime = 0L
            override fun onStart() {
                startTime = System.currentTimeMillis()
                callback.onStart()
            }

            override fun onProgress(
                bytesWritten: Long,
                bytesPerS: Long
            ) {
                callback.onProgress(bytesWritten, bytesPerS)
            }

            override fun onDone(
                originSize: Long,
                targetSize: Long,
                md5: String
            ) {
                callback.onDone(originSize, targetSize, md5)
                val endTime = System.currentTimeMillis()
                val dataItem = MetaDataItem(
                    algorithm,
                    itemType,
                    fileName,
                    originSize,
                    targetSize,
                    md5,
                    endTime - startTime,
                    System.currentTimeMillis(),
                    compressLevel
                )
                dataItem.isSourceFile = sourceFile
                dataItems.add(dataItem)
                MetaInfoHelper.saveDataItem(fileSystem, dataItem, archiveDir)
            }

            override fun onError(code: Int, msg: String?) {
                callback.onError(code, msg)
            }
        }
    }

    private fun createUninstallAppTask(
        appInfo: AppInfo,
        appManager: IAppManager
    ): ITaskHandler = localTask("uninstall-app") {
        appManager.uninstallApk(appInfo.packageName, appInfo.userId).also { success ->
            if (!success) Log.e("SnapShotMaker", "Uninstall app failed: ${appInfo.packageName}")
        }
    }

}

/**
 * 快照落盘目录以当前卡片 [ArchivedApp.packageDir] 为准，
 * 禁止用 `group.rootPath + packageName` 重算（多组同包时会写到另一组）。
 */
internal fun snapshotWritePackageDir(cardPackageDir: String): String = cardPackageDir

internal data class SsaidSnapshot(val value: String, val state: String)

/**
 * An unresolved or thrown uid lookup, or a thrown read, records
 * [MetaInfoHelper.SIDE_STATE_READ_FAILED], so a failure is never stored as "the app has no
 * SSAID" and never read with a wrong uid. Null or empty from a successful read is
 * [MetaInfoHelper.SIDE_STATE_NONE]. Some ROMs cannot read SSAID at all, so failures are a
 * warning on the snapshot, not a failed snapshot (AS-03.1).
 */
internal fun readSsaidForSnapshot(
    readUid: () -> Int,
    onError: (Exception) -> Unit,
    read: (uid: Int) -> String?,
): SsaidSnapshot {
    val uid = try {
        readUid()
    } catch (e: Exception) {
        onError(e)
        return SsaidSnapshot("", MetaInfoHelper.SIDE_STATE_READ_FAILED)
    }
    if (uid < 0) {
        onError(IllegalStateException("uid unavailable"))
        return SsaidSnapshot("", MetaInfoHelper.SIDE_STATE_READ_FAILED)
    }
    val value = try {
        read(uid)
    } catch (e: Exception) {
        onError(e)
        return SsaidSnapshot("", MetaInfoHelper.SIDE_STATE_READ_FAILED)
    }
    return if (value.isNullOrEmpty()) {
        SsaidSnapshot("", MetaInfoHelper.SIDE_STATE_NONE)
    } else {
        SsaidSnapshot(value, MetaInfoHelper.SIDE_STATE_SAVED)
    }
}

/** Null on failure; an empty list is a successful read of an app with no recorded permissions. */
internal fun <T> readPermissionsForSnapshot(onError: (Exception) -> Unit, read: () -> List<T>): List<T>? =
    try {
        read()
    } catch (e: Exception) {
        onError(e)
        null
    }

/** User-visible backup warnings recorded in a pending manifest. */
internal fun snapshotWarnings(meta: MetaInfo): List<SnapshotWarning> = buildList {
    if (meta.ssaidState == MetaInfoHelper.SIDE_STATE_READ_FAILED) add(SnapshotWarning.SSAID_READ_FAILED)
    if (meta.permissionsState == MetaInfoHelper.SIDE_STATE_READ_FAILED) add(SnapshotWarning.PERMISSIONS_READ_FAILED)
}

enum class SnapshotWarning { SSAID_READ_FAILED, PERMISSIONS_READ_FAILED, UNINSTALL_FAILED }

/**
 * Post-publication actions of a snapshot. The snapshot is already on disk, so neither a
 * cancel request nor a failed [uninstall] turns it into a failed snapshot.
 */
internal fun afterSnapshotPublished(uninstall: (() -> Boolean)?): List<SnapshotWarning> {
    if (uninstall == null) return emptyList()
    val uninstalled = try { uninstall() } catch (_: Exception) { false }
    return if (uninstalled) emptyList() else listOf(SnapshotWarning.UNINSTALL_FAILED)
}

internal fun snapshotWritePathMismatch(
    cardPackageDir: String,
    groupRootPath: String,
    packageName: String,
): Boolean {
    val reconstructed = Paths.get(groupRootPath, packageName).normalize().toString()
    val card = Paths.get(cardPackageDir).normalize().toString()
    return reconstructed != card
}
