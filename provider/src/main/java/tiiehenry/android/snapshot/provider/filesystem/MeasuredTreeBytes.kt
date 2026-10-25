package tiiehenry.android.snapshot.provider.filesystem

import kotlinx.coroutines.CancellationException
import tiiehenry.android.snapshot.file.IFileSystem

/**
 * Sum tree sizes. A walk that throws is reported and returns null so the
 * caller can stop; letting it escape `start()` leaves the task running.
 */
internal fun measuredTreeBytes(
    fileSystem: IFileSystem,
    paths: Iterable<String>,
    onError: (String) -> Unit,
): Long? {
    return try {
        var total = 0L
        for (path in paths) {
            total += fileSystem.calculateSize(path)
        }
        total
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        onError(error.message?.takeIf { it.isNotEmpty() } ?: "failed to calculate size")
        null
    }
}
