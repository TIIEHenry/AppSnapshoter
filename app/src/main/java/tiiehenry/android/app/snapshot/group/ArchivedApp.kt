package tiiehenry.android.app.snapshot.group

import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.PackageDirLayout
import tiiehenry.android.app.snapshot.archive.SnapshotManifests
import tiiehenry.android.app.snapshot.archive.bean.MetaDataItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.utils.AppStatusHelper
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType
import java.nio.file.Paths
import java.util.Collections
import kotlin.io.path.absolutePathString

data class ArchivedApp(val group: SnapGroup, val packageDir: String, val iconFile: String) {

    lateinit var appInfo: AppInfo

    fun hasAppInfo(): Boolean = this::appInfo.isInitialized

    @Volatile
    private var archivesSnapshot: Map<String, ArchiveItem> = emptyMap()

    /**
     * 已发布的存档快照（按目录列出顺序），发布后不再修改；[loadArchives] 读完一轮后整体替换引用。
     * 读者直接遍历，不加锁，也不会看到重载中途的半空表。
     */
    val archives: Map<String, ArchiveItem> get() = archivesSnapshot

    /** 串行化 [loadArchives] 与 [replaceArchives]；[completeArchiveNames] 只在锁内读写。读者不取。 */
    private val loadLock = Any()
    private val completeArchiveNames = mutableSetOf<String>()

    /** False until every archive name from the last directory listing was read or intentionally skipped. */
    @Volatile
    var archivesComplete: Boolean = false
        internal set

    val latestArchive: ArchiveItem?
        get() = archivesSnapshot.values.maxByOrNull { it.metaInfo.makeTime }

    private fun publishArchives(next: LinkedHashMap<String, ArchiveItem>) {
        archivesSnapshot = Collections.unmodifiableMap(next)
    }

    /** JVM 测试用：直接发布一份存档表。 */
    internal fun replaceArchives(next: Map<String, ArchiveItem>) {
        synchronized(loadLock) {
            completeArchiveNames.retainAll(next.keys)
            publishArchives(LinkedHashMap(next))
        }
    }

    fun loadArchives(
        fs: IFileSystem,
        appManager: IAppManager,
        reload: Boolean
    ): Map<String, ArchiveItem> = synchronized(loadLock) {
        val listed = try {
            fs.listDirOrNull(packageDir)
        } catch (e: Exception) {
            archivesComplete = false
            throw e
        }
        if (listed == null) {
            archivesComplete = false
            return archivesSnapshot
        }
        val archiveNames = listed.filter(PackageDirLayout::mayBeSnapshot)
        val archives = if (reload) LinkedHashMap<String, ArchiveItem>() else LinkedHashMap(archivesSnapshot)
        if (reload) {
            completeArchiveNames.clear()
        }
        GroupLog.i("SnapedApp", "Loading archives: $archiveNames")
        var failed = false
        var unreadable = false
        for (archiveName in archiveNames) {
            if (!reload && archiveName in completeArchiveNames) continue
            val archiveDir = Paths.get(packageDir, archiveName).absolutePathString()
            try {
                when (fs.fileType(archiveDir)) {
                    IFileType.TYPE_DIR -> Unit
                    IFileType.TYPE_FILE, IFileType.TYPE_SYMLINK -> continue
                    else -> {
                        unreadable = true
                        continue
                    }
                }
                val jsonFile = committedManifestPath(fs, archiveDir)
                if (jsonFile == null) {
                    GroupLog.e("SnapedApp", "No committed meta info in $archiveDir")
                    continue
                }
                val metaInfo = metaReader(fs, jsonFile)
                if (metaInfo == null) {
                    GroupLog.e("SnapedApp", "Failed to parse meta info: $jsonFile")
                    failed = true
                    archives.remove(archiveName)
                    completeArchiveNames.remove(archiveName)
                    continue
                }
                if (!manifestMatchesPackageDir(metaInfo, packageDir)) {
                    GroupLog.w(
                        "SnapedApp",
                        "Archive $archiveName package=${metaInfo.packageInfo?.packageName} " +
                            "differs from directory ${packageNameOfDir(packageDir)}, skipped"
                    )
                    failed = true
                    archives.remove(archiveName)
                    completeArchiveNames.remove(archiveName)
                    continue
                }
                if (metaInfo.userId != group.userId) {
                    GroupLog.w(
                        "SnapedApp",
                        "Archive $archiveName userId=${metaInfo.userId} differs from group userId=${group.userId}"
                    )
                }
                val packageInfo = metaInfo.packageInfo
                val archiveAppInfo = AppInfo(
                    fs,
                    appManager,
                    packageNameOfDir(packageDir),
                    group.userId,
                    packageInfo.versionName,
                    packageInfo.versionCode
                )
                archiveAppInfo.archiveLabel = packageInfo.label
                archiveAppInfo.archiveIconFile = iconFile
                val dataItems = dataItemsReader(fs, metaInfo.dataItems, archiveDir)
                val extraItems = readExtraItems(fs, metaInfo.extraItems, archiveDir)
                val archiveItem = ArchiveItem(
                    metaInfo,
                    archiveAppInfo,
                    archiveName,
                    archiveDir,
                    dataItems,
                    extraItems
                )
                archives[archiveName] = archiveItem
                completeArchiveNames.add(archiveName)
            } catch (e: Exception) {
                e.printStackTrace()
                failed = true
                archives.remove(archiveName)
                completeArchiveNames.remove(archiveName)
            }
        }
        if (unreadable) {
            archivesComplete = false
            return archivesSnapshot
        }
        publishArchives(archives)
        archivesComplete = !failed
        if (!this::appInfo.isInitialized) {
            latestArchive?.let {
                appInfo = it.appInfo
            }
        }
        archivesSnapshot
    }

