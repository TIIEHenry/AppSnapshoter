package tiiehenry.android.app.snapshot.archive.manage
// 验收：AS-51.1。

import org.junit.Assert.*
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.MemoryArchiveFs
import tiiehenry.android.snapshot.file.IFileSystem
import java.nio.file.Paths

class ArchiveDeletionTest {
    @Test fun `failed deletion preserves referenced APK`() {
        var cleaned = false
        assertFalse(deleteArchiveThenCleanup({ false }, { cleaned = true }))
        assertFalse(cleaned)
    }

    @Test fun `throwing filesystem preserves referenced APK`() {
        var cleaned = false
        assertFalse(deleteArchiveThenCleanup({ error("read-only") }, { cleaned = true }))
        assertFalse(cleaned)
    }

    @Test fun `successful deletion permits APK cleanup`() {
        var cleaned = false
        assertTrue(deleteArchiveThenCleanup({ true }, { cleaned = true }))
        assertTrue(cleaned)
    }

    @Test fun `clear-all is false when any deletion is false`() {
        assertFalse(clearedArchivesSucceeded(listOf(true, false)))
        assertFalse(clearedArchivesSucceeded(listOf(false)))
    }

    @Test fun `clear-all is true when every deletion is true or nothing is deleted`() {
        assertTrue(clearedArchivesSucceeded(listOf(true, true)))
        assertTrue(clearedArchivesSucceeded(emptyList()))
    }

    @Test fun `complete deletion is false when the package directory deletion is false`() {
        assertFalse(completeAppDeletionSucceeded(packageDirDeleted = false, iconInsidePackageDir = false, iconDeleted = true))
        assertFalse(completeAppDeletionSucceeded(packageDirDeleted = false, iconInsidePackageDir = true, iconDeleted = false))
    }

    @Test fun `icon outside the package directory succeeds only when both deletions succeed`() {
        assertFalse(iconResidesInPackageDir("/data/pkg", "/data/other/icon.png"))
        assertTrue(completeAppDeletionSucceeded(packageDirDeleted = true, iconInsidePackageDir = false, iconDeleted = true))
        assertFalse(completeAppDeletionSucceeded(packageDirDeleted = true, iconInsidePackageDir = false, iconDeleted = false))
    }

    @Test fun `icon inside the package directory ignores a later false icon deletion`() {
        assertTrue(iconResidesInPackageDir("/data/pkg", "/data/pkg/icon.png"))
        assertTrue(completeAppDeletionSucceeded(packageDirDeleted = true, iconInsidePackageDir = true, iconDeleted = false))
    }

    @Test fun `package directory with an instance slot is kept`() {
        val fs = MemoryArchiveFs()
        val pkg = seededPackage(fs)
        fs.mkdirs("$pkg/instances/abc")
        fs.write("$pkg/instances/abc/instance.json", "{}")
        assertEquals(ArchiveMutation.HasInstances, deleteAppIfNoInstances(fs, pkg, "$pkg/icon.png"))
        assertTrue(fs.exists("$pkg/instances/abc/instance.json"))
        assertTrue(fs.exists("$pkg/apks/7/keep.tar.zst"))
        assertTrue(fs.exists("$pkg/snap/meta-info.json"))
        assertTrue(fs.exists("$pkg/icon.png"))
    }

    @Test fun `a committing slot blocks complete deletion`() {
        val fs = MemoryArchiveFs()
        val pkg = seededPackage(fs)
        fs.mkdirs("$pkg/instances/abc.committing")
        fs.write("$pkg/instances/abc.committing/instance.json", "{}")
        assertEquals(ArchiveMutation.HasInstances, deleteAppIfNoInstances(fs, pkg, "$pkg/icon.png"))
        assertTrue(fs.exists("$pkg/instances/abc.committing/instance.json"))
        assertTrue(fs.exists("$pkg/apks/7/keep.tar.zst"))
        assertTrue(fs.exists("$pkg/snap/meta-info.json"))
        assertTrue(fs.exists("$pkg/icon.png"))
    }

    @Test fun `an unreadable instances directory blocks complete deletion`() {
        val fs = MemoryArchiveFs()
        val pkg = seededPackage(fs)
        fs.mkdirs("$pkg/instances")
        val blocking = object : IFileSystem by fs {
            override fun listDirOrNull(path: String): MutableList<String>? {
                if (Paths.get(path).normalize() == Paths.get("$pkg/instances").normalize()) return null
                return fs.listDirOrNull(path)
            }
        }
        assertEquals(ArchiveMutation.HasInstances, deleteAppIfNoInstances(blocking, pkg, "$pkg/icon.png"))
        assertTrue(fs.exists("$pkg/instances"))
        assertTrue(fs.exists("$pkg/apks/7/keep.tar.zst"))
        assertTrue(fs.exists("$pkg/snap/meta-info.json"))
        assertTrue(fs.exists("$pkg/icon.png"))
    }

    @Test fun `complete deletion removes the package directory when there is no instances directory`() {
        val fs = MemoryArchiveFs()
        val pkg = seededPackage(fs)
        fs.mkdirs("/icons")
        fs.write("/icons/a.png", "icon")
        assertEquals(ArchiveMutation.Done(true), deleteAppIfNoInstances(fs, pkg, "/icons/a.png"))
        assertFalse(fs.exists(pkg))
        assertFalse(fs.exists("/icons/a.png"))
    }

    private fun seededPackage(fs: MemoryArchiveFs, pkg: String = "/g/com.a"): String {
        fs.mkdirs("$pkg/snap")
        fs.write("$pkg/snap/meta-info.json", "{}")
        fs.mkdirs("$pkg/apks/7")
        fs.write("$pkg/apks/7/keep.tar.zst", "apk")
        fs.write("$pkg/icon.png", "icon")
        return pkg
    }
}
