package tiiehenry.android.app.snapshot.archive.manage

import android.util.Log
import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.resolveSnapshotConfig
import tiiehenry.android.app.snapshot.config.AppConfig
import tiiehenry.android.app.snapshot.config.ConfigReadGate
import tiiehenry.android.app.snapshot.config.GroupConfig
import tiiehenry.android.app.snapshot.config.VersionRetentionConfig
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.packageDirInGroup

/**
 * 保留策略执行器
 * 负责根据配置的保留策略自动清理过期存档
 */
object RetentionPolicyExecutor {

    private const val TAG = "RetentionPolicyExecutor"

    /**
     * 保留策略执行结果
     */
    data class RetentionResult(
        val success: Boolean,
        val deletedCount: Int,
        val skipped: Boolean = false,
        val errorMessage: String? = null
    ) {
        companion object {
            fun skipped(): RetentionResult = RetentionResult(true, 0, true)
            fun success(deletedCount: Int): RetentionResult = RetentionResult(true, deletedCount)
            fun error(message: String): RetentionResult = RetentionResult(false, 0, false, message)
        }
    }

    /**
     * 应用保留策略
     * @param item 应用快照项
     * @param groupConfig 组配置（包含默认保留策略）
     * @param appConfig 应用配置（可能包含单独保留策略）
     * @return 执行结果
     */
    suspend fun applyPolicy(
        item: ArchivedApp,
        groupConfig: GroupConfig,
        appConfig: AppConfig
    ): RetentionResult {
        if (!packageDirInGroup(item.packageDir, groupConfig.rootPath)) {
            Log.e(
                TAG,
                "retention refused: ${item.packageDir} is not under group ${groupConfig.groupId} root ${groupConfig.rootPath}"
            )
            return RetentionResult.error(
                SnapshotApp.getInstance().getString(R.string.snapshot_group_mismatch, item.packageDir, groupConfig.groupId)
            )
        }
        return try {
            groupConfig.reloadIfChanged()
            appConfig.reloadIfChanged()
            ConfigReadGate.rejectIfUnreadable(groupConfig, appConfig)

            // 1. 确定使用哪个配置
            val config = resolveRetentionConfig(groupConfig, appConfig)

            // 2. 如果未启用，直接返回
            if (!config.enabled) {
                Log.d(TAG, "保留策略未启用，跳过清理: ${item.appInfo.packageName}")
                return RetentionResult.skipped()
            }

            Log.d(TAG, "开始执行保留策略: ${item.appInfo.packageName}")

            // 3. 获取待删除列表
            val toDelete = analyzeArchivesToDelete(item, config)

            if (toDelete.isEmpty()) {
                Log.d(TAG, "没有需要删除的存档: ${item.appInfo.packageName}")
                return RetentionResult.success(0)
            }

            Log.d(TAG, "准备删除 ${toDelete.size} 个存档: ${item.appInfo.packageName}")

            // 4. 执行删除
            var deletedCount = 0
            val reclaim = SharedApkReclaim(item.packageDir)
            for (archive in toDelete) {
                try {
                    // applyPolicy runs inside SnapshotCreator's package op.
                    val result = ArchiveManager.deleteArchive(item, archive, packageOpHeld = true, reclaim = reclaim)
                    when {
                        result.succeeded -> {
                            deletedCount++
                            Log.d(TAG, "已删除存档: ${archive.name}")
                        }
                        result == ArchiveMutation.Locked -> Log.i(TAG, "磁盘上已锁定，保留: ${archive.name}")
                        else -> Log.w(TAG, "删除存档失败: ${archive.name}")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "删除存档异常: ${archive.name}", e)
                }
            }
            ArchiveManager.reclaimSharedApks(reclaim)

            // 5. 重新加载存档列表
            ArchiveManager.reloadArchives(item, true)

            Log.d(TAG, "保留策略执行完成，删除 $deletedCount 个存档: ${item.appInfo.packageName}")
            RetentionResult.success(deletedCount)

        } catch (e: Exception) {
            Log.e(TAG, "执行保留策略失败: ${item.appInfo.packageName}", e)
            RetentionResult.error(e.message ?: SnapshotApp.getInstance().getString(R.string.error_unknown))
        }
    }

    /**
     * 解析最终使用的保留策略配置
     * 优先级：应用单独配置（如果启用）> 组默认配置
     */
    private fun resolveRetentionConfig(
        groupConfig: GroupConfig,
        appConfig: AppConfig
    ): VersionRetentionConfig {
        return resolveSnapshotConfig(groupConfig, appConfig).retention
    }

    /**
     * 分析需要删除的存档列表
     */
    fun analyzeArchivesToDelete(
        item: ArchivedApp,
        config: VersionRetentionConfig
    ): List<ArchiveItem> = selectArchivesToDelete(
        ArchiveManager.getSortedArchives(item), config, System.currentTimeMillis()
    )
}

/**
 * [sortedArchives] newest first. Locked snapshots are never deleted and take no quota.
 *
 * - A: [VersionRetentionConfig.maxVersionCount] keeps the versions (`versionCode`) whose newest
 *   unlocked snapshot is among the most recent M versions; every unlocked snapshot of an
 *   older version is deleted.
 * - B + C: within each kept version, the newest `minSameVersionCount + extraRetentionCount`
 *   unlocked snapshots stay; beyond the first `minSameVersionCount`, those older than
 *   `extraRetentionDays` are deleted too.
 *
 * Snapshots without package info have no version and are left alone.
 */
internal fun selectArchivesToDelete(
    sortedArchives: List<ArchiveItem>,
    config: VersionRetentionConfig,
    now: Long,
): List<ArchiveItem> {
    val versionGroups = sortedArchives
        .filter { !it.metaInfo.isLocked && it.metaInfo.packageInfo != null }
        .groupBy { it.metaInfo.packageInfo.versionCode }
        .values.toList()
    val keptVersions = if (config.isMaxVersionCountEnabled) {
        versionGroups.take(config.maxVersionCount!!)
    } else {
        versionGroups
    }
    val toDelete = versionGroups.drop(keptVersions.size).flatten().toMutableList()

    val minSameVersionCount = if (config.isMinSameVersionCountEnabled()) config.minSameVersionCount!! else 0
    val extraRetentionCount = if (config.isExtraRetentionEnabled()) config.extraRetentionCount!! else 0
    val totalRetentionPerVersion = minSameVersionCount + extraRetentionCount
    val expiryTime = if (config.isExtraRetentionEnabled() && config.hasExtraRetentionExpiry()) {
        now - config.extraRetentionDays!! * 24L * 60 * 60 * 1000
    } else {
        null
    }
    for (archives in keptVersions) {
        val retained = if (totalRetentionPerVersion > 0) {
            toDelete += archives.drop(totalRetentionPerVersion)
            archives.take(totalRetentionPerVersion)
        } else {
            archives
        }
        if (expiryTime != null) {
            toDelete += retained.drop(minSameVersionCount).filter { it.metaInfo.makeTime < expiryTime }
        }
    }
    return toDelete
}
