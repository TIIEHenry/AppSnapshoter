package tiiehenry.android.app.snapshot.repository

import android.content.Context
import tiiehenry.android.snapshot.app.IAppManager
import tiiehenry.android.snapshot.file.IFileSystem

/**
 * [AppDataRepository] 非挂起入口取得 Root 依赖的唯一形式：只持有取依赖的函数，不持有已解析的实例。
 * 构造它不解析 Providers，所以门面可以在主线程构造；[resolve] 只能在仓库作用域（IO 线程）的 try 内调用，
 * `FileSystemProviderImpl.provide()` 需要重连时拒绝主线程，并可能抛错。
 */
class RootDeps(
    private val context: Context,
    private val fileSystem: () -> IFileSystem,
    private val appManager: () -> IAppManager,
) {
    fun resolve(): Resolved = Resolved(context, fileSystem(), appManager())

    data class Resolved(
        val context: Context,
        val fileSystem: IFileSystem,
        val appManager: IAppManager,
    )
}
