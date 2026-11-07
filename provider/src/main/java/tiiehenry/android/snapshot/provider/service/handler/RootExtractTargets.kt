package tiiehenry.android.snapshot.provider.service.handler

import tiiehenry.android.snapshot.provider.filesystem.ExtraItemTargets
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
    /** @throws IllegalArgumentException naming the target and why it is refused. */
    fun require(target: String) {
        ExtraItemTargets.checkExtractionTarget(target)?.let {
            throw IllegalArgumentException("extract target $target: $it")
        }
        val resolved = try {
            resolve(target)
        } catch (e: Exception) {
            throw IllegalArgumentException("extract target $target cannot be resolved: ${e.message}")
        }
        ExtraItemTargets.checkExtractionTarget(resolved)?.let {
            throw IllegalArgumentException("extract target $target resolves to $resolved: $it")
        }
    }
}
