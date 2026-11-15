package tiiehenry.android.app.snapshot.repository

import tiiehenry.android.app.snapshot.group.PackageOpGuard
import java.nio.file.Paths

/**
 * 递归删除的目标不得是全局根，也不得是它的上级。
 * 尾斜杠和 `..` 先规范化再比。
 */
fun isSafeDeletionTarget(path: String, globalRoot: String): Boolean {
    val target = normalizeDeletionPath(path)
    val root = normalizeDeletionPath(globalRoot)
    if (target.isEmpty() || root.isEmpty()) return false
    if (target == root) return false
    if (isAncestorPath(target, root)) return false
    return true
}

private fun normalizeDeletionPath(path: String): String {
    val trimmed = path.trim()
    if (trimmed.isEmpty()) return ""
    return Paths.get(trimmed).normalize().toString().trimEnd('/', '\\')
}

/** [ancestor] 是 [descendant] 的严格上级。 */
private fun isAncestorPath(ancestor: String, descendant: String): Boolean {
    val prefix = if (ancestor == "/") "/" else "$ancestor/"
    return descendant.startsWith(prefix)
}

/**
 * 带文件删除前占住 [rootDir]。取不到就返回 [busy] 且不执行 [block]。
 * [block] 抛错时仍在 finally 里 [PackageOpGuard.endTree]。
 */
internal suspend fun <T> guardedTreeDeletion(
    guard: PackageOpGuard,
    rootDir: String,
    enabled: Boolean,
    busy: T,
    block: suspend () -> T,
): T {
    if (!enabled) return block()
    if (!guard.tryBeginTree(rootDir)) return busy
    try {
        return block()
    } finally {
        guard.endTree(rootDir)
    }
}

/** Delete the captured directory before removing the registration that stores its path. */
internal fun removeRegisteredGroup(
    path: String,
    deleteFiles: Boolean,
    globalRoot: String,
    delete: (String) -> Boolean,
    unregister: () -> Unit,
): Boolean {
    if (deleteFiles) {
        if (!isSafeDeletionTarget(path, globalRoot)) return false
        if (!delete(path)) return false
    }
    unregister()
    return true
}
