package tiiehenry.android.snapshot.provider.service.handler

import android.content.Context
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import nota.android.io.NativeFileSystem
import tiiehenry.android.compress.zstd.TarJNI
import tiiehenry.android.snapshot.fs.IFileType
import tiiehenry.android.snapshot.provider.appmanager.util.LogHelper
import tiiehenry.android.snapshot.provider.appmanager.util.PathHelper
import tiiehenry.android.snapshot.provider.filesystem.FsKind
import tiiehenry.android.snapshot.provider.filesystem.FsStatus
import tiiehenry.android.snapshot.provider.filesystem.LinkOps
import tiiehenry.android.snapshot.provider.filesystem.LinkSafeFiles
import tiiehenry.android.snapshot.provider.filesystem.rootTreeSize
import tiiehenry.android.snapshot.provider.root.RootArgv
import tiiehenry.android.snapshot.provider.root.RootCommand
import tiiehenry.android.snapshot.provider.root.SecurityContexts
import tiiehenry.android.snapshot.provider.root.ShellArgs
import tiiehenry.android.snapshot.provider.service.bean.StatFsResult
import tiiehenry.android.snapshot.fs.CompressErrorCode
import tiiehenry.android.snapshot.fs.TarExtractResult
import tiiehenry.android.snapshot.provider.filesystem.TAR_PARENT_ENV
import tiiehenry.android.snapshot.provider.filesystem.resolveExtractedTarCli
import tiiehenry.android.snapshot.provider.filesystem.tarCliCommand
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest

internal class FileSystemHandler(private val context: Context) {
    companion object {
        private const val SELINUX_XATTR = "security.selinux"
        const val TAR_REJECTED = -2
        const val TAR_STOPPED = -3
    }

    private val tarProcesses = TarProcesses()
    private val linkSafe = LinkSafeFiles(AndroidLinkOps())
    private val tarIoPaths by lazy { TarIoPaths(context.cacheDir, ::lstatKind) }
    private val extractTargets = RootExtractTargets()
    private val archiveSources = RootArchiveSources()

    // ==================== 通用工具方法 ====================

    private fun writeToParcel(context: Context, block: (Parcel) -> Unit): ParcelFileDescriptor {
        val parcel = Parcel.obtain()
        parcel.setDataPosition(0)
        block(parcel)
        val tmpFile = File.createTempFile(
            PathHelper.TMP_PARCEL_PREFIX,
            PathHelper.TMP_SUFFIX,
            context.cacheDir
        )
        tmpFile.delete()
        tmpFile.createNewFile()
        tmpFile.writeBytes(parcel.marshall())
        val pfd = ParcelFileDescriptor.open(tmpFile, ParcelFileDescriptor.MODE_READ_WRITE)
        tmpFile.delete()
        parcel.recycle()
        return pfd
    }

    private fun readFromParcel(pfd: ParcelFileDescriptor, block: (Parcel) -> Unit) {
        val stream = ParcelFileDescriptor.AutoCloseInputStream(pfd)
        val bytes = stream.readBytes()
        val parcel = Parcel.obtain()
        parcel.unmarshall(bytes, 0, bytes.size)
        parcel.setDataPosition(0)
        block(parcel)
        parcel.recycle()
    }

    // ==================== 文件系统方法 ====================

    fun readStatFs(path: String): StatFsResult {
        val statFs = StatFs(path)
        return StatFsResult(statFs.availableBytes, statFs.totalBytes)
    }

    fun readText(path: String): ParcelFileDescriptor {
        return writeToParcel(context) { parcel ->
            parcel.writeString(runCatching { File(path).readText() }.getOrNull() ?: "")
        }
    }

    fun writeText(path: String, pfd: ParcelFileDescriptor): Boolean {
        return try {
            var text = ""
            readFromParcel(pfd) { parcel -> parcel.readString()?.also { text = it } }
            val wrote = linkSafe.writeText(path, text)
            if (wrote) {
                LogHelper.i("FileSystemHandler", "writeText", "Successfully wrote text to $path")
            } else {
                LogHelper.e("FileSystemHandler", "writeText", "Failed to write text to $path")
            }
            wrote
        } catch (e: Exception) {
            LogHelper.e(
                "FileSystemHandler",
                "writeText",
                "Failed to write text to $path: ${e.message}"
            )
            false
        }
    }

