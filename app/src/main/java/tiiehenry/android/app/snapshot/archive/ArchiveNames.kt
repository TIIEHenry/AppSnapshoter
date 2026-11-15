package tiiehenry.android.app.snapshot.archive

import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.app.snapshot.instance.InstancePaths
import java.io.IOException
import java.nio.file.Paths

internal const val EXTRA_PAYLOAD_SUFFIX = ".tar.zst"

/** Stem of a fixed `*.json` written beside a snapshot. Derived from the file-name constant. */
internal fun snapshotFileStem(fileName: String): String {
    val suffix = MetaInfoHelper.DATA_ITEM_FILE_EXTENSION
    check(fileName.endsWith(suffix) && fileName.length > suffix.length) { fileName }
    return fileName.removeSuffix(suffix)
}

/**
 * Task keys and fixed metadata stems an enabled extra item must not reuse.
 * The metadata stems come from the file-name constants, not handwritten copies.
 */
internal val SNAPSHOT_RESERVED_TASK_KEYS: Set<String> =
    CompressItems.all + setOf("uninstall-app") + listOf(
        MetaInfoHelper.META_INFO_FILE_NAME,
        MetaInfoHelper.PENDING_META_INFO_FILE_NAME,
        MetaInfoHelper.PERMISSIONS_FILE_NAME,
        InstancePaths.META_FILE,
    ).map(::snapshotFileStem)

/**
 * Enabled extra names collide when they repeat a task key, repeat a manifest
 * entry, or reuse a built-in item or a fixed metadata file stem.
 */
internal fun extraItemNamesConflict(
    enabledNames: List<String>,
    reservedTaskKeys: Set<String> = SNAPSHOT_RESERVED_TASK_KEYS,
): Boolean {
    val manifestNames = HashSet<String>()
    for (name in enabledNames) {
        val manifestName = "$name.json"
        if (name in reservedTaskKeys || manifestName in manifestNames) return true
        manifestNames.add(manifestName)
    }
    return false
}

/** `directory.resolve(name + suffix).normalize()` still lies inside [directory]. */
internal fun archiveChildStaysInside(directory: String, name: String, suffix: String): Boolean {
    val root = Paths.get(directory).toAbsolutePath().normalize()
    val resolved = root.resolve(name + suffix).normalize()
    return resolved.startsWith(root) && resolved != root
}

/**
 * Name and path checks both pass before any extra item is compressed.
 * A conflict, a name that normalizes outside [archiveDir], or a source path refused by
 * [requireAllowedPath] throws and does not call [compress].
 */
internal fun prepareExtraItemCompression(
    archiveDir: String,
    enabledNames: List<String>,
    requireAllowedPath: (String) -> Unit,
    compress: (String) -> Unit,
) {
    if (extraItemNamesConflict(enabledNames)) {
        throw ExtraItemNameException(enabledNames.joinToString(", "))
    }
    for (name in enabledNames) {
        if (!archiveChildStaysInside(archiveDir, name, EXTRA_PAYLOAD_SUFFIX)) {
            throw ExtraItemNameException(name)
        }
    }
    enabledNames.forEach(requireAllowedPath)
    enabledNames.forEach(compress)
}

/** An enabled extra item name repeats another, reuses a built-in key or leaves the archive. */
internal class ExtraItemNameException(val names: String) : IOException(names)
