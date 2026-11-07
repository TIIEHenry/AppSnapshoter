package tiiehenry.android.app.snapshot.archive.manage

import org.junit.Assert.assertEquals
import org.junit.Test
import tiiehenry.android.app.snapshot.app.AppInfo
import tiiehenry.android.app.snapshot.archive.ArchiveItem
import tiiehenry.android.app.snapshot.archive.bean.MetaInfo
import tiiehenry.android.app.snapshot.archive.bean.MetaPackageInfo
import tiiehenry.android.app.snapshot.config.VersionRetentionConfig
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubAppManager
import tiiehenry.android.app.snapshot.main.launch.batch.BatchTestStubFileSystem

/** 验收：r03-5、AS-15.1、AS-15.2。 */
class RetentionPolicyExecutorTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 100 * day
    private val appInfo = AppInfo(BatchTestStubFileSystem, BatchTestStubAppManager, "com.a", 0)

    private fun snap(name: String, versionCode: Long, makeTime: Long, locked: Boolean = false): ArchiveItem {
        val pkg = MetaPackageInfo("A", "com.a", versionCode, "v$versionCode", 0L, 0, 0L, 0L)
        val meta = MetaInfo(pkg, 0, "", emptyList(), null, emptyList(), makeTime, locked)
        return ArchiveItem(meta, appInfo, name, "/g/com.a/$name", emptyList())
    }

    private fun config(max: Int? = null, min: Int? = null, extra: Int? = null, days: Int = 0) =
        VersionRetentionConfig().apply {
            enabled = true
            maxVersionCount = max
            minSameVersionCount = min
            extraRetentionCount = extra
            extraRetentionDays = days
        }

    private fun deleted(archives: List<ArchiveItem>, config: VersionRetentionConfig) =
        selectArchivesToDelete(archives.sortedByDescending { it.metaInfo.makeTime }, config, now)
            .map { it.name }.sorted()

    @Test fun `older version survives when the newest version has M snapshots`() {
        val archives = listOf(
            snap("v2a", 2, now - 1), snap("v2b", 2, now - 2), snap("v2c", 2, now - 3),
            snap("v1a", 1, now - 10), snap("v1b", 1, now - 11), snap("v1c", 1, now - 12),
        )
        assertEquals(listOf("v1c", "v2c"), deleted(archives, config(max = 3, min = 2)))
    }

    @Test fun `max versions drops whole older versions`() {
        val archives = listOf(snap("v3", 3, now - 1), snap("v2", 2, now - 2), snap("v1a", 1, now - 3), snap("v1b", 1, now - 4))
        assertEquals(listOf("v1a", "v1b"), deleted(archives, config(max = 2)))
    }

    @Test fun `single version keeps K plus E even when that exceeds M`() {
        val archives = (1..6).map { snap("s$it", 1, now - it) }
        assertEquals(listOf("s5", "s6"), deleted(archives, config(max = 2, min = 3, extra = 1)))
    }

    @Test fun `expired extra snapshots go but never below K`() {
        val archives = listOf(
            snap("new", 1, now - 1), snap("oldK", 1, now - 50 * day),
            snap("oldE1", 1, now - 40 * day), snap("freshE", 1, now - 2),
        ).sortedByDescending { it.metaInfo.makeTime }
        // newest first: new, freshE, oldE1, oldK. K = 2 keeps new and freshE.
        assertEquals(listOf("oldE1", "oldK"), deleted(archives, config(min = 2, extra = 2, days = 30)))
    }

    @Test fun `locked snapshots are kept and do not use a version slot`() {
        val archives = listOf(
            snap("v3locked", 3, now - 1, locked = true),
            snap("v2", 2, now - 2), snap("v1", 1, now - 3),
        )
        assertEquals(listOf("v1"), deleted(archives, config(max = 1)))
    }

    @Test fun `snapshot without package info is left alone`() {
        val broken = snap("broken", 1, now - 1).also { it.metaInfo.packageInfo = null }
        val archives = listOf(broken, snap("v1a", 1, now - 2), snap("v1b", 1, now - 3))
        assertEquals(listOf("v1b"), deleted(archives, config(min = 1)))
    }
}
