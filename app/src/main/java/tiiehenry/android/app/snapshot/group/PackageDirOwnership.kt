package tiiehenry.android.app.snapshot.group

import java.nio.file.Paths

/**
 * Whether [packageDir] is a direct child of [groupRoot]. Snapshot creation and the retention
 * policy check it first: running them with another group's config deletes snapshots by that
 * group's retention rules.
 */
fun packageDirInGroup(packageDir: String, groupRoot: String): Boolean {
    if (packageDir.isBlank() || groupRoot.isBlank()) return false
    val dir = Paths.get(packageDir).normalize()
    val root = Paths.get(groupRoot).normalize()
    return dir.isAbsolute && root.isAbsolute && dir.parent == root
}
