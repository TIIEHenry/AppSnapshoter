package tiiehenry.android.app.snapshot.repository

import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.SharedApks
import tiiehenry.android.app.snapshot.group.MoveAppResult
import tiiehenry.android.app.snapshot.instance.InstanceNames
import tiiehenry.android.app.snapshot.instance.InstancePaths
import tiiehenry.android.snapshot.file.IFileSystem
import tiiehenry.android.snapshot.fs.IFileType
import java.nio.file.Paths
import kotlin.io.path.absolutePathString

internal fun isCompletelyEmptyDir(fileSystem: IFileSystem, path: String): Boolean {
    if (!fileSystem.exists(path)) return true
    if (fileSystem.fileType(path) != IFileType.TYPE_DIR) return false
    val entries = fileSystem.listDirOrNull(path) ?: return false
    return entries.none { it != "." && it != ".." }
}

/**
 * 源包目录已不在时，目标里至少有一份已提交的快照或固定实例，才算上次移动已完成。
 * 只有 `apks/`、空 `instances/`、`.` 开头的半成品或只带 pending 清单的目录都不算。
 */
internal fun isCompletePackageDir(fileSystem: IFileSystem, path: String): Boolean {
    if (fileSystem.fileType(path) != IFileType.TYPE_DIR) return false
    val names = fileSystem.listDirOrNull(path) ?: return false
    val hasSnapshot = names.any { name ->
        name != SharedApks.DIR_NAME && name != InstancePaths.ROOT_DIR && !name.startsWith(".") &&
            hasCommittedManifest(fileSystem, Paths.get(path, name).absolutePathString())
    }
    if (hasSnapshot) return true
    if (InstancePaths.ROOT_DIR !in names) return false
    val instancesRoot = Paths.get(path, InstancePaths.ROOT_DIR).absolutePathString()
    val slots = fileSystem.listDirOrNull(instancesRoot) ?: return false
    return slots.any { slot ->
        InstanceNames.isSlotId(slot) &&
            hasCommittedManifest(fileSystem, Paths.get(instancesRoot, slot).absolutePathString())
    }
}

private fun hasCommittedManifest(fileSystem: IFileSystem, dir: String): Boolean =
    fileSystem.fileType(dir) == IFileType.TYPE_DIR &&
        fileSystem.fileType(Paths.get(dir, MetaInfoHelper.META_INFO_FILE_NAME).absolutePathString()) ==
        IFileType.TYPE_FILE

/** [comparable] 为 false 时 [files]、[directories] 不完整，不能据此删源或删目标。 */
private data class RelativeTree(
    val files: Map<String, Long>,
    val directories: Set<String>,
    val comparable: Boolean,
)

/** 根不是目录、任一层列目录失败或遇到普通文件和目录以外的节点（符号链接、FIFO、stat 失败），整棵树不可比较。 */
private fun collectRelativeTree(fileSystem: IFileSystem, root: String): RelativeTree {
    val files = linkedMapOf<String, Long>()
    val directories = linkedSetOf<String>()
    fun walk(dir: String, rel: String): Boolean {
        val names = fileSystem.listDirOrNull(dir) ?: return false
        for (name in names) {
            if (name == "." || name == "..") continue
            val child = Paths.get(dir, name).absolutePathString()
            val childRel = if (rel.isEmpty()) name else "$rel/$name"
            when (fileSystem.fileType(child)) {
                IFileType.TYPE_DIR -> {
                    directories += childRel
                    if (!walk(child, childRel)) return false
                }
                IFileType.TYPE_FILE -> files[childRel] = fileSystem.length(child)
                else -> return false
            }
        }
        return true
    }
    val comparable = fileSystem.fileType(root) == IFileType.TYPE_DIR && walk(root, "")
    return RelativeTree(files, directories, comparable)
}

/** 复制之后确认源文件和源目录都已到达目标。不要求目标没有多余文件。 */
private fun isCompleteRelativeTo(
    fileSystem: IFileSystem,
    source: String,
    target: String,
): Boolean {
    val src = collectRelativeTree(fileSystem, source)
    val dst = collectRelativeTree(fileSystem, target)
    if (!src.comparable || !dst.comparable) return false
    return src.files.all { (rel, size) -> dst.files[rel] == size } &&
        src.directories.all { it in dst.directories }
}

private fun isIdenticalRelativeTo(
    fileSystem: IFileSystem,
    source: String,
    target: String,
): Boolean {
    val src = collectRelativeTree(fileSystem, source)
    val dst = collectRelativeTree(fileSystem, target)
    if (!src.comparable || !dst.comparable) return false
    return src.files == dst.files && src.directories == dst.directories
}

/** 目标每个文件都能在源里找到同长度对应项，且至少缺一个源文件。目标多出来的路径不是子集。 */
private fun isStrictSubsetResidual(
    fileSystem: IFileSystem,
    source: String,
    target: String,
): Boolean {
    val src = collectRelativeTree(fileSystem, source)
    val dst = collectRelativeTree(fileSystem, target)
    if (!src.comparable || !dst.comparable) return false
    if (dst.files.isEmpty() && dst.directories.isEmpty()) return false
    for ((rel, size) in dst.files) {
        if (src.files[rel] != size) return false
    }
    if (dst.directories.any { it !in src.directories }) return false
    return src.files.keys.any { it !in dst.files }
}

/**
 * 目标已存在时：完全一致则删源并 [onMoved]；空目录或真子集残留则先删目标再移动；
 * 有源里没有的路径或长度不同则 [MoveAppResult.TargetNonEmpty]，且不删除目标。
 * 任一侧不可比较时不删任何一侧。move 失败后的复制只在源树可比较时进行，复制结果核对不过则删掉复制品、保留源。
 * [onMoved] 只在移动完成时调用，调用方在其中写图标和元数据。
 */
internal suspend fun transferPackageDirectory(
    fileSystem: IFileSystem,
    sourceDir: String,
    targetDir: String,
    onMoved: suspend () -> Unit,
): MoveAppResult {
    if (fileSystem.exists(targetDir)) {
        when {
            isCompletelyEmptyDir(fileSystem, targetDir) -> {
                if (!fileSystem.delete(targetDir)) {
                    return MoveAppResult.Error("delete target failed")
                }
            }
            isIdenticalRelativeTo(fileSystem, sourceDir, targetDir) -> {
                if (!fileSystem.delete(sourceDir)) {
                    return MoveAppResult.Error("source delete failed")
                }
                onMoved()
                return MoveAppResult.Moved
            }
            isStrictSubsetResidual(fileSystem, sourceDir, targetDir) -> {
                if (!fileSystem.delete(targetDir)) {
                    return MoveAppResult.Error("delete target failed")
                }
            }
            else -> return MoveAppResult.TargetNonEmpty
        }
    }

    val moved = fileSystem.move(sourceDir, targetDir)
    if (!moved) {
        if (!collectRelativeTree(fileSystem, sourceDir).comparable) {
            return MoveAppResult.Error("source cannot be listed or has special entries; not copied")
        }
        val copied = fileSystem.copyRecursively(sourceDir, targetDir, false)
        if (!copied || !isCompleteRelativeTo(fileSystem, sourceDir, targetDir)) {
            if (fileSystem.exists(targetDir)) {
                runCatching { fileSystem.delete(targetDir) }
            }
            return MoveAppResult.Error("move/copy failed")
        }
        if (!fileSystem.delete(sourceDir)) {
            return MoveAppResult.Error("copied but source delete failed")
        }
    }
    onMoved()
    return MoveAppResult.Moved
}
