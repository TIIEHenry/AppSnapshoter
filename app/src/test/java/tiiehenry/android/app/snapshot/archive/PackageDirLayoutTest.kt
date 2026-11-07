package tiiehenry.android.app.snapshot.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.make.APK_STAGING_DIR
import tiiehenry.android.app.snapshot.instance.InstancePaths
import tiiehenry.android.app.snapshot.utils.ArchiveRenameHelper
import java.util.UUID

// 验收：AS-30.1。
class PackageDirLayoutTest {
    @Test fun `reserved names are the shared APK and instance roots`() {
        assertTrue(PackageDirLayout.isReserved("apks"))
        assertTrue(PackageDirLayout.isReserved("instances"))
        assertFalse(PackageDirLayout.isReserved("20260101_000000_000"))
        assertEquals(PackageDirLayout.APKS_DIR, SharedApks.DIR_NAME)
        assertEquals(PackageDirLayout.INSTANCES_DIR, InstancePaths.ROOT_DIR)
        assertEquals(PackageDirLayout.COMMITTING_SUFFIX, InstancePaths.COMMITTING_SUFFIX)
        assertEquals(PackageDirLayout.APK_STAGING_DIR, APK_STAGING_DIR)
    }

    @Test fun `snapshot candidates exclude reserved and dot names`() {
        assertTrue(PackageDirLayout.mayBeSnapshot("my snapshot"))
        assertFalse(PackageDirLayout.mayBeSnapshot("apks"))
        assertFalse(PackageDirLayout.mayBeSnapshot(".snapshot-x.pending"))
        assertFalse(PackageDirLayout.mayBeSnapshot(".stfolder"))
    }

    @Test fun `pending names round-trip and other dot names are not pending`() {
        val name = PackageDirLayout.newPendingName(UUID.fromString("00000000-0000-0000-0000-000000000001"))
        assertEquals(".snapshot-00000000-0000-0000-0000-000000000001.pending", name)
        assertTrue(PackageDirLayout.isPendingSnapshot(name))
        assertFalse(PackageDirLayout.isPendingSnapshot(".snapshot-.pending"))
        assertFalse(PackageDirLayout.isPendingSnapshot(".snapshot-x"))
        assertFalse(PackageDirLayout.isPendingSnapshot(".stversions"))
        assertFalse(PackageDirLayout.isPendingSnapshot("snapshot-x.pending"))
    }

    @Test fun `paths derive from the package directory`() {
        assertEquals("/g/com.a/apks/7", PackageDirLayout.apkVersionDir("/g/com.a", 7L))
        assertEquals(SharedApks.dir("/g/com.a", 7L), PackageDirLayout.apkVersionDir("/g/com.a", 7L))
        assertEquals("/g/com.a/apks", PackageDirLayout.apksDir("/g/com.a"))
        assertEquals("/g/com.a/instances", PackageDirLayout.instancesDir("/g/com.a"))
        assertEquals("/g/com.a/.snapshot-1.pending/.apk-staging", PackageDirLayout.apkStagingDir("/g/com.a/.snapshot-1.pending"))
    }

    @Test fun `rename refuses names the layout reserves`() {
        assertFalse(ArchiveRenameHelper.isValidArchiveName("apks"))
        assertFalse(ArchiveRenameHelper.isValidArchiveName("instances"))
        assertFalse(ArchiveRenameHelper.isValidArchiveName(".snapshot-1.pending"))
        assertTrue(ArchiveRenameHelper.isValidArchiveName("before update"))
    }
}
