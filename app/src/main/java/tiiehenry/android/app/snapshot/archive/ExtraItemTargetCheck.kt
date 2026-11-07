package tiiehenry.android.app.snapshot.archive

import tiiehenry.android.snapshot.provider.filesystem.ExtraItemTargets
import java.io.IOException

/** The message is technical; user-visible text is built from [itemName] and [path]. */
internal class ExtraItemPathRejectedException(
    val itemName: String,
    val path: String,
    val reason: ExtraItemTargets.Rejection,
) : IOException("extra item $itemName path $path rejected: $reason")

/** @throws ExtraItemPathRejectedException when [path] is outside the extra item domain. */
internal fun requireExtraItemTarget(
    itemName: String,
    path: String,
    userId: Int,
    packageName: String,
    archiveDir: String?,
) {
    ExtraItemTargets.check(path, userId, packageName, archiveDir)?.let {
        throw ExtraItemPathRejectedException(itemName, path, it)
    }
}
