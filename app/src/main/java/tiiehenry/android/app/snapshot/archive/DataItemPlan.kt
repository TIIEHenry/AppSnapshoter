package tiiehenry.android.app.snapshot.archive

import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.config.ActionConfig
import tiiehenry.android.app.snapshot.config.AppConfig
import tiiehenry.android.app.snapshot.config.CompressItems
import tiiehenry.android.app.snapshot.config.ExcludeConfig
import tiiehenry.android.app.snapshot.config.GroupConfig
import tiiehenry.android.app.snapshot.config.ShotConfig
import tiiehenry.android.app.snapshot.config.VersionRetentionConfig

/**
 * Settings of one app after the app-over-group fallback. Each part falls back on its own switch:
 * - [items] and [excludePatterns]: the app's when `shotConfig.enabled`, else the group's.
 * - [action] (algorithm, level, auto snapshot, uninstall after backup): the app's when
 *   `actionConfig.enabled`, else the group's.
 * - [retention]: the app's when its own `versionRetention.enabled`, else the group's. It does not
 *   follow `shotConfig.enabled`, so an app can override only its retention.
 */
internal data class EffectiveSnapshotConfig(
    val items: Set<String>,
    val excludePatterns: Map<String, List<String>>,
    val action: ActionConfig,
    val retention: VersionRetentionConfig,
)

internal fun resolveSnapshotConfig(
    groupShot: ShotConfig,
    groupAction: ActionConfig,
    groupExclude: ExcludeConfig,
    appShot: ShotConfig,
    appAction: ActionConfig,
    appExclude: ExcludeConfig,
): EffectiveSnapshotConfig {
    val shot = if (appShot.enabled) appShot else groupShot
    val exclude = if (appShot.enabled) appExclude else groupExclude
    val appRetention = appShot.getVersionRetentionConfig()
    return EffectiveSnapshotConfig(
        items = shot.items.orEmpty().toSet(),
        excludePatterns = exclude.getItemExcludePatternsMap().orEmpty(),
        action = if (appAction.enabled) appAction else groupAction,
        retention = if (appRetention.enabled) appRetention else groupShot.getVersionRetentionConfig(),
    )
}

internal fun resolveSnapshotConfig(groupConfig: GroupConfig, appConfig: AppConfig): EffectiveSnapshotConfig =
    resolveSnapshotConfig(
        groupConfig.shotConfig, groupConfig.actionConfig, groupConfig.excludeConfig,
        appConfig.shotConfig, appConfig.actionConfig, appConfig.excludeConfig,
    )

/** Data items that are a directory of the app, in [CompressItems.all] order. */
internal object DataItemKinds {
    val directoryItems: List<String> = CompressItems.all.filter { it != CompressItems.COMPRESS_ITEM_APK }

    /** Under `/data/media`: restored with the gid of the directory, the others with the app uid. */
    val externalItems: Set<String> = setOf(
        CompressItems.COMPRESS_ITEM_DATA,
        CompressItems.COMPRESS_ITEM_OBB,
        CompressItems.COMPRESS_ITEM_MEDIA,
    )
}

/** Null for the APK and for names that are not a directory item. */
internal fun AppInfo.dataItemDir(item: String): String? = when (item) {
    CompressItems.COMPRESS_ITEM_DATA -> getPackageDataDir()
    CompressItems.COMPRESS_ITEM_USER -> getUserDir()
    CompressItems.COMPRESS_ITEM_USER_DE -> getUserDeDir()
    CompressItems.COMPRESS_ITEM_OBB -> getPackageObbDir()
    CompressItems.COMPRESS_ITEM_MEDIA -> getPackageMediaDir()
    else -> null
}

internal sealed interface PlannedSnapshotItem {
    val item: String

    data object Apk : PlannedSnapshotItem {
        override val item = CompressItems.COMPRESS_ITEM_APK
    }

    data class Directory(override val item: String, val source: String, val excludes: List<String>) :
        PlannedSnapshotItem
}

/**
 * What a snapshot packs, in [CompressItems.all] order whatever the order of [items]. A directory
 * item whose source does not exist is left out, as an app may have no OBB or media; unknown
 * names are dropped.
 */
internal fun planSnapshotItems(
    items: Set<String>,
    excludePatterns: Map<String, List<String>>,
    sourceOf: (String) -> String?,
    exists: (String) -> Boolean,
): List<PlannedSnapshotItem> = CompressItems.all.filter { it in items }.mapNotNull { item ->
    if (item == CompressItems.COMPRESS_ITEM_APK) return@mapNotNull PlannedSnapshotItem.Apk
    val source = sourceOf(item) ?: return@mapNotNull null
    if (!exists(source)) return@mapNotNull null
    PlannedSnapshotItem.Directory(item, source, excludePatterns[item].orEmpty())
}

/**
 * The installed APK counts as the snapshot's when version code and total size match. Content is
 * not compared: a wrong match only skips one install, the data is restored either way.
 */
internal fun installedApkMatches(
    archivedVersionCode: Long,
    archivedSize: Long,
    installedVersionCode: Long?,
    installedSize: Long?,
): Boolean = installedVersionCode == archivedVersionCode && installedSize == archivedSize

internal data class RestoreSelection(
    val needInstallApk: Boolean,
    /** Permissions and SSAID are written back. */
    val restorePermissions: Boolean,
    /** Data items were selected but the app is neither installed nor going to be. */
    val appMissingForData: Boolean,
)

/**
 * @param selectedTypes null for a full restore, otherwise the advanced restore's selection.
 *   A full restore installs the APK whenever the installed one does not match and always writes
 *   back permissions; an advanced restore installs only when APK is selected, and writes back
 *   permissions only when it installs or restores `user` / `user_de`.
 */
internal fun planRestoreSelection(
    selectedTypes: Set<String>?,
    installed: Boolean,
    installedApkMatches: Boolean,
): RestoreSelection {
    val apkMatches = installed && installedApkMatches
    if (selectedTypes == null) {
        return RestoreSelection(needInstallApk = !apkMatches, restorePermissions = true, appMissingForData = false)
    }
    val needInstallApk = CompressItems.COMPRESS_ITEM_APK in selectedTypes && !apkMatches
    val hasData = selectedTypes.any { it != CompressItems.COMPRESS_ITEM_APK }
    return RestoreSelection(
        needInstallApk = needInstallApk,
        restorePermissions = needInstallApk || selectedTypes.any {
            it == CompressItems.COMPRESS_ITEM_USER || it == CompressItems.COMPRESS_ITEM_USER_DE
        },
        appMissingForData = hasData && !installed && !needInstallApk,
    )
}
