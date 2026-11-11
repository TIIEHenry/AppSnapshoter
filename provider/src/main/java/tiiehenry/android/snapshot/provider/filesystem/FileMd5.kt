package tiiehenry.android.snapshot.provider.filesystem

import android.os.ParcelFileDescriptor
import tiiehenry.android.snapshot.file.IFileSystem
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/** [FileMd5] stopped because its cancel check turned true. */
class Md5CancelledException : CancellationException("md5 cancelled")

/**
 * Whole-file md5 that can stop part way. [IFileSystem.md5] is one blocking Root call; this reads
 * the descriptor the Root service opens, in the calling process, and checks [isCancelled] before
 * every chunk.
 */
object FileMd5 {
    private const val CHUNK_BYTES = 1 shl 20

    /** Lowercase hex, as [IFileSystem.md5] returns it. */
    fun of(input: InputStream, isCancelled: () -> Boolean): String {
        val digest = MessageDigest.getInstance("MD5")
        val buffer = ByteArray(CHUNK_BYTES)
        while (true) {
            if (isCancelled()) throw Md5CancelledException()
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Null when [path] cannot be opened or read; throws [Md5CancelledException] when cancelled. */
    fun of(fileSystem: IFileSystem, path: String, isCancelled: () -> Boolean): String? {
        val descriptor = try {
            fileSystem.openInputStream(path)
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { of(it, isCancelled) }
        } catch (_: IOException) {
            null
        }
    }
}
