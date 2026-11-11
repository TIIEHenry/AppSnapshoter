package tiiehenry.android.snapshot.provider.service.handler

import tiiehenry.android.snapshot.provider.filesystem.ExtraItemTargets
import tiiehenry.android.snapshot.provider.filesystem.ExtractScratchNames
import java.io.File

/**
 * Root-side check of an extraction target. It does not trust the app's own check: both the path
 * as given and the path after resolving symlinks must pass [ExtraItemTargets.checkExtractionTarget].
 *
 * @param resolve canonical path of a possibly missing file; follows every symlink that exists.
 */
internal class RootExtractTargets(
    private val resolve: (String) -> String = { File(it).canonicalPath },
) {
    /** For tar's `-C`, which follows a symlink at the last component too. */
    fun require(target: String) = check(target, "extract target") { resolve(it) }

    /**
     * For a rename of [path] itself (publishing extracted output): rename does not follow a
     * symlink at the last component, so only the parent's symlinks are resolved.
     */
    fun requireEntry(path: String) = check(path, "move path") { resolveParent(it, resolve) }

    /** For deleting a leftover extraction directory: [requireEntry] plus an exact scratch name. */
    fun requireLeftoverScratch(path: String) {
        val name = path.trimEnd('/').substringAfterLast('/')
        requireNotNull(ExtractScratchNames.leftoverOwner(name)) { "scratch path $path: not a leftover extraction name" }
        requireEntry(path)
    }

    /** @throws IllegalArgumentException naming the path and why it is refused. */
    private fun check(path: String, what: String, resolver: (String) -> String) {
        ExtraItemTargets.checkExtractionTarget(path)?.let {
            throw IllegalArgumentException("$what $path: $it")
        }
        val resolved = try {
            resolver(path)
        } catch (e: Exception) {
            throw IllegalArgumentException("$what $path cannot be resolved: ${e.message}")
        }
        ExtraItemTargets.checkExtractionTarget(resolved)?.let {
            throw IllegalArgumentException("$what $path resolves to $resolved: $it")
        }
    }
}

/** [path] with its parent directory resolved by [resolve] and its last component kept as is. */
internal fun resolveParent(path: String, resolve: (String) -> String): String {
    val trimmed = path.trimEnd('/')
    val slash = trimmed.lastIndexOf('/')
    val parent = if (slash <= 0) "/" else trimmed.substring(0, slash)
    return resolve(parent).trimEnd('/') + "/" + trimmed.substring(slash + 1)
}
