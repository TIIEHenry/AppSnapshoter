package tiiehenry.android.app.snapshot.instance

import tiiehenry.android.app.snapshot.archive.PackageDirLayout

/**
 * 固定实例在 `{packageDir}/instances/{id}/`。
 * 每个 id 只保留一份备份。`.committing` / `.previous` 只在替换过程中出现，结束后删除。
 */
object InstancePaths {
    const val ROOT_DIR = PackageDirLayout.INSTANCES_DIR
    const val META_FILE = "instance.json"
    const val META_TEMP_SUFFIX = ".tmp"
    const val META_BACKUP_SUFFIX = ".bak"
    const val COMMITTING_SUFFIX = PackageDirLayout.COMMITTING_SUFFIX
    const val PREVIOUS_SUFFIX = ".previous"
}
