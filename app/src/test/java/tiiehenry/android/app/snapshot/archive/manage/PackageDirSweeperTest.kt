package tiiehenry.android.app.snapshot.archive.manage

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.MemoryArchiveFs
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.SnapshotManifests
import tiiehenry.android.app.snapshot.archive.readSnapshotManifest
import tiiehenry.android.app.snapshot.archive.sharedApkReferencedOnDisk

// 验收：AS-30.2、AS-30.3。
class PackageDirSweeperTest {
    private val fs = MemoryArchiveFs().install()
    private val pkg = "/g/com.a"
    private val now = 10L * SWEEP_MIN_AGE_MS
    private val old = now - SWEEP_MIN_AGE_MS - 1
    private val discarded = mutableListOf<Triple<Long, String, Long>>()

    init {
        fs.mkdirs(pkg)
        fs.defaultMtime = old
    }

    @After fun reset() = MetaInfoHelper.resetTextIo()

    private fun sweep() = sweepPackageDir(fs, pkg, now, discardApk = { v, s, size -> discarded += Triple(v, s, size) })

    private fun manifestJson(packageName: String = "com.a", formatVersion: Int = 1, withApk: Boolean = true): String {
        val items = if (withApk) "[\"apk.json\",\"user.json\"]" else "[\"user.json\"]"
        return "{\"formatVersion\":$formatVersion,\"packageInfo\":{\"packageName\":\"$packageName\"," +
            "\"versionCode\":3,\"size\":9,\"apkDigest\":\"AB\"},\"dataItems\":$items,\"makeTime\":5}"
    }

    private fun dir(name: String, vararg files: Pair<String, String>): String {
        val path = "$pkg/$name"
        fs.mkdirs(path)
        files.forEach { (file, text) -> fs.write("$path/$file", text) }
        return path
    }

    @Test fun `stale pending snapshot without a manifest is deleted`() {
        val pending = dir(".snapshot-1.pending", "user.tar.zst" to "x")
        val report = sweep()
        assertEquals(listOf(".snapshot-1.pending"), report.removedPending)
        assertFalse(fs.exists(pending))
        assertTrue(discarded.isEmpty())
    }

    @Test fun `pending snapshot with a recent payload write is left alone`() {
        val pending = dir(".snapshot-1.pending", "user.tar.zst" to "x")
        fs.mtimes["$pending/user.tar.zst"] = now - 1000
        assertTrue(sweep().removedPending.isEmpty())
        assertTrue(fs.exists(pending))
    }

    @Test fun `unknown modification time is not old`() {
        val pending = dir(".snapshot-1.pending")
        fs.mtimes[pending] = 0L
        sweep()
        assertTrue(fs.exists(pending))
    }

    @Test fun `stale pending snapshot that packed an APK hands its shared APK to reclaim`() {
        dir(".snapshot-1.pending", MetaInfoHelper.PENDING_META_INFO_FILE_NAME to manifestJson())
        sweep()
        assertEquals(listOf(Triple(3L, "9-ab", 9L)), discarded)
    }

    @Test fun `pending snapshot without the APK item or of another package does not reclaim`() {
        dir(".snapshot-1.pending", MetaInfoHelper.PENDING_META_INFO_FILE_NAME to manifestJson(withApk = false))
        dir(".snapshot-2.pending", MetaInfoHelper.PENDING_META_INFO_FILE_NAME to manifestJson(packageName = "com.b"))
        assertEquals(2, sweep().removedPending.size)
        assertTrue(discarded.isEmpty())
    }

    @Test fun `snapshot left between the two commit renames is published`() {
        val snap = dir("20260101_000000_000", MetaInfoHelper.PENDING_META_INFO_FILE_NAME to manifestJson())
        val report = sweep()
        assertEquals(listOf("20260101_000000_000"), report.published)
        assertEquals(manifestJson(), fs.read("$snap/${MetaInfoHelper.META_INFO_FILE_NAME}"))
        assertFalse(fs.exists("$snap/${MetaInfoHelper.PENDING_META_INFO_FILE_NAME}"))
    }