    private fun readExtraItems(
        fs: IFileSystem,
        raw: Map<*, *>?,
        archiveDir: String
    ): Map<MetaDataItem, String> {
        if (raw.isNullOrEmpty()) return emptyMap()
        val parsed = LinkedHashMap<MetaDataItem, String>()
        for ((key, value) in raw) {
            if (key !is String || value !is String) continue
            try {
                parsed[extraItemReader(fs, key, archiveDir)] = value
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        return parsed
    }

    /** Last published [AppRuntimeState]; reading it never calls the Root service. */
    @Volatile
    var runtime: AppRuntimeState = AppRuntimeState.UNRESOLVED
        private set

    /** Queries the Root service and publishes the result. Blocks on IPC: call off the main thread. */
    fun refreshRuntime(): AppRuntimeState = AppStatusHelper.resolveRuntime(this).also { runtime = it }

    /** JVM 测试用：直接发布一份运行状态。 */
    internal fun replaceRuntime(state: AppRuntimeState) {
        runtime = state
    }

    companion object {
        /**
         * The package directory name is the only trusted package name. meta-info.json lives on
         * shared storage and can be rewritten by a sync peer or another app.
         */
        fun packageNameOfDir(packageDir: String): String = Paths.get(packageDir).fileName.toString()

        /**
         * `meta-info.json`, or the backup [SnapshotManifests] leaves when a manifest update was
         * interrupted between its two renames; read-only here, the sweep puts it back.
         */
        internal fun committedManifestPath(fs: IFileSystem, archiveDir: String): String? =
            listOf(MetaInfoHelper.META_INFO_FILE_NAME, SnapshotManifests.BACKUP_NAME)
                .map { Paths.get(archiveDir, it).absolutePathString() }
                .firstOrNull { fs.fileType(it) == IFileType.TYPE_FILE }

        fun manifestMatchesPackageDir(metaInfo: MetaInfo, packageDir: String): Boolean =
            metaInfo.packageInfo?.packageName == packageNameOfDir(packageDir)

        internal var metaReader: (IFileSystem, String) -> MetaInfo? = { fs, path ->
            MetaInfoHelper.read(fs, path)
        }
        internal var dataItemsReader: (IFileSystem, List<String>?, String) -> List<MetaDataItem> =
            { fs, names, dir ->
                if (names.isNullOrEmpty()) emptyList() else MetaInfoHelper.readDataItems(fs, names, dir)
            }
        internal var extraItemReader: (IFileSystem, String, String) -> MetaDataItem = { fs, name, dir ->
            MetaInfoHelper.readDataItem(fs, name, dir)
        }

        internal fun resetArchiveReaders() {
            metaReader = { fs, path -> MetaInfoHelper.read(fs, path) }
            dataItemsReader = { fs, names, dir ->
                if (names.isNullOrEmpty()) emptyList() else MetaInfoHelper.readDataItems(fs, names, dir)
            }
            extraItemReader = { fs, name, dir -> MetaInfoHelper.readDataItem(fs, name, dir) }
        }
    }
}
