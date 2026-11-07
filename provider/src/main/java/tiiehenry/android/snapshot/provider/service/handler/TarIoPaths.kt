package tiiehenry.android.snapshot.provider.service.handler

import java.io.File
import java.io.IOException

internal enum class TarIoKind { MISSING, FIFO, REGULAR, OTHER }

/**
 * `callTarCli` opens stdout, stderr and stdin by path as root. The app only
 * ever passes FIFOs it made in its cache directory, so each path must resolve
 * strictly inside [root]. [kindOf] must not follow a symlink at the path
 * itself (lstat); a symlink is [TarIoKind.OTHER] and refused.
 *
 * The check and the later open are separate steps; the app uid owns [root]
 * and could swap an entry in between.
 */
internal class TarIoPaths(
    private val root: File,
    private val kindOf: (String) -> TarIoKind,
) {
    /** stdout / stderr: a FIFO, or nothing yet (tar's redirect creates a file). */
    fun requireOutput(path: String): String {
        val kind = kindOf(requireInside(path))
        require(kind == TarIoKind.FIFO || kind == TarIoKind.MISSING) { "tar output is $kind: $path" }
        return path
    }

    fun requireInput(path: String): String {
        val kind = kindOf(requireInside(path))
        require(kind == TarIoKind.FIFO || kind == TarIoKind.REGULAR) { "tar input is $kind: $path" }
        return path
    }

    private fun requireInside(path: String): String {
        require(path.startsWith("/") && '\u0000' !in path) { "tar I/O path must be absolute: $path" }
        val (base, resolved) = try {
            root.canonicalPath.trimEnd('/') to File(path).canonicalPath
        } catch (e: IOException) {
            throw IllegalArgumentException("Cannot resolve tar I/O path $path: ${e.message}")
        }
        require(resolved.startsWith("$base/")) { "tar I/O path is outside $base: $path" }
        return path
    }
}
