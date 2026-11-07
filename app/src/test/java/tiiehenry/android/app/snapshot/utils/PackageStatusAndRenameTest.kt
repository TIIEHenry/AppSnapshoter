package tiiehenry.android.app.snapshot.utils

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.main.launch.group.item.PackageStatus

/** 验收：r06-5、AS-05.3。 */
class PackageStatusAndRenameTest {
    @Test fun `only a newer snapshot version offers an update`() {
        assertEquals(PackageStatus.CAN_UPDATE, AppStatusHelper.resolvePackageStatus(true, 5L, 6L))
        assertEquals(PackageStatus.INSTALLED, AppStatusHelper.resolvePackageStatus(true, 6L, 6L))
        assertEquals(PackageStatus.INSTALLED, AppStatusHelper.resolvePackageStatus(true, 7L, 6L))
        assertEquals(PackageStatus.INSTALLED, AppStatusHelper.resolvePackageStatus(true, null, 6L))
        assertEquals(PackageStatus.INSTALLED, AppStatusHelper.resolvePackageStatus(true, 5L, null))
        assertEquals(PackageStatus.NOT_INSTALLED, AppStatusHelper.resolvePackageStatus(false, 5L, 6L))
    }

    @Test fun `rename rejects layout names, leading dots and surrounding spaces`() {
        for (name in listOf("apks", "instances", ".hidden", ".", "..", " a", "a ", "", "a/b", "a\\b")) {
            assertFalse(name, ArchiveRenameHelper.isValidArchiveName(name))
        }
        assertTrue(ArchiveRenameHelper.isValidArchiveName("20260101_before update"))
    }

    @Test fun `suspension is released before the package op ends`() = runBlocking {
        val events = mutableListOf<String>()
        releaseSuspensionThenEndOp(release = { events += "release" }, endOp = { events += "end" })
        assertEquals(listOf("release", "end"), events)
    }

    @Test fun `package op still ends when the release throws`() {
        var ended = false
        assertThrows(IllegalStateException::class.java) {
            runBlocking { releaseSuspensionThenEndOp(release = { error("binder") }, endOp = { ended = true }) }
        }
        assertTrue(ended)
    }
}