    fun calculateTreeSize(path: String): Long =
        rootTreeSize(path, NativeFileSystem::calculateTreeSize)

    /**
     * @return tar's exit code, -1 when tar could not run, [TAR_REJECTED] when the arguments are
     * refused, [TAR_STOPPED] when [stopTar] ended it or ran before it started.
     */
    fun callTarCli(
        pipeFile: String?,
        stdOut: String,
        stdErr: String,
        argv: Array<String>
    ): Int {
        try {
            TarArgvValidator.require(argv)
            TarArgvValidator.extractTarget(argv)?.let(extractTargets::require)
            TarArgvValidator.createMembers(argv).forEach(archiveSources::require)
            tarIoPaths.requireOutput(stdOut)
            tarIoPaths.requireOutput(stdErr)
            if (!pipeFile.isNullOrEmpty()) tarIoPaths.requireInput(pipeFile)
        } catch (e: IllegalArgumentException) {
            LogHelper.e("FileSystemHandler", "callTarCli", "Rejected: ${e.message}")
            return TAR_REJECTED
        }
        val executable = resolveTarCli() ?: return -1
        // Open the caller's paths directly. A FIFO read end closed by cancel
        // then fails tar's write, so this call returns while tar is still running.
        val outAnchor = openPipeAnchor(stdOut)
        val errAnchor = openPipeAnchor(stdErr)
        var process: Process? = null
        var finished = false
        return try {
            process = ProcessBuilder(tarCliCommand(executable, argv))
                .redirectInput(tarInputRedirect(pipeFile))
                .redirectOutput(ProcessBuilder.Redirect.to(File(stdOut)))
                .redirectError(ProcessBuilder.Redirect.to(File(stdErr)))
                .also { it.environment()[TAR_PARENT_ENV] = Os.getpid().toString() }
                .start()
            closeAnchor(outAnchor)
            closeAnchor(errAnchor)
            if (!tarProcesses.register(stdOut, process)) return TAR_STOPPED
            val exitCode = process.waitFor()
            finished = true
            if (tarProcesses.unregister(stdOut)) TAR_STOPPED else exitCode
        } catch (error: Exception) {
            LogHelper.e("FileSystemHandler", "callTarCli", "Failed to run tar: ${error.message}")
            -1
        } finally {
            closeAnchor(outAnchor)
            closeAnchor(errAnchor)
            if (!finished) {
                process?.destroy()
                tarProcesses.unregister(stdOut)
            }
        }
    }

    fun stopTar(stdOut: String) {
        LogHelper.i("FileSystemHandler", "stopTar", stdOut)
        tarProcesses.stop(stdOut)
    }

    private fun resolveTarCli(): String? {
        val path = resolveExtractedTarCli(context.applicationInfo.nativeLibraryDir)
        if (path == null) {
            LogHelper.e(
                "FileSystemHandler",
                "resolveTarCli",
                "libtar-cli.so is not an extracted executable"
            )
            return null
        }
        TarJNI.bindExecutable(path)
        return path
    }

    private fun lstatKind(path: String): TarIoKind {
        val mode = try {
            Os.lstat(path).st_mode
        } catch (e: ErrnoException) {
            if (e.errno == OsConstants.ENOENT) return TarIoKind.MISSING
            throw IllegalArgumentException("lstat $path: ${e.message}")
        }
        return when (mode and OsConstants.S_IFMT) {
            OsConstants.S_IFIFO -> TarIoKind.FIFO
            OsConstants.S_IFREG -> TarIoKind.REGULAR
            else -> TarIoKind.OTHER
        }
    }

    private fun isFifo(path: String): Boolean {
        return try {
            val stat = Os.lstat(path)
            stat.st_mode and OsConstants.S_IFMT == OsConstants.S_IFIFO
        } catch (_: ErrnoException) {
            false
        }
    }

