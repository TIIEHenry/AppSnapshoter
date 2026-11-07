package tiiehenry.android.app.snapshot.archive.make

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.util.Log
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.config.AppConfig
import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.app.snapshot.config.GroupConfig
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.SharedApks
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.archive.ExtraItemPathRejectedException
import tiiehenry.android.app.snapshot.archive.prepareExtraItemCompression
import tiiehenry.android.app.snapshot.archive.requireExtraItemTarget
import tiiehenry.android.app.snapshot.main.launch.exception.ArchiveFailedException
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPermission
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.GroupMembershipResolver
import tiiehenry.android.app.snapshot.repository.AppDataRepository
import tiiehenry.android.app.snapshot.utils.ApksUtil
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.file.ICompressCallback
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.CompressState
import tiiehenry.android.snapshot.fs.IFileType
import tiiehenry.android.snapshot.task.ITaskHandler
import java.nio.file.Paths
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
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
        archiveName: String? = null
    ): SnapshotTasks? {
        var pendingDir: String? = null
        try {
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
                    val owners = GroupMembershipResolver.findExclusiveOwners(
                        AppDataRepository.getInstance().groupList.value.orEmpty(),
                        appInfo.packageName,
                        group.userId,
                    )
                    val foreign = owners.any { it.id != group.id }
                    if (foreign || owners.size > 1) {
                        Log.w(
                            "ArchiveMaker",
                            "refuse mkdir for exclusive conflict: ${appInfo.packageName} in ${group.id}"
                        )
                        return null
                    }
                }
                fileSystem.mkdirs(packageDir)
            }

            // 生成存档名称
            val name = archiveName ?: generateArchiveName()
            val finalDir = Paths.get(packageDir, name).absolutePathString()
            if (fileSystem.exists(finalDir)) throw IOException(finalDir)
            val archiveDir = Paths.get(packageDir, ".snapshot-${UUID.randomUUID()}.pending").absolutePathString()
            if (!fileSystem.mkdirs(archiveDir)) throw IOException(archiveDir)
            pendingDir = archiveDir
            val shotConfig = if (appConfig.shotConfig.enabled) {
                appConfig.shotConfig
            } else {
                groupConfig.shotConfig
            }
            val actionConfig = if (appConfig.actionConfig.enabled) {
                appConfig.actionConfig
            } else {
                groupConfig.actionConfig
            }
            val excludeConfig = if (appConfig.shotConfig.enabled) {
                appConfig.excludeConfig
            } else {
                groupConfig.excludeConfig
            }
            // 获取要压缩的项目
            val compressItems = shotConfig.items
            val compressAlgorithm = actionConfig.compressAlgorithm

            val compressLevel = actionConfig.compressLevel
            val tasks = LinkedHashMap<String, ITaskHandler>()
            val applicationInfo =
                appInfo.getApplicationInfo(appManager) ?: throw IllegalStateException(
                    "ApplicationInfo is null"
                )
            val packageInfo = appInfo.getPackageInfo(appManager) ?: throw IllegalStateException(
                "PackageInfo is null"
            )
            val compressor = fileSystem.compressor
            val algorithm = compressAlgorithm.ifEmpty {
                compressor.supportedAlgorithms().first()
            }
            val dataItems = mutableListOf<MetaDataItem>()
            val extraItemsMap = mutableMapOf<String, String>()

            // 获取排除模式映射（优先使用应用配置，否则使用组配置）
            val excludePatternsMap = excludeConfig.getItemExcludePatternsMap()

            val realCompressItems = mutableSetOf<String>()
            val installedApks = ApksUtil.installedApkPaths(applicationInfo)
            // Recorded even when the APK item is off: an APK-less snapshot still installs
            // the shared APK of the same content when the app is missing.
            val apkDigest = SharedApks.contentDigest(installedApks.map { apk ->
                try { fileSystem.md5(apk) } catch (_: Exception) { null }
            })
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
            tasks["meta-info"] = handler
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

            for (item in compressItems) {
                when (item) {
                    CompressItems.COMPRESS_ITEM_APK -> {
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
                        val filePath = Paths.get(apkDataItemDir, fileName).absolutePathString()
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
                        if (SharedApks.payloadReusable(
                                savedApk,
                                fileSystem.fileType(filePath) == IFileType.TYPE_FILE,
                                { fileSystem.length(filePath) },
                                { fileSystem.md5(filePath) },
                            )) {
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

                    CompressItems.COMPRESS_ITEM_DATA -> {
                        val dataPath = appInfo.getPackageDataDir()
                        if (fileSystem.fileType(dataPath) != IFileType.TYPE_NONE) {
                            val extension = compressor.fileExtension(algorithm, item, dataPath)
                            val fileName = "data$extension"
                            val excludes = excludePatternsMap[CompressItems.COMPRESS_ITEM_DATA]
                                ?: arrayListOf()
                            val task = compressor.compress(
                                algorithm,
                                dataPath,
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
                                    item,
                                    archiveDir
                                )
                            )
                            tasks[item] = task
                            realCompressItems.add(item)
                        }
                    }

                    CompressItems.COMPRESS_ITEM_USER -> {
                        val userPath = appInfo.getUserDir()
                        if (fileSystem.fileType(userPath) != IFileType.TYPE_NONE) {
                            val extension = compressor.fileExtension(algorithm, item, userPath)
                            val fileName = "user$extension"
                            val excludes = excludePatternsMap[CompressItems.COMPRESS_ITEM_USER]
                                ?: arrayListOf()
                            val task = compressor.compress(
                                algorithm,
                                userPath,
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
                                    item,
                                    archiveDir
                                )
                            )
                            tasks[item] = task
                            realCompressItems.add(item)
                        }
                    }

                    CompressItems.COMPRESS_ITEM_USER_DE -> {
                        val userDePath = appInfo.getUserDeDir()
                        if (fileSystem.fileType(userDePath) != IFileType.TYPE_NONE) {
                            val extension =
                                compressor.fileExtension(algorithm, item, userDePath)
                            val fileName = "user_de$extension"
                            val excludes = excludePatternsMap[CompressItems.COMPRESS_ITEM_USER_DE]
                                ?: arrayListOf()
                            val task = compressor.compress(
                                algorithm,
                                userDePath,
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
                                    item,
                                    archiveDir
                                )
                            )
                            tasks[item] = task
                            realCompressItems.add(item)
                        }
                    }

                    CompressItems.COMPRESS_ITEM_OBB -> {
                        val obbPath = appInfo.getPackageObbDir()
                        if (fileSystem.fileType(obbPath) != IFileType.TYPE_NONE) {
                            val extension = compressor.fileExtension(algorithm, item, obbPath)
                            val fileName = "obb$extension"
                            val excludes =
                                excludePatternsMap[CompressItems.COMPRESS_ITEM_OBB] ?: arrayListOf()
                            val task = compressor.compress(
                                algorithm,
                                obbPath,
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
                                    item,
                                    archiveDir
                                )
                            )
                            tasks[item] = task
                            realCompressItems.add(item)
                        }
                    }

                    CompressItems.COMPRESS_ITEM_MEDIA -> {
                        val externalDataPath = appInfo.getPackageMediaDir()
                        if (fileSystem.fileType(externalDataPath) != IFileType.TYPE_NONE) {
                            val extension =
                                compressor.fileExtension(algorithm, item, externalDataPath)
                            val fileName = "media$extension"
                            val excludes = excludePatternsMap[CompressItems.COMPRESS_ITEM_MEDIA]
                                ?: arrayListOf()
                            val task = compressor.compress(
                                algorithm,
                                externalDataPath,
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
                                    item,
                                    archiveDir
                                )
                            )
                            tasks[item] = task
                            realCompressItems.add(item)
                        }
                    }
                }
            }

            if (!groupConfig.isLocked(appInfo.packageName) && actionConfig.isUninstallArchived) {
                val uninstallTask = createUninstallAppTask(appInfo, appManager)
                tasks["uninstall-app"] = uninstallTask
            }

            return SnapshotTasks(archiveDir, tasks, finalDir, stagedApk)
        } catch (e: Exception) {
            e.printStackTrace()
            pendingDir?.let { fileSystem.delete(it) }
            if (e is ExtraItemPathRejectedException) {
                throw ArchiveFailedException(
                    SnapshotApp.getInstance().getString(R.string.extra_item_path_not_allowed, e.itemName, e.path)
                )
            }
            return null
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
    ): ITaskHandler.Stub {
        val makeTime = System.currentTimeMillis()
        val handler = object : ITaskHandler.Stub() {
            var state = CompressState.COMPRESS_STATE_NONE
            var isCancel = AtomicBoolean(false)
            override fun id(): String {
                return "meta-info"
            }

            override fun state(): Int {
                return state
            }

            override fun start() {
                state = CompressState.COMPRESS_STATE_RUNNING
                try {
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
                    state = CompressState.COMPRESS_STATE_COMPLETE
                } catch (e: Exception) {
                    e.printStackTrace()
                    Log.e("SnapShotMaker", "MetaInfo task error: ${e.message}", e)
                    state = CompressState.COMPRESS_STATE_ERROR
                }
            }

            override fun cancel() {
                isCancel.set(true)
            }
        }
        return handler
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

            override fun onError(msg: String?) {
                callback.onError(msg)
            }
        }
    }

    private fun createUninstallAppTask(
        appInfo: AppInfo,
        appManager: IAppManager
    ): ITaskHandler.Stub {
        val handler = object : ITaskHandler.Stub() {
            var state = CompressState.COMPRESS_STATE_NONE
            var isCancel = AtomicBoolean(false)

            override fun id(): String {
                return "uninstall-app"
            }

            override fun state(): Int {
                return state
            }

            override fun start() {
                state = CompressState.COMPRESS_STATE_RUNNING
                try {
                    // 执行卸载操作
                    val success = appManager.uninstallApk(appInfo.packageName, appInfo.userId)
                    if (success) {
                        state = CompressState.COMPRESS_STATE_COMPLETE
                    } else {
                        Log.e(
                            "SnapShotMaker",
                            "Uninstall app failed: ${appInfo.packageName}"
                        )
                        state = CompressState.COMPRESS_STATE_ERROR
                    }
                } catch (e: Exception) {
                    e.printStackTrace()
                    Log.e("SnapShotMaker", "Uninstall app error: ${e.message}", e)
                    state = CompressState.COMPRESS_STATE_ERROR
                }
            }

            override fun cancel() {
                isCancel.set(true)
            }
        }
        return handler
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

internal enum class SnapshotWarning { SSAID_READ_FAILED, PERMISSIONS_READ_FAILED, UNINSTALL_FAILED }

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
