package tiiehenry.android.snapshot.provider.service.handler

import android.os.RemoteException
import tiiehenry.android.snapshot.provider.root.RootArgv
import tiiehenry.android.snapshot.provider.root.RootCommand

/**
 * 应用启动器 - 负责启动应用，支持 moveTaskToFront 和 am start
 */
class AppLauncher(
    private val processManager: ProcessManager
) {

    fun launchApp(packageName: String, userId: Int): Boolean {
        return try {
            val isRunning = processManager.isPackageRunning(packageName, userId)
            if (isRunning) {
                val dumpsysResult = RootCommand.run(RootArgv.dumpsysActivityTasks(), 30)
                val lines = dumpsysResult.output.lines()
                var taskId: Int? = null
                var pendingTaskId: Int? = null
                var pendingUserId: Int? = null
                for (line in lines) {
                    val taskHashMatch = Regex("\\* Task\\{[^}]* #(\\d+)").find(line)
                    val taskIdFieldMatch = Regex("\\btaskId=(\\d+)").find(line)
                    val newTaskId = (taskHashMatch?.groupValues?.get(1)
                        ?: taskIdFieldMatch?.groupValues?.get(1))?.toIntOrNull()
                    if (newTaskId != null) {
                        pendingTaskId = newTaskId
                        pendingUserId = null
                        Regex("\\buserId=(\\d+)").find(line)?.groupValues?.get(1)?.toIntOrNull()
                            ?.let {
                                pendingUserId = it
                            }
                    }
                    if (pendingUserId == null) {
                        Regex("\\buserId=(\\d+)").find(line)?.groupValues?.get(1)?.toIntOrNull()
                            ?.let {
                                pendingUserId = it
                            }
                    }
                    if (line.contains(packageName) &&
                        (line.contains("baseActivity=") || line.contains("realActivity=") ||
                                line.contains("origActivity=") || line.contains("cmp=$packageName"))
                    ) {
                        if (pendingTaskId != null && pendingUserId == userId) {
                            taskId = pendingTaskId
                            break
                        }
                    }
                }
                if (taskId != null) {
                    val moveResult = RootCommand.run(RootArgv.amMoveTaskToFront(taskId), 30)
                    if (moveResult.isSuccess) return true
                }
            }

            RootCommand.run(RootArgv.amStartLauncher(userId, packageName), 30).isSuccess
        } catch (e: Exception) {
            throw RemoteException("Failed to launch app: $packageName: ${e.message}")
        }
    }
}
