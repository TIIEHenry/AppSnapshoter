package tiiehenry.android.snapshot.provider.filesystem

import android.content.Context
import com.topjohnwu.superuser.nio.FileSystemManager
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.provider.FileSystemProvider
import tiiehenry.android.snapshot.provider.service.ISnapShotRootService
import tiiehenry.android.snapshot.provider.service.RootServiceBinding

internal class FileSystemProviderImpl(
    context: Context,
    private val rootService: RootServiceBinding<ISnapShotRootService>,
    private val fileService: RootServiceBinding<FileSystemManager>,
) : FileSystemProvider(context) {

    // Previously created domain objects may retain this wrapper. Resolve each
    // service lazily so they also recover after the underlying Binder dies.
    private val fileSystem by lazy { FileSystemImpl(rootService::await, fileService::await, context) }

    override fun onInstall() = fileService.requestBind()

    override fun provide(): IFileSystem {
        rootService.await()
        fileService.await()
        return fileSystem
    }
}
