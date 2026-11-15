package tiiehenry.android.snapshot.provider.service.handler

import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.XmlApi30
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Owner, permission bits and SELinux label of a file; [label] null when unknown. */
internal data class FileOwnership(val uid: Int, val gid: Int, val mode: Int, val label: String?)

internal object SsaidFileOwnership {
    const val SYSTEM_UID = 1000
    const val DEFAULT_MODE = 0x180 // 0600
    private const val PERMISSION_BITS = 0xFFF // 07777

    /**
     * What a rewritten `settings_ssaid.xml` must carry: what the file had before. A root-owned
     * file was left by an earlier root write, since system_server only creates files as
     * system; it and a missing file get system:system 0600. A label that cannot be read is
     * taken from [parentLabel], which is what a file system_server creates there inherits.
     */
    fun resolve(existing: FileOwnership?, parentLabel: String?): FileOwnership {
        if (existing == null || existing.uid == 0) {
            return FileOwnership(SYSTEM_UID, SYSTEM_UID, DEFAULT_MODE, existing?.label ?: parentLabel)
        }
        return existing.copy(mode = existing.mode and PERMISSION_BITS, label = existing.label ?: parentLabel)
    }

    /** `security.selinux` holds a NUL-terminated string. */
    fun decodeLabel(raw: ByteArray?): String? =
        raw?.toString(Charsets.UTF_8)?.trimEnd('\u0000')?.takeIf { it.isNotBlank() }

    fun encodeLabel(label: String): ByteArray = (label + '\u0000').toByteArray(Charsets.UTF_8)
}

/** Sets owner, mode and label on a file still open at [path] through [fd]. */
internal fun interface OwnershipApplier {
    fun apply(path: String, fd: FileDescriptor, ownership: FileOwnership)
}

/**
 * Replaces [target] with [bytes] through a temporary file in the same directory that gets
 * [ownership] before any content and before the rename, so the target never shows other
 * attributes. On failure the temporary file is removed and [target] is untouched.
 */
internal fun replaceOwnedFile(target: File, bytes: ByteArray, ownership: FileOwnership, applier: OwnershipApplier) {
    val directory = target.absoluteFile.parentFile ?: throw FileNotFoundException(target.path)
    // Not AtomicFile's ".new": system_server writes that name for the same file.
    val temp = File.createTempFile("${target.name}.", ".snapshot-tmp", directory)
    try {
        FileOutputStream(temp).use { out ->
            applier.apply(temp.path, out.fd, ownership)
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
    } catch (e: Throwable) {
        temp.delete()
        throw e
    }
}

internal interface SsaidFile {
    /** Null when the file does not exist. */
    fun read(): ByteArray?

    fun replace(bytes: ByteArray)

    /** Format of a file created from nothing. */
    val binaryWhenNew: Boolean
}

/**
 * Bytes of the committed SSAID file. A regular sibling named with the main file name plus `.bak` is that copy;
 * otherwise the main file is read. Neither being a regular file throws [FileNotFoundException].
 * Nothing in the directory is deleted, renamed, or created, and a sibling `.new` is ignored.
 */
internal fun readCommittedSsaid(file: File): ByteArray {
    val base = file.absoluteFile
    val directory = base.parentFile ?: throw FileNotFoundException(base.path)
    val backup = File(directory, base.name + ".bak")
    val source = if (backup.isFile) backup else base
    if (!source.isFile) throw FileNotFoundException(base.path)
    return source.readBytes()
}

internal class SystemSsaidFile(private val file: File) : SsaidFile {

    override val binaryWhenNew: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && XmlApi30.ENABLE_BINARY_DEFAULT

    override fun read(): ByteArray? = try {
        readCommittedSsaid(file)
    } catch (_: FileNotFoundException) {
        null
    }

    override fun replace(bytes: ByteArray) {
        val ownership = SsaidFileOwnership.resolve(currentOwnership(file.path), label(file.parent))
        replaceOwnedFile(file, bytes, ownership, ::applyOwnership)
    }

    private fun currentOwnership(path: String): FileOwnership? {
        val stat = try {
            Os.stat(path)
        } catch (e: ErrnoException) {
            if (e.errno == OsConstants.ENOENT) return null
            throw e
        }
        return FileOwnership(stat.st_uid, stat.st_gid, stat.st_mode, label(path))
    }

    private fun label(path: String?): String? = path?.let {
        runCatching { SsaidFileOwnership.decodeLabel(Os.getxattr(it, SELINUX_XATTR)) }.getOrNull()
    }

    private fun applyOwnership(path: String, fd: FileDescriptor, ownership: FileOwnership) {
        Os.fchown(fd, ownership.uid, ownership.gid)
        Os.fchmod(fd, ownership.mode)
        val wanted = ownership.label ?: return
        if (label(path) != wanted) {
            Os.setxattr(path, SELINUX_XATTR, SsaidFileOwnership.encodeLabel(wanted), 0)
        }
    }

    private companion object {
        const val SELINUX_XATTR = "security.selinux"
    }
}
