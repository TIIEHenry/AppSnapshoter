package tiiehenry.android.app.snapshot

import android.app.Application
import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.tencent.mmkv.MMKV
import com.topjohnwu.superuser.Shell
import tiiehenry.android.app.snapshot.config.GroupLocalStorage
import tiiehenry.android.app.snapshot.archive.restore.ExtractScratchSweeper
import tiiehenry.android.app.snapshot.external.ExternalRuntime
import tiiehenry.android.app.snapshot.repository.AppDataRepository
import tiiehenry.android.app.snapshot.utils.AppShell
import tiiehenry.android.app.snapshot.utils.AppStatusHelper
import tiiehenry.android.app.snapshot.utils.AppSuspendTracker
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.provider.Providers
import tiiehenry.android.snapshot.provider.appmanager.ProvidersImpl

import java.io.File

class SnapshotApp : Application() {

    lateinit var globalRootPath: String

    lateinit var mmkv: MMKV
        private set

    lateinit var shotViewModel: SnapshotViewModel
        private set

    private lateinit var _providers: Providers

    /** 判断 root 与绑定 Root 服务的唯一入口；界面重试也走它。 */
    lateinit var rootSession: RootSession
        private set

    val fileSystem: IFileSystem get() = _providers.fileSystem
    val appManager: IAppManager get() = _providers.appManager
    val packageManager: tiiehenry.android.snapshot.app.IPackageManager get() = _providers.packageManager
    val permissionManager: tiiehenry.android.snapshot.app.IPermissionManager get() = _providers.permissionManager

    override fun onCreate() {
        super.onCreate()
        instance = this

        globalRootPath =
            File(Environment.getExternalStorageDirectory(), "Android/snapshot").absolutePath
        // 初始化MMKV
        MMKV.initialize(this)
        mmkv = MMKV.defaultMMKV()
        GroupLocalStorage.purgeDiscarded()

        AppShell.initMainShell(this)

        // 初始化全局ViewModel
        shotViewModel = SnapshotViewModel()

        // 初始化 Providers（统一管理 Service 和 Provider）
        _providers = ProvidersImpl(this)

        val orphanedSuspensions = AppSuspendTracker.pendingEntries()
        val mainHandler = Handler(Looper.getMainLooper())
        rootSession = RootSession(
            isRoot = {
                val isRoot = Shell.getShell().isRoot
                Log.i("SnapShotApp", "isRoot $isRoot")
                isRoot
            },
            bindRootService = { mainHandler.post { _providers.bindRootService() } },
            waitForConnection = { _providers.waitForConnection() },
            afterConnection = { recoverUnlessBusy(orphanedSuspensions) },
        )
        rootSession.checkInBackground()
        ExternalRuntime.refresh(this)
    }

    /**
     * 占住全局批处理锁再解冻遗留挂起、清掉中断的恢复留下的解压暂存目录，避免和刚开始的快照或恢复交错；
     * 被占用时返回 false，等下一次 root 检查重试。暂存目录删不掉不算失败，下一次恢复同一应用前还会再清。
     */
    private fun recoverUnlessBusy(entries: List<Pair<String, Int>>): Boolean {
        val guard = AppDataRepository.getInstance().packageOpGuard
        if (!guard.tryBeginGlobalBatch()) return false
        try {
            if (entries.isNotEmpty()) AppStatusHelper.recoverOrphanedSuspensions(entries)
            try {
                ExtractScratchSweeper.sweepAll(fileSystem)
            } catch (e: Exception) {
                Log.w("SnapShotApp", "extraction scratch sweep failed", e)
            }
        } finally {
            guard.endGlobalBatch()
        }
        return true
    }

    /**
     * 获取 Providers 实例
     */
    fun getProviders(): Providers = _providers

    companion object {
        private lateinit var instance: SnapshotApp

        @JvmStatic
        fun getInstance(): SnapshotApp {
            return instance
        }

        @JvmStatic
        fun getContext(): Context {
            return instance.applicationContext
        }

        @JvmStatic
        fun getViewModel(): SnapshotViewModel {
            return instance.shotViewModel
        }
    }
}
