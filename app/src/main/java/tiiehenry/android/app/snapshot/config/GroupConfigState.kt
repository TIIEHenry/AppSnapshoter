package tiiehenry.android.app.snapshot.config

import java.io.File

/** File-backed settings, independent of the local MMKV path registration. */
internal data class GroupConfigState(
    val shot: ShotConfig,
    val exclude: ExcludeConfig,
    val action: ActionConfig,
    val group: GroupConfigData,
    val readFailed: Boolean = false,
    val readFailedFiles: List<String> = emptyList(),
    val versions: Map<String, String?> = emptyMap(),
) {
    companion object {
        fun load(rootPath: String): GroupConfigState {
            val root = File(rootPath)
            val shot = ConfigFileStore.read(File(root, ConfigFiles.SHOT_CONFIG_FILE)) { ShotConfig.fromJson(it) }
            val exclude = ConfigFileStore.read(File(root, ConfigFiles.EXCLUDE_CONFIG_FILE)) {
                ExcludeConfig.fromJson(it)
            }
            val action = ConfigFileStore.read(File(root, ConfigFiles.ACTION_CONFIG_FILE)) {
                ActionConfig.fromJson(it)
            }
            val group = ConfigFileStore.read(File(root, ConfigFiles.GROUP_CONFIG_FILE)) {
                GroupConfigData.fromJson(it)
            }
            val failedFiles = buildList {
                if (shot.failed) add(ConfigFiles.SHOT_CONFIG_FILE)
                if (exclude.failed) add(ConfigFiles.EXCLUDE_CONFIG_FILE)
                if (action.failed) add(ConfigFiles.ACTION_CONFIG_FILE)
                if (group.failed) add(ConfigFiles.GROUP_CONFIG_FILE)
            }
            return GroupConfigState(
                shot.value ?: ShotConfig(),
                exclude.value ?: ExcludeConfig(),
                action.value ?: ActionConfig(),
                group.value ?: GroupConfigData(),
                readFailed = failedFiles.isNotEmpty(),
                readFailedFiles = failedFiles,
                versions = mapOf(
                    ConfigFiles.SHOT_CONFIG_FILE to shot.version,
                    ConfigFiles.EXCLUDE_CONFIG_FILE to exclude.version,
                    ConfigFiles.ACTION_CONFIG_FILE to action.version,
                    ConfigFiles.GROUP_CONFIG_FILE to group.version,
                ),
            )
        }

        fun forRegistration(rootPath: String, name: String, userId: Int): GroupConfigState =
            load(rootPath).also {
                it.group.name = name
                it.group.userId = userId
            }
    }
}
