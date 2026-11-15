package tiiehenry.android.snapshot.provider.filesystem

import android.os.ParcelFileDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tiiehenry.android.snapshot.file.IFileCompressor
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.TarExtractResult
import java.io.IOException

class MeasuredTreeBytesTest {
    @Test fun `a size walk failure is reported instead of thrown`() {
        val errors = mutableListOf<String>()
        val size = measuredTreeBytes(
            SizeFileSystem { throw IOException("denied") },
            listOf("/data/user/0/pkg"),
        ) { errors += it }
        assertNull(size)
        assertEquals(listOf("denied"), errors)
    }

    @Test fun `an IllegalStateException from the binder proxy is reported and returns null`() {
        val errors = mutableListOf<String>()
        val size = measuredTreeBytes(
            SizeFileSystem {
                throw IllegalStateException("Failed to calculate tree size for '/x', errno=13")
            },
            listOf("/data/user/0/pkg"),
        ) { errors += it }
        assertNull(size)
        assertEquals(listOf("Failed to calculate tree size for '/x', errno=13"), errors)
    }

    @Test fun `sizes add up when every walk succeeds`() {
        val size = measuredTreeBytes(
            SizeFileSystem { path -> path.length.toLong() },
            listOf("ab", "c"),
        ) { error("unexpected $it") }
        assertEquals(3L, size)
    }
}

private class SizeFileSystem(
    private val sizeOf: (String) -> Long,
) : IFileSystem {
    override fun calculateSize(path: String) = sizeOf(path)
    override fun fileType(path: String) = error("unused")
    override fun listDir(path: String) = error("unused")
    override fun listDirOrNull(path: String) = error("unused")
    override fun mkdirs(path: String) = error("unused")
    override fun delete(path: String) = error("unused")
    override fun exists(path: String) = error("unused")
    override fun getParent(path: String) = error("unused")
    override fun length(path: String) = error("unused")
    override fun getLastModifiedTime(path: String) = error("unused")
    override fun setLastModifiedTime(path: String, time: Long) = error("unused")
    override fun md5(file: String) = error("unused")
    override fun getUid(path: String) = error("unused")
    override fun setUid(path: String, uid: Int) = error("unused")
    override fun getGid(path: String) = error("unused")
    override fun setGid(path: String, gid: Int) = error("unused")
    override fun chownRecursive(path: String, uid: Int, gid: Int): String = error("unused")
    override fun getFileSecurityContext(path: String): String = error("unused")
    override fun setFileSecurityContext(path: String, context: String, recursive: Boolean): String = error("unused")
    override fun openFile(path: String, mode: Int): ParcelFileDescriptor = error("unused")
    override fun openInputStream(path: String): ParcelFileDescriptor = error("unused")
    override fun openOutputStream(path: String): ParcelFileDescriptor = error("unused")
    override fun createTempFile(prefix: String, suffix: String) = error("unused")
    override fun createTarArchive(
        sourceDir: String,
        targetFile: String,
        excludes: MutableList<String>,
        excludeFiles: MutableList<String>,
        stdErr: String,
        stdOut: String,
    ) = error("unused")
    override fun createTarArchiveForMultiple(
        files: MutableList<String>,
        targetFile: String,
        stdErr: String,
        stdOut: String,
    ) = error("unused")
    override fun stopTar(stdOut: String): Unit = error("unused")
    override fun getCompressor(): IFileCompressor = error("unused")
    override fun mkfifo(path: String, mode: Int) = error("unused")
    override fun isFifo(path: String) = error("unused")
    override fun extractTar(tarFifo: String, targetDir: String) = error("unused")
    override fun extractTarFromFd(input: ParcelFileDescriptor, targetDir: String): TarExtractResult = error("unused")
    override fun cleanDir(path: String) = error("unused")
    override fun move(sourcePath: String, targetPath: String) = error("unused")
    override fun moveExtracted(sourcePath: String, targetPath: String) = error("unused")
    override fun deleteExtractScratch(path: String) = error("unused")
    override fun copyRecursively(source: String, target: String, overwrite: Boolean) = error("unused")
}
