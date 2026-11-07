package tiiehenry.android.snapshot.provider.service.handler

import tiiehenry.android.snapshot.provider.appmanager.util.LogHelper
import tiiehenry.android.snapshot.provider.root.RootArgv
import tiiehenry.android.snapshot.provider.root.RootCommand

/** 应用启动器。`am` 没有 moveTaskToFront 子命令，已在运行的应用也经 `am start` 启动。 */
internal class AppLauncher {

    fun launchApp(packageName: String, userId: Int): Boolean {
        val result = try {
            RootCommand.run(RootArgv.amStartLauncher(userId, packageName), 30)
        } catch (e: Exception) {
            throw IllegalStateException("Failed to launch app: $packageName: ${e.message}")
        }
        if (!result.isSuccess) {
            LogHelper.e(
                "SnapshotRootService",
                "launchApp",
                "am start failed for $packageName, exit ${result.code}: ${result.output}"
            )
        }
        return result.isSuccess
    }
}
