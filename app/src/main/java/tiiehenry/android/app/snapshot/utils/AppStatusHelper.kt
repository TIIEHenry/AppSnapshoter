package tiiehenry.android.app.snapshot.utils

import android.util.Log
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.group.AppRuntimeState
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.main.launch.group.item.PackageStatus
import tiiehenry.android.snapshot.app.IAppManager

/**
 * 应用状态帮助类
 * 负责判断应用的安装状态、运行状态、版本状态等
 */
object AppStatusHelper {

    private const val TAG = "AppStatusHelper"

    /**
     * 经 Root 服务查安装状态、已安装版本、运行状态，并在查到时刷新 [AppInfo.label] 的系统名称。
     * 会发 IPC，只在后台线程调用；界面读 [ArchivedApp.runtime]。
     */
    fun resolveRuntime(item: ArchivedApp): AppRuntimeState {
        if (!item.hasAppInfo()) return AppRuntimeState(InstallState.NOT_INSTALLED)
        val info = item.appInfo
        val state = installState(info.appManager, info.packageName, info.userId)
        info.refreshLabel(state)
        if (state != InstallState.INSTALLED) return AppRuntimeState(state)
        val version = runCatching {
            info.appManager.getPackageInfo(info.packageName, 0, info.userId)?.longVersionCode
        }.getOrNull()
        val running = runCatching { info.appManager.isPackageRunning(info.packageName, info.userId) }
            .getOrDefault(false)
        return AppRuntimeState(state, version, running)
    }

    /** [ArchivedApp.refreshRuntime] for each app in turn; call off the main thread. */
    fun refreshRuntimes(apps: Collection<ArchivedApp>): List<AppRuntimeState> = apps.map { it.refreshRuntime() }

    /** 格子角标，只读已发布的 [ArchivedApp.runtime] 和最新存档，不发 IPC。 */
    fun packageStatusOf(item: ArchivedApp): PackageStatus {
        val runtime = item.runtime
        return when (runtime.installState) {
            InstallState.NOT_INSTALLED -> PackageStatus.NOT_INSTALLED
            InstallState.UNKNOWN -> PackageStatus.UNKNOWN
            InstallState.INSTALLED -> resolvePackageStatus(
                true,
                runtime.installedVersionCode,
                item.latestArchive?.metaInfo?.packageInfo?.versionCode,
            )
        }
    }

    /** 只有存档版本严格高于已安装版本才可更新；读不到已安装版本时不提示。 */
    internal fun resolvePackageStatus(
        isInstalled: Boolean,
        installedVersion: Long?,
        latestArchiveVersion: Long?,
    ): PackageStatus = when {
        !isInstalled -> PackageStatus.NOT_INSTALLED
        installedVersion != null && latestArchiveVersion != null && latestArchiveVersion > installedVersion ->
            PackageStatus.CAN_UPDATE
        else -> PackageStatus.INSTALLED
    }

    /** 查不到（Root 服务未连接、调用失败）时为 [InstallState.UNKNOWN]。会发 IPC，只在后台线程调用。 */
    fun installState(appManager: IAppManager, packageName: String, userId: Int): InstallState =
        installStateOf { appManager.isInstalled(packageName, userId) }

    /**
     * 启动应用
     * @param packageName 包名
     * @param userId 用户ID
     * @return 是否启动成功
     */
    fun launchApp(packageName: String, userId: Int): Boolean {
        return try {
            val appManager = SnapshotApp.getInstance().appManager
            appManager.launchApp(packageName, userId)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 快照前准备：仅挂起应用（不做 forceStop，避免部分机型/银行包在强停后 APK 路径短暂不可读）。
     * @return 挂起是否成功
     */
    fun preparePackageForSnapshot(packageName: String, userId: Int): Boolean {
        val appManager = SnapshotApp.getInstance().appManager
        if (installState(appManager, packageName, userId) != InstallState.INSTALLED) {
            Log.w(TAG, "preparePackageForSnapshot skipped, not installed or unknown: $packageName user=$userId")
            return false
        }

        val suspendOk = runCatching { appManager.suspendPackage(packageName, userId) }
            .getOrDefault(false)
        if (suspendOk) {
            AppSuspendTracker.markSuspended(packageName, userId)
        } else {
            Log.w(TAG, "suspendPackage failed: $packageName user=$userId")
        }
        return suspendOk
    }

    /**
     * 快照结束后恢复挂起状态。
     * @return 解冻是否成功；若本流程未挂起该包则返回 true
     */
    fun releasePackageAfterSnapshot(packageName: String, userId: Int): Boolean {
        if (!AppSuspendTracker.isTracked(packageName, userId)) {
            return true
        }

        val appManager = SnapshotApp.getInstance().appManager
        if (installState(appManager, packageName, userId) == InstallState.NOT_INSTALLED) {
            AppSuspendTracker.markReleased(packageName, userId)
            return true
        }

        val unsuspendOk = runCatching { appManager.unsuspendPackage(packageName, userId) }
            .getOrDefault(false)
        if (unsuspendOk) {
            AppSuspendTracker.markReleased(packageName, userId)
        } else {
            Log.e(TAG, "unsuspendPackage failed: $packageName user=$userId")
        }
        return unsuspendOk
    }

    /**
     * 兜底解冻上次异常退出时遗留的挂起记录。[entries] 应在进程启动时取得：之后再读会混进本进程正在快照的包。
     */
    fun recoverOrphanedSuspensions(
        entries: List<Pair<String, Int>> = AppSuspendTracker.pendingEntries(),
    ): Int {
        var recovered = 0
        for ((packageName, userId) in entries) {
            if (releasePackageAfterSnapshot(packageName, userId)) {
                recovered++
            }
        }
        if (recovered > 0) {
            Log.i(TAG, "Recovered $recovered orphaned suspended package(s)")
        }
        return recovered
    }
}

enum class InstallState { INSTALLED, NOT_INSTALLED, UNKNOWN }

internal inline fun installStateOf(query: () -> Boolean): InstallState = try {
    if (query()) InstallState.INSTALLED else InstallState.NOT_INSTALLED
} catch (e: Exception) {
    InstallState.UNKNOWN
}

/** 分组批量恢复的「未安装」范围只收确认未安装的应用。 */
internal val InstallState.countsAsInstalledForRestoreScope: Boolean
    get() = this != InstallState.NOT_INSTALLED

internal enum class GridClickAction { LAUNCH, RESTORE_LATEST, REPORT_UNKNOWN }

/** 单击存档页格子：确认未安装才恢复最新快照。 */
internal fun gridClickAction(state: InstallState): GridClickAction = when (state) {
    InstallState.INSTALLED -> GridClickAction.LAUNCH
    InstallState.NOT_INSTALLED -> GridClickAction.RESTORE_LATEST
    InstallState.UNKNOWN -> GridClickAction.REPORT_UNKNOWN
}

/**
 * [AppSuspendTracker] keeps one flag per package, not a count. Unsuspending after the package
 * op is released could undo the suspension of the next task that just took the op, so
 * [release] runs first and [endOp] runs even when it throws.
 */
internal suspend fun releaseSuspensionThenEndOp(release: suspend () -> Unit, endOp: () -> Unit) {
    try {
        release()
    } finally {
        endOp()
    }
}
