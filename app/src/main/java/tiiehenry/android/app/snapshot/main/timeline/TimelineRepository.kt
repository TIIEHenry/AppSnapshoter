package tiiehenry.android.app.snapshot.main.timeline

import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.group.ArchivedApp
import tiiehenry.android.app.snapshot.group.SnapGroup
import tiiehenry.android.app.snapshot.main.launch.batch.ArchiveResolver
import java.time.Instant
import java.time.ZoneId

object TimelineRepository {

    fun query(
        groupList: List<SnapGroup>,
        range: TimeRange,
        groupName: (SnapGroup) -> String = { it.name },
    ): List<TimelineEntry> {
        return groupList.flatMap { group ->
            val appsSnapshot = group.apps
            appsSnapshot.mapNotNull { app ->
                val archiveSnapshot = app.archives.values
                val matching = archiveSnapshot
                    .filter { it.metaInfo.makeTime in range.startTime until range.endTimeExclusive }
                    .sortedByDescending { it.metaInfo.makeTime }
                if (matching.isEmpty()) return@mapNotNull null
                TimelineEntry(
                    key = TimelineEntryKey(group.id, app.appInfo.packageName, app.appInfo.userId),
                    appLabel = app.appInfo.label,
                    groupName = groupName(group),
                    iconFile = app.appInfo.archiveIconFile ?: app.iconFile,
                    matchingArchiveNames = matching.map { it.name },
                    matchingArchiveTimes = matching.map { it.metaInfo.makeTime }
                )
            }
        }.sortedByDescending { it.matchingArchiveTimes.first() }
    }

    fun defaultLast7Days(nowMillis: Long = System.currentTimeMillis()): TimeRange {
        return TimeRange(
            startTime = nowMillis - 7L * 24 * 60 * 60 * 1000,
            endTimeExclusive = nowMillis,
            preset = TimePreset.LAST_7_DAYS
        )
    }

    fun resolveTimeRange(
        preset: TimePreset,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): TimeRange {
        val nowMillis = now.toEpochMilli()
        val today = now.atZone(zone).toLocalDate()
        return when (preset) {
            TimePreset.TODAY -> {
                val start = today.atStartOfDay(zone).toInstant().toEpochMilli()
                val end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                TimeRange(start, end, preset)
            }
            TimePreset.YESTERDAY -> {
                val start = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val end = today.atStartOfDay(zone).toInstant().toEpochMilli()
                TimeRange(start, end, preset)
            }
            TimePreset.LAST_7_DAYS -> {
                TimeRange(nowMillis - 7L * 24 * 60 * 60 * 1000, nowMillis, preset)
            }
            TimePreset.LAST_30_DAYS -> {
                TimeRange(nowMillis - 30L * 24 * 60 * 60 * 1000, nowMillis, preset)
            }
            TimePreset.CUSTOM -> defaultLast7Days(nowMillis)
        }
    }

    /**
     * 把所选行按 (packageName, userId) 合成待恢复的应用。
     * 只在传入的行里挑快照；一行解析失败时用其余行，全部失败则该应用没有候选。
     */
    internal fun restoreSelection(
        entries: List<TimelineEntry>,
        groups: List<SnapGroup>,
        range: TimeRange,
    ): TimelineRestoreSelection {
        val rowsByApp = LinkedHashMap<Pair<String, Int>, MutableList<TimelineEntry>>()
        for (entry in entries) {
            val appKey = entry.key.packageName to entry.key.userId
            rowsByApp.getOrPut(appKey) { mutableListOf() }.add(entry)
        }
        val apps = rowsByApp.values.map { rows ->
            val candidates = ArrayList<TimelineRestoreCandidate>()
            for (row in rows) {
                val resolved = resolveEntry(row.key, groups, range) ?: continue
                val (app, archives) = resolved
                for (archive in archives) {
                    candidates += TimelineRestoreCandidate(row, app, archive)
                }
            }
            TimelineRestoreApp(rows.toList(), candidates)
        }
        return TimelineRestoreSelection(apps)
    }

    fun resolveArchive(
        archives: List<ArchiveItem>,
        strategy: RestoreStrategy
    ): ArchiveItem = ArchiveResolver.pick(archives, strategy)

    fun resolveEntry(
        key: TimelineEntryKey,
        groups: List<SnapGroup>,
        range: TimeRange
    ): Pair<ArchivedApp, List<ArchiveItem>>? {
        val group = groups.find { it.id == key.groupId } ?: return null
        val app = group.apps.find {
            it.appInfo.packageName == key.packageName && it.appInfo.userId == key.userId
        } ?: return null
        val matching = app.archives.values
            .filter { it.metaInfo.makeTime in range.startTime until range.endTimeExclusive }
            .sortedByDescending { it.metaInfo.makeTime }
        if (matching.isEmpty()) return null
        return app to matching
    }
}

internal data class TimelineRestoreCandidate(
    val entry: TimelineEntry,
    val app: ArchivedApp,
    val archive: ArchiveItem,
)

internal data class TimelineRestoreApp(
    val entries: List<TimelineEntry>,
    val candidates: List<TimelineRestoreCandidate>,
) {
    fun pick(strategy: RestoreStrategy): TimelineRestoreCandidate? {
        if (candidates.isEmpty()) return null
        val picked = ArchiveResolver.pick(candidates.map { it.archive }, strategy)
        return candidates.first { it.archive === picked }
    }
}

internal data class TimelineRestorePlan(
    val targets: List<TimelineRestoreCandidate>,
    val stale: List<TimelineEntry>,
)

internal data class TimelineRestoreSelection(
    val apps: List<TimelineRestoreApp>,
) {
    val appCount: Int get() = apps.size
    val multiSnapshotAppCount: Int get() = apps.count { it.candidates.size > 1 }

    fun plan(strategy: RestoreStrategy): TimelineRestorePlan {
        val targets = ArrayList<TimelineRestoreCandidate>(apps.size)
        val stale = ArrayList<TimelineEntry>()
        for (app in apps) {
            val picked = app.pick(strategy)
            if (picked == null) stale += app.entries.first() else targets += picked
        }
        return TimelineRestorePlan(targets, stale)
    }
}
