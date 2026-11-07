package tiiehenry.android.app.snapshot.main.launch.batch

import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.group.ArchivedApp

object RestoreRecordWriter {

    fun onRestoreSuccess(archivedApp: ArchivedApp, archiveItem: ArchiveItem) {
        val record = recordOf(archiveItem, System.currentTimeMillis()) ?: return
        RestoreRecordStore.put(
            group = archivedApp.group,
            packageName = archiveItem.appInfo.packageName,
            userId = archiveItem.appInfo.userId,
            record = record
        )
    }

    internal fun recordOf(archiveItem: ArchiveItem, restoredAt: Long): RestoreRecord? {
        if (archiveItem.name.isBlank()) return null
        return RestoreRecord(
            restoredAt = restoredAt,
            archiveName = archiveItem.name,
            archiveMakeTime = archiveItem.metaInfo.makeTime
        )
    }
}
