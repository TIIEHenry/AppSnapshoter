package tiiehenry.android.snapshot.provider.service

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.topjohnwu.superuser.ipc.RootService
import com.topjohnwu.superuser.nio.FileSystemManager
import tiiehenry.android.snapshot.provider.filesystem.root.fsm.FileSystemManagerRootService
import java.util.concurrent.Executors

/** libsu wiring for [RootServiceBinding]: bind and unbind on the main thread, callbacks on one shared thread. */
internal object RootServiceBindings {
    private const val TAG = "RootServiceBinding"

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val callbacks by lazy {
        Executors.newSingleThreadExecutor { task -> Thread(task, "root-service-callbacks").apply { isDaemon = true } }
    }

    fun snapshot(context: Context, onConnectionChanged: (Boolean) -> Unit): RootServiceBinding<ISnapShotRootService> =
        create(context, SnapshotRootService::class.java, onConnectionChanged) { ISnapShotRootService.Stub.asInterface(it) }

    fun fileSystem(context: Context, onConnectionChanged: (Boolean) -> Unit): RootServiceBinding<FileSystemManager> =
        create(context, FileSystemManagerRootService::class.java, onConnectionChanged) { FileSystemManager.getRemote(it) }

    private fun <T : Any> create(
        context: Context,
        service: Class<out RootService>,
        onConnectionChanged: (Boolean) -> Unit,
        asInterface: (IBinder) -> T,
    ): RootServiceBinding<T> {
        val intent = Intent(context.applicationContext, service)
        val name = service.simpleName
        return RootServiceBinding(
            name = name,
            asInterface = asInterface,
            bind = { connection -> RootService.bind(intent, callbacks, connection) },
            unbind = { connection -> RootService.unbind(connection) },
            postToMain = { task -> main.post(task) },
            onMainThread = { Looper.myLooper() == Looper.getMainLooper() },
            onConnectionChanged = onConnectionChanged,
            log = { message -> Log.i(TAG, "$name: $message") },
        )
    }
}
