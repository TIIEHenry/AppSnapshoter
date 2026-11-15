package tiiehenry.android.app.snapshot.group

import android.content.Context
import android.content.pm.PackageInfo
import android.util.Log
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.config.GroupConfig
import tiiehenry.android.app.snapshot.utils.AppIconUtils
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType
import android.os.ParcelFileDescriptor
import java.nio.file.Paths
import java.util.Collections
import kotlin.io.path.absolutePathString

data class SnapGroup(
    val id: String,
) {
    val TAG = "SnapGroup"
    val config by lazy { GroupConfig(id) }
    val mmkv by lazy { config.mmkv }

    var name: String
        get() {
            val configName = config.groupConfigData.name
            if (!configName.isNullOrEmpty()) {
                return configName
            }
            val pathName = Paths.get(path).fileName?.toString()
            if (!pathName.isNullOrEmpty()) {
                return pathName
            }
            return id
        }
        set(value) {
            config.groupConfigData.name = value
        }

    /** JVM tests set these so load and index paths do not open MMKV. */
    internal var detachedPath: String? = null
    internal var detachedUserId: Int? = null
    internal var detachedExclusive: Boolean? = null

    var userId: Int
        get() = detachedUserId ?: config.groupConfigData.userId
        set(value) {
            detachedUserId = null
            config.groupConfigData.userId = value
        }

    var path: String
        get() = detachedPath ?: config.rootPath
        set(value) {
            detachedPath = null
            config.rootPath = value
        }

    var isCollapsed: Boolean
        get() {
            return mmkv.decodeBool("isCollapsed", false)
        }
        set(value) {
            mmkv.encode("isCollapsed", value)
        }

    val membershipMode: GroupMembershipMode
        get() = config.membershipMode

    val isExclusive: Boolean
        get() = detachedExclusive ?: config.isExclusive

    @Volatile
    private var appsSnapshot: List<ArchivedApp> = emptyList()

    /**
     * 最近一次分组目录扫描是否完整成功。未扫描或失败时为 false：
     * 这时 [apps] 为空不代表空分组，独占归属按未知处理。
     */
    @Volatile
    var appsScanSucceeded: Boolean = false
        internal set

    /** 扫描成功且成员表为空。设置页只对这种分组显示「升级为分组集」。 */
    val isEmptyShell: Boolean
        get() = appsScanSucceeded && apps.isEmpty()

    /**
     * 已发布的成员快照，发布后不再修改；重载和删除都整体替换引用。读者直接遍历，不加锁；
     * 要在多处读到同一份成员时先取一次局部变量，两次读 [apps] 可能拿到不同快照。
     */
    val apps: List<ArchivedApp> get() = appsSnapshot

    /**
     * 只给加载方串行。整轮扫描持有它，所以并发的第二次 [loadApps] 会停在 BLOCKED；
     * 不拿已发布的 [apps] 快照当监视器，读者不用等 Root IPC。
     */
    private val writeLock = Any()

    private fun publishApps(next: List<ArchivedApp>) {
        appsSnapshot = Collections.unmodifiableList(ArrayList(next))
    }

    /** 删除成员后的本地更新，不等下一次重载。 */
    fun removeApp(item: ArchivedApp) {
        synchronized(writeLock) {
            val current = appsSnapshot
            val index = current.indexOf(item)
            if (index < 0) return
            publishApps(current.filterIndexed { i, _ -> i != index })
        }
    }

    /** JVM 测试用：直接发布一份成员。 */
    internal fun replaceApps(next: List<ArchivedApp>) {
        synchronized(writeLock) { publishApps(next) }
    }

    private fun ensureNoMedia(fs: IFileSystem) {
        val nomediaPath = Paths.get(path, ".nomedia").absolutePathString()
        if (!fs.exists(nomediaPath)) {
            try {
                fs.openFile(
                    nomediaPath,
                    ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_WRITE_ONLY
                ).use { pfd ->
                    ParcelFileDescriptor.AutoCloseOutputStream(pfd).close()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to create .nomedia: ${e.message}")
            }
        }
    }

    fun loadApps(
        context: Context, fs: IFileSystem, appManager: IAppManager, reload: Boolean
    ): List<ArchivedApp> {
        synchronized(writeLock) {
            val apps = appsSnapshot
            if (!reload && apps.isNotEmpty() && apps.all { it.archivesComplete }) {
                return apps
            }
            if (!reload && apps.isNotEmpty()) {
                for (app in apps) {
                    if (app.archivesComplete) continue
                    try {
                        app.loadArchives(fs, appManager, false)
                    } catch (e: Exception) {
                        e.printStackTrace()
                        app.archivesComplete = false
                    }
                }
                return apps
            }
            // 创建 .nomedia 文件，防止图库扫描图标文件
            ensureNoMedia(fs)
            val names = try {
                fs.listDirOrNull(path)
            } catch (e: Exception) {
                appsScanSucceeded = false
                throw e
            }
            if (names == null) {
                appsScanSucceeded = false
                return apps
            }
            val loaded = mutableListOf<ArchivedApp>()
            GroupLog.i(TAG, "files: $names")
            for (pkgName in names) {
                if (pkgName.startsWith(".") || !pkgName.contains(".")) {
                    //ignore dir likes .stfolder
                    continue
                }
                val packageDir = Paths.get(path, pkgName).absolutePathString()
                val fileType = try {
                    fs.fileType(packageDir)
                } catch (e: Exception) {
                    appsScanSucceeded = false
                    throw e
                }
                if (fileType == IFileType.TYPE_OTHER || fileType == IFileType.TYPE_NONE) {
                    appsScanSucceeded = false
                    return apps
                }
                if (fileType == IFileType.TYPE_DIR) {
                    val iconFile = Paths.get(path, "$pkgName.png").absolutePathString()
                    val iconExists = fs.exists(iconFile)
                    GroupLog.d(
                        TAG,
                        "Creating SnapedApp for $pkgName, iconFile: $iconFile, exists: $iconExists"
                    )
                    // 如果图标文件不存在，尝试从系统加载并保存
                    if (!iconExists) {
                        try {
                            AppIconUtils.loadAndSaveAppIcon(
                                fs,
                                appManager,
                                pkgName,
                                userId,
                                iconFile
                            )
                        } catch (e: Exception) {
                            GroupLog.e(TAG, "Failed to load and save icon for $pkgName: ${e.message}", e)
                        }
                    }
                    val app = ArchivedApp(this, packageDir, iconFile)
                    try {
                        app.loadArchives(fs, appManager, false)
                    } catch (e: Exception) {
                        e.printStackTrace()
                        app.archivesComplete = false
                    }
                    try {
                        val packageInfo = appManager.getPackageInfo(pkgName, 0, userId)
                        val latestAppInfo = app.latestArchive?.appInfo
                        val newAppInfo = if (packageInfo != null) {
                            installedAppInfo(packageInfo)
                        } else {
                            AppInfo(
                                fs = fs,
                                appManager = appManager,
                                packageName = pkgName,
                                userId = userId,
                                versionName = latestAppInfo?.versionName,
                                versionCode = latestAppInfo?.versionCode ?: 0,
                            )
                        }
                        newAppInfo.archiveLabel = latestAppInfo?.archiveLabel
                        // 先设置存档图标文件路径，再赋值给 app.appInfo
                        newAppInfo.archiveIconFile = iconFile
                        GroupLog.d(TAG, "Setting archiveIconFile for $pkgName: $iconFile")
                        app.appInfo = newAppInfo
                        app.refreshRuntime()
                        loaded.add(app)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
            publishApps(loaded)
            appsScanSucceeded = true
            return appsSnapshot
        }
    }

    companion object {
        internal var installedAppInfo: (PackageInfo) -> AppInfo = { AppInfo.from(it) }

        internal fun resetInstalledAppInfo() {
            installedAppInfo = { AppInfo.from(it) }
        }
    }
}
