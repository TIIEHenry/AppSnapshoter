package tiiehenry.android.snapshot.provider.service

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ipc.RootService
import com.topjohnwu.superuser.nio.FileSystemManager
import tiiehenry.android.snapshot.provider.filesystem.root.fsm.FileSystemManagerRootService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** libsu wiring for [RootServiceBinding]: bind and unbind on the main thread, callbacks on one shared thread. */
internal object RootServiceBindings {
    private const val TAG = "RootServiceBinding"

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val callbacks by lazy {
        Executors.newSingleThreadExecutor { task -> Thread(task, "root-service-callbacks").apply { isDaemon = true } }
    }

    /** Both services run in the one root process libsu launches, so they share one launcher. */
    @Volatile private var launcher: RootProcessLauncher<Shell.Task>? = null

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
        val launcher = launcher(context)
        return RootServiceBinding(
            name = name,
            asInterface = asInterface,
            bind = { connection ->
                // Same as RootService.bind, but keeps the launch task so a hung launch can be rerun.
                if (Shell.isAppGrantedRoot() != false) {
                    RootService.bindOrTask(intent, callbacks, connection)?.let(launcher::launch)
                }
            },
            unbind = { connection -> RootService.unbind(connection) },
            postToMain = { task -> main.post(task) },
            onMainThread = { Looper.myLooper() == Looper.getMainLooper() },
            onConnectionChanged = onConnectionChanged,
            recover = { launcher.restart() },
            log = { message -> Log.i(TAG, "$name: $message") },
        )
    }

    @Synchronized
    private fun launcher(context: Context): RootProcessLauncher<Shell.Task> = launcher ?: run {
        // libsu names the root process "<package>:root:<userId>".
        val processName = "${context.packageName}:root:${Process.myUid() / 100_000}"
        RootProcessLauncher<Shell.Task>(
            execute = { task, restart -> Shell.EXECUTOR.execute { runLaunch(task, restart, processName) } },
            log = { message -> Log.i(TAG, message) },
        ).also { launcher = it }
    }

    private fun runLaunch(task: Shell.Task, restart: Boolean, processName: String) {
        try {
            val shell = Shell.getShell()
            if (!shell.isRoot) return
            if (restart) {
                // A launched process that never called back would otherwise answer a second time.
                shell.newJob().add("pids=\$(pidof '$processName') && kill -9 \$pids").exec()
            }
            shell.execTask(task)
        } catch (error: Exception) {
            Log.w(TAG, "Root process launch failed (restart=$restart)", error)
        }
    }
}

/**
 * Keeps the last root process launch task libsu handed out and reruns it on [restart].
 *
 * libsu marks the root process as en route when it launches one and clears the mark only when that
 * process broadcasts back. If the process dies first, every later bind is queued behind the mark and
 * no process is launched again; there is no public API to clear it. Rerunning the task starts a
 * process whose broadcast clears the mark and serves every queued bind, so one restart is enough for
 * both services and restarts within [restartIntervalMillis] of the last one are skipped.
 */
internal class RootProcessLauncher<T : Any>(
    private val execute: (task: T, restart: Boolean) -> Unit,
    private val restartIntervalMillis: Long = RESTART_INTERVAL_MILLIS,
    private val nanoTime: () -> Long = System::nanoTime,
    private val log: (String) -> Unit = {},
) {
    private val lock = Any()
    private var task: T? = null
    private var lastRestartNanos: Long? = null

    fun launch(task: T) {
        synchronized(lock) { this.task = task }
        execute(task, false)
    }

    /** Returns whether a restart was started. */
    fun restart(): Boolean {
        val current = synchronized(lock) {
            val current = task
            val now = nanoTime()
            val last = lastRestartNanos
            when {
                current == null -> null.also { log("no root process launch to rerun") }
                last != null && now - last < TimeUnit.MILLISECONDS.toNanos(restartIntervalMillis) ->
                    null.also { log("root process restarted ${TimeUnit.NANOSECONDS.toMillis(now - last)} ms ago, skipped") }
                else -> current.also { lastRestartNanos = now }
            }
        } ?: return false
        log("restarting root process")
        execute(current, true)
        return true
    }

    companion object {
        /** Shorter than [RootServiceBinding.BIND_TIMEOUT_MILLIS], so every timeout of one binding can restart. */
        const val RESTART_INTERVAL_MILLIS = 10_000L
    }
}