    /** Holds a FIFO open so the following O_WRONLY open cannot block. */
    private fun openPipeAnchor(path: String): FileDescriptor? {
        if (!isFifo(path)) return null
        return Os.open(
            path,
            OsConstants.O_RDWR or OsConstants.O_NONBLOCK or OsConstants.O_CLOEXEC,
            0
        )
    }

    private fun closeAnchor(anchor: FileDescriptor?) {
        if (anchor == null || !anchor.valid()) return
        runCatching { Os.close(anchor) }
    }

    private fun tarInputRedirect(pipeFile: String?): ProcessBuilder.Redirect {
        val path = if (pipeFile.isNullOrEmpty()) "/dev/null" else pipeFile
        return ProcessBuilder.Redirect.from(File(path))
    }

    fun mkdirs(path: String): Boolean {
        return runCatching {
            val file = File(path)
            if (file.exists().not()) file.mkdirs() else true
        }.getOrNull() ?: false
    }

    fun exists(path: String): Boolean {
        return runCatching { File(path).exists() }.getOrNull() ?: false
    }

    fun fileType(path: String): Int {
        val file = File(path)
        return when {
            !file.exists() -> IFileType.TYPE_NONE
            file.isDirectory -> IFileType.TYPE_DIR
            file.isFile -> IFileType.TYPE_FILE
            else -> IFileType.TYPE_OTHER
        }
    }

    fun deleteRecursively(path: String): Boolean = linkSafe.deleteRecursively(path)

    fun copyRecursively(source: String, target: String, overwrite: Boolean): Boolean =
        linkSafe.copyRecursively(source, target, overwrite)

    fun getLastModifiedTime(path: String): Long {
        return runCatching { File(path).lastModified() }.getOrNull() ?: 0L
    }

    fun setLastModifiedTime(path: String, time: Long): Boolean {
        return runCatching { File(path).setLastModified(time) }.getOrNull() ?: false
    }

    fun getUid(path: String): Int {
        return runCatching {
            val stat = Os.lstat(path)
            stat.st_uid
        }.getOrNull() ?: -1
    }

    fun setUid(path: String, uid: Int): Boolean = linkSafe.setUid(path, uid)

    fun getGid(path: String): Int {
        return runCatching {
            val stat = Os.lstat(path)
            stat.st_gid
        }.getOrNull() ?: -1
    }

    fun setGid(path: String, gid: Int): Boolean = linkSafe.setGid(path, gid)

    /** @return empty on success, otherwise the reason. */
    fun chownRecursive(path: String, uid: Int, gid: Int): String {
        val error = try {
            val argv = RootArgv.chown(uid, gid, path)
            val result = try {
                RootCommand.run(argv, 300)
            } catch (e: IOException) {
                LogHelper.w("FileSystemHandler", "chownRecursive", "chown unavailable, using lchown walk: ${e.message}")
                null
            }
            when {
                result == null -> linkSafe.chownRecursive(path, uid, gid)
                result.isSuccess -> ""
                else -> "chown $path exit ${result.code}: ${result.output}"
            }
        } catch (e: Exception) {
            "chown $path: ${e.message}"
        }
        if (error.isNotEmpty()) LogHelper.e("FileSystemHandler", "chownRecursive", error)
        return error
    }

    /** @return the label of [path] itself, or empty when it cannot be read. */
    fun getFileSecurityContext(path: String): String {
        try {
            ShellArgs.requireAbsolutePath(path)
        } catch (e: IllegalArgumentException) {
            LogHelper.e("FileSystemHandler", "getFileSecurityContext", e.message ?: path)
            return ""
        }
        val mode = try {
            Os.lstat(path).st_mode
        } catch (e: ErrnoException) {
            LogHelper.w("FileSystemHandler", "getFileSecurityContext", "lstat $path: ${e.message}")
            return ""
        }
        // getxattr follows a symlink at the path, so a link is read through ls -Zd.
        if (mode and OsConstants.S_IFMT != OsConstants.S_IFLNK) {
            runCatching {
                String(Os.getxattr(path, SELINUX_XATTR), Charsets.UTF_8).trimEnd('\u0000')
            }.getOrNull()?.takeIf { SecurityContexts.isValid(it) }?.let { return it }
        }
        val result = runCatching { RootCommand.run(RootArgv.lsContext(path), 30) }
        val label = result.getOrNull()?.takeIf { it.isSuccess }?.let { RootArgv.parseLsContext(it.output) }
        if (label == null) {
            val reason = result.exceptionOrNull()?.message ?: result.getOrNull()?.output
            LogHelper.e("FileSystemHandler", "getFileSecurityContext", "Cannot read context of $path: $reason")
        }
        return label ?: ""
    }

