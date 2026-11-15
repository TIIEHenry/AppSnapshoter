package tiiehenry.android.app.snapshot.repository

import tiiehenry.android.snapshot.fs.IFileType

/**
 * 登记分组或分组集前确认 [path] 是目录，不存在时先建。
 * 返回 null 表示可以登记；否则返回失败原因，调用方不得写配置或扫描。
 * 远端 stat 失败也会报 [IFileType.TYPE_NONE]，所以 mkdirs 之后必须再看一次类型。
 */
internal fun prepareRegistrationDirectory(
    path: String,
    fileType: (String) -> Int,
    mkdirs: (String) -> Boolean,
): String? {
    when (val type = fileType(path)) {
        IFileType.TYPE_DIR -> return null
        IFileType.TYPE_NONE -> Unit
        else -> return "not a directory ($type): $path"
    }
    mkdirs(path)
    return if (fileType(path) == IFileType.TYPE_DIR) null else "mkdirs failed: $path"
}

/**
 * 分组 / 分组集路径登记结果（path 全局唯一）。
 */
sealed class PathRegistrationResult {
    /** @param discoveredCount 仅 [addGroupSet] 有意义：新扫到的子分组数 */
    data class Ok(val discoveredCount: Int = 0) : PathRegistrationResult()

    data object OccupiedByGroup : PathRegistrationResult()
    data object OccupiedBySet : PathRegistrationResult()
    data class Error(val message: String) : PathRegistrationResult()

    /** 写入后的用户号下，这些包已经属于其它独占分组。不写配置。 */
    data class MembershipConflict(val packageNames: List<String>) : PathRegistrationResult()
}
