package tiiehenry.android.snapshot.provider.service.handler

import android.app.ActivityManagerHidden
import tiiehenry.android.snapshot.provider.appmanager.util.LogHelper
import tiiehenry.android.snapshot.provider.root.CommandResult
import tiiehenry.android.snapshot.provider.root.RootArgv
import tiiehenry.android.snapshot.provider.root.RootCommand

/**
 * 进程管理器 - 负责 force-stop、clear data、suspend/unsuspend
 */
internal class ProcessManager(
    private val mActivityManagerHidden: ActivityManagerHidden
) {

    fun forceStopPackage(packageName: String, userId: Int): Boolean =
        runPackageCommand("forceStopPackage", packageName, 30) {
            RootArgv.amForceStop(userId, packageName)
        }

    fun clearAppData(packageName: String, userId: Int): Boolean =
        runPackageCommand("clearAppData", packageName, 60) {
            RootArgv.pmClear(userId, packageName)
        }

    fun suspendPackage(packageName: String, userId: Int): Boolean =
        runPackageCommand(
            "suspendPackage",
            packageName,
            30,
            accept = { it.isSuccess && RootArgv.suspendConfirmed(it.output, packageName) }
        ) {
            RootArgv.pmSuspend(userId, packageName)
        }

    fun unsuspendPackage(packageName: String, userId: Int): Boolean =
        runPackageCommand("unsuspendPackage", packageName, 30) {
            RootArgv.pmUnsuspend(userId, packageName)
        }

    private fun runPackageCommand(
        method: String,
        packageName: String,
        timeoutSeconds: Long,
        accept: (CommandResult) -> Boolean = { it.isSuccess },
        argv: () -> List<String>
    ): Boolean {
        return try {
            val result = RootCommand.run(argv(), timeoutSeconds)
            if (accept(result)) {
                LogHelper.i("SnapshotRootService", method, "Succeeded for package: $packageName")
                true
            } else {
                LogHelper.e(
                    "SnapshotRootService",
                    method,
                    "Failed for package: $packageName, exit ${result.code}: ${result.output}"
                )
                false
            }
        } catch (e: Exception) {
            LogHelper.e("SnapshotRootService", method, "Error: ${e.message}")
            false
        }
    }

    fun isPackageRunning(packageName: String, userId: Int): Boolean {
        return try {
            val runningProcesses = mActivityManagerHidden.getRunningAppProcesses()
            runningProcesses?.any { process ->
                val processUserId = process.uid / 100000
                processUserId == userId && (
                    process.processName == packageName ||
                        process.processName.startsWith("$packageName:")
                    )
            } ?: false
        } catch (e: Exception) {
            throw IllegalStateException("Failed to check if package is running: $packageName: ${e.message}")
        }
    }
}