    /** @return empty on success, otherwise the reason. */
    fun setFileSecurityContext(path: String, securityContext: String, recursive: Boolean): String {
        val error = try {
            val result = RootCommand.run(RootArgv.chcon(securityContext, path, recursive), 300)
            if (result.isSuccess) "" else "chcon $path exit ${result.code}: ${result.output}"
        } catch (e: Exception) {
            "chcon $path: ${e.message}"
        }
        if (error.isNotEmpty()) LogHelper.e("FileSystemHandler", "setFileSecurityContext", error)
        return error
    }

    fun openFile(path: String, mode: Int): ParcelFileDescriptor? {
        return runCatching {
            val file = File(path)
            if (mode and ParcelFileDescriptor.MODE_CREATE != 0 && !file.exists()) {
                file.parentFile?.mkdirs()
                file.createNewFile()
            }
            ParcelFileDescriptor.open(file, mode)
        }.getOrNull()
    }

    fun md5(file: String): String? {
        return runCatching {
            val digest = MessageDigest.getInstance("MD5")
            FileInputStream(file).use { input ->
                val buffer = ByteArray(8192)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    digest.update(buffer, 0, bytesRead)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull()
    }

    fun extractTar(tarFile: String, targetDir: String): Boolean {
        if (!File(tarFile).exists()) return false
        if (resolveTarCli() == null) return false
        return extractTarCommand(targetDir) { stdout, stderr, arguments ->
            TarJNI.callCli(tarFile, stdout, stderr, arguments)
        }.isOk
    }

    fun extractTarFromFd(input: ParcelFileDescriptor, targetDir: String): TarExtractResult = try {
        if (resolveTarCli() == null) {
            input.close()
            TarExtractResult(CompressErrorCode.ERR_TAR_FAILED, "tar could not run: libtar-cli.so is not an extracted executable")
        } else input.use { descriptor ->
            val result = extractTarCommand(targetDir) { stdout, stderr, arguments ->
                TarJNI.callCliWithInputFd(descriptor.fd, stdout, stderr, arguments)
            }
            if (result.isOk) {
                // tar stops at the end marker, which may precede the last tar
                // padding bytes. Drain to EOF so the zstd producer can finish
                // and validate its frame checksum without racing a closed reader.
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
                    val buffer = ByteArray(32 * 1024)
                    while (stream.read(buffer) != -1) { /* discard tar padding */ }
                    descriptor.checkError()
                }
            }
            result
        }
    } catch (e: Exception) {
        LogHelper.e("FileSystemHandler", "extractTarFromFd", "Failed tar stream: ${e.message}")
        TarExtractResult(CompressErrorCode.ERR_IO, "tar stream failed: ${e.message ?: e.javaClass.simpleName}")
    }

    private fun extractTarCommand(
        targetDir: String,
        execute: (String, String, Array<String>) -> Int
    ): TarExtractResult = try {
        val target = File(targetDir)
        extractTargets.require(targetDir)
        check(target.isDirectory || target.mkdirs()) { "Cannot create extraction directory: $targetDir" }
        extractTargets.require(targetDir)
        val stdout = File.createTempFile("tar-stdout-", ".log", context.cacheDir)
        val stderr = File.createTempFile("tar-stderr-", ".log", context.cacheDir)
        try {
            val arguments = extractTarArgv(targetDir)
            val exitCode = execute(stdout.absolutePath, stderr.absolutePath, arguments)
            val stderrText = if (exitCode != 0) runCatching { stderr.readText() }.getOrDefault("") else ""
            if (exitCode != 0) {
                LogHelper.e("FileSystemHandler", "extractTar", "tar exit $exitCode: $stderrText")
            }
            tarExtractResult(exitCode, stderrText)
        } finally {
            stdout.delete()
            stderr.delete()
        }
    } catch (e: IllegalArgumentException) {
        LogHelper.e("FileSystemHandler", "extractTar", "Rejected: ${e.message}")
        extractRejected(e.message)
    } catch (e: Exception) {
        LogHelper.e("FileSystemHandler", "extractTar", "Failed to extract tar: ${e.message}")
        TarExtractResult(CompressErrorCode.ERR_IO, "Failed to extract tar: ${e.message ?: e.javaClass.simpleName}")
    }

    /** Rename for publishing extracted output; both paths must stay in the extraction domain. */
    fun moveExtracted(source: String, target: String): Boolean = try {
        extractTargets.requireEntry(source)
        extractTargets.requireEntry(target)
        when {
            lstatKind(source) == TarIoKind.MISSING -> {
                LogHelper.e("FileSystemHandler", "moveExtracted", "Source path does not exist: $source")
                false
            }
            lstatKind(target) != TarIoKind.MISSING -> {
                LogHelper.e("FileSystemHandler", "moveExtracted", "Target path already exists: $target")
                false
            }
            else -> {
                File(target).parentFile?.mkdirs()
                extractTargets.requireEntry(target)
                Os.rename(source, target)
                true
            }
        }
    } catch (e: Exception) {
        LogHelper.e("FileSystemHandler", "moveExtracted", "Refused or failed to move $source to $target: ${e.message}")
        false
    }

    /** Deletes one leftover extraction directory without following symlinks; refuses other names and paths outside the domain. */
    fun deleteExtractScratch(path: String): Boolean = try {
        extractTargets.requireLeftoverScratch(path)
        linkSafe.deleteRecursively(path)
    } catch (e: Exception) {
        LogHelper.e("FileSystemHandler", "deleteExtractScratch", "Refused or failed to delete $path: ${e.message}")
        false
    }
}

internal fun extractTarArgv(targetDir: String): Array<String> =
    arrayOf("tar", "-xpf", "-", "-C", targetDir).also(TarArgvValidator::require)

/** lstat / lchown / unlink. Does not follow a symlink at the named path. */
private class AndroidLinkOps : LinkOps {
    override fun status(path: String): FsStatus {
        return try {
            val stat = Os.lstat(path)
            val kind = when (stat.st_mode and OsConstants.S_IFMT) {
                OsConstants.S_IFLNK -> FsKind.SYMLINK
                OsConstants.S_IFDIR -> FsKind.DIRECTORY
                OsConstants.S_IFREG -> FsKind.FILE
                else -> FsKind.OTHER
            }
            FsStatus(kind, stat.st_uid, stat.st_gid)
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) FsStatus(FsKind.MISSING) else throw error
        }
    }

    override fun unlink(path: String) {
        // Public android.system.Os exposes unlink(2) as remove, not unlink.
        Os.remove(path)
    }

    override fun readLink(path: String): String = Os.readlink(path)

    override fun symlink(target: String, path: String) {
        Os.symlink(target, path)
    }

    override fun list(path: String): List<String>? = File(path).list()?.toList()

    override fun removeEmptyDirectory(path: String) {
        // Public android.system.Os has no rmdir. delete() removes an empty directory.
        if (!File(path).delete()) throw IOException(path)
    }

    override fun mkdirs(path: String) {
        val created = File(path).mkdirs()
        if (!created && status(path).kind != FsKind.DIRECTORY) throw IOException(path)
    }

    override fun copyFile(source: String, target: String) {
        File(source).inputStream().use { input ->
            File(target).outputStream().use { output -> input.copyTo(output) }
        }
    }

    override fun lchown(path: String, uid: Int, gid: Int) {
        Os.lchown(path, uid, gid)
    }

    override fun writeFile(path: String, text: String) {
        val file = File(path)
        if (!file.exists() && !file.createNewFile()) throw IOException(path)
        file.writeText(text)
    }
}
