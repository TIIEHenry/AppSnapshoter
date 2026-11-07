package tiiehenry.android.snapshot.provider.appmanager

import android.content.Context
import android.util.Log
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.provider.Providers
import tiiehenry.android.snapshot.provider.RootConnectionListener
import tiiehenry.android.snapshot.provider.filesystem.FileSystemProviderImpl
import tiiehenry.android.snapshot.provider.service.RootServiceBindings
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 统一的 Provider 管理实现类
 * 持有两个 Root 服务的连接（同一套 `RootServiceBinding` 规则），并提供 IAppManager 和 IFileSystem 的访问
 */
class ProvidersImpl(
    context: Context
) : Providers {

    private val context = context.applicationContext
    private val listeners = CopyOnWriteArrayList<RootConnectionListener>()

    // Main thread only.
    private var notifiedConnected = false

    private val rootService = RootServiceBindings.snapshot(this.context) { connectionChanged() }
    private val fileService = RootServiceBindings.fileSystem(this.context) { connectionChanged() }

    private val appManagerProvider by lazy { AppManagerImpl(this.context, rootService) }
    private val fileSystemProvider by lazy { FileSystemProviderImpl(this.context, rootService, fileService) }

    override fun bindRootService() {
        rootService.requestBind()
        fileService.requestBind()
    }

    @Throws(Exception::class)
    override fun getAppManager(): IAppManager {
        return appManagerProvider
    }

    @Throws(Exception::class)
    override fun getPackageManager(): tiiehenry.android.snapshot.app.IPackageManager {
        return appManagerProvider
    }

    @Throws(Exception::class)
    override fun getPermissionManager(): tiiehenry.android.snapshot.app.IPermissionManager {
        return appManagerProvider
    }

    @Throws(Exception::class)
    override fun getFileSystem(): IFileSystem {
        return fileSystemProvider.provide()
    }

    override fun waitForConnection(): Boolean {
        return try {
            rootService.await()
            fileService.await()
            true
        } catch (e: Exception) {
            Log.w(TAG, "root services not connected", e)
            false
        }
    }

    override fun isRootServiceConnected(): Boolean = rootService.isConnected() && fileService.isConnected()

    override fun addRootConnectionListener(listener: RootConnectionListener) {
        listeners.addIfAbsent(listener)
    }

    override fun removeRootConnectionListener(listener: RootConnectionListener) {
        listeners.remove(listener)
    }

    private fun connectionChanged() {
        val connected = isRootServiceConnected()
        if (connected == notifiedConnected) return
        notifiedConnected = connected
        listeners.forEach { it.onRootConnectionChanged(connected) }
    }

    private companion object {
        const val TAG = "ProvidersImpl"
    }
}