    @Test fun `half-committed snapshot that is recent, foreign or newer is not published`() {
        val recent = dir("recent", MetaInfoHelper.PENDING_META_INFO_FILE_NAME to manifestJson())
        fs.mtimes[recent] = now
        dir("foreign", MetaInfoHelper.PENDING_META_INFO_FILE_NAME to manifestJson(packageName = "com.b"))
        dir("newer", MetaInfoHelper.PENDING_META_INFO_FILE_NAME to manifestJson(formatVersion = SnapshotManifests.FORMAT_VERSION + 1))
        dir("corrupt", MetaInfoHelper.PENDING_META_INFO_FILE_NAME to "{")
        val report = sweep()
        assertTrue(report.published.isEmpty())
        assertEquals(setOf("foreign", "newer", "corrupt"), report.kept.toSet())
        listOf("recent", "foreign", "newer", "corrupt").forEach {
            assertFalse(fs.exists("$pkg/$it/${MetaInfoHelper.META_INFO_FILE_NAME}"))
        }
    }

    @Test fun `interrupted manifest update is recovered from the backup`() {
        val snap = dir("snap", SnapshotManifests.BACKUP_NAME to manifestJson(), SnapshotManifests.TEMP_NAME to "partial")
        assertEquals(listOf("snap"), sweep().recovered)
        assertEquals(manifestJson(), fs.read("$snap/${MetaInfoHelper.META_INFO_FILE_NAME}"))
        assertFalse(fs.exists("$snap/${SnapshotManifests.TEMP_NAME}"))
    }

    @Test fun `committed snapshot only loses leftover temp and backup files`() {
        val snap = dir(
            "snap",
            MetaInfoHelper.META_INFO_FILE_NAME to manifestJson(),
            SnapshotManifests.BACKUP_NAME to "old",
            SnapshotManifests.TEMP_NAME to "partial",
            "user.tar.zst" to "payload",
        )
        val report = sweep()
        assertEquals(SweepReport(), report)
        assertEquals(setOf("meta-info.json", "user.tar.zst"), fs.listDir(snap).toSet())
    }

    @Test fun `only stale empty directories go and other manifest-less entries stay`() {
        dir("empty")
        val recentEmpty = dir("recent-empty")
        fs.mtimes[recentEmpty] = now
        dir("user-stuff", "notes.txt" to "keep")
        dir(".stfolder")
        dir(".stversions", "old" to "v")
        dir("apks/3", "9-ab.json" to "{}")
        dir("instances")
        fs.write("$pkg/com.a.png", "icon")
        val report = sweep()
        assertEquals(listOf("empty"), report.removedEmpty)
        assertEquals(setOf("recent-empty", "user-stuff"), report.kept.toSet())
        listOf("recent-empty", "user-stuff", ".stfolder", ".stversions", "apks", "instances", "com.a.png").forEach {
            assertTrue(it, fs.exists("$pkg/$it"))
        }
    }

    @Test fun `manifest-less directory keeps shared APKs until the sweep removes it`() {
        val empty = dir("empty")
        fun referenced() = sharedApkReferencedOnDisk(
            entries = { fs.listDirOrNull(pkg) },
            manifestOf = { readSnapshotManifest(fs, "$pkg/$it") },
            versionCode = 3L,
            stem = "9-ab",
        )
        fs.mtimes[empty] = now
        sweep()
        assertTrue(referenced())
        fs.mtimes.remove(empty)
        sweep()
        assertFalse(referenced())
    }

    @Test fun `unreadable package directory does nothing`() {
        assertEquals(SweepReport(), sweepPackageDir(fs, "/missing", now, discardApk = { _, _, _ -> error("unused") }))
    }
}
