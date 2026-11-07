package tiiehenry.android.snapshot.provider.filesystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tiiehenry.android.snapshot.provider.filesystem.ExtraItemTargets.Rejection

/** 验收：AS-06.1、AS-06.2、AS-06.3 共用的允许域判断，以及 AS-06.6 的 root 解压入口并集规则。 */
class ExtraItemTargetsTest {
    private val pkg = "com.example"
    private val archive = "/storage/emulated/0/Android/snapshot/group/$pkg/20261107_000000_000"

    private fun check(path: String, userId: Int = 0, archiveDir: String? = archive) =
        ExtraItemTargets.check(path, userId, pkg, archiveDir)

    private fun assertAllowed(path: String, userId: Int = 0) = assertNull(path, check(path, userId))

    private fun assertRejected(expected: Rejection, path: String, userId: Int = 0) =
        assertEquals(path, expected, check(path, userId))

    @Test fun `shared storage and own private directories are allowed`() {
        listOf(
            "/storage/emulated/0/Download/x",
            "/sdcard/tencent/MicroMsg",
            "/data/user/0/$pkg/files/a",
            "/data/user_de/0/$pkg/databases",
            "/data/data/$pkg/shared_prefs",
            "/storage/emulated/0/Android/data/$pkg/files",
            "/storage/emulated/0/Android/obb/$pkg/main.obb",
            "/storage/emulated/0/Android/media/other/x",
            "/storage/emulated/0/Android/snapshot/other-group",
            "/storage/self/primary/Download/x",
            "/storage/emulated/0/Download/x/",
            "/storage/emulated/0//Download//x",
        ).forEach { assertAllowed(it) }
    }

    @Test fun `system and root-only locations are rejected`() {
        listOf(
            "/data/system/users/0",
            "/data/adb/modules",
            "/data/misc/x",
            "/data/local/tmp/as06",
            "/system/etc/hosts",
            "/vendor/lib",
            "/mnt/user/0/emulated/0/Download",
            "/storage/ABCD-1234/Download",
            "/storage/emulated",
            "/data/user",
            "/",
        ).forEach { assertRejected(Rejection.OUTSIDE_DOMAIN, it) }
    }

    @Test fun `storage root and the four Android containers are rejected`() {
        listOf(
            "/storage/emulated/0",
            "/sdcard",
            "/storage/emulated/0/Android",
            "/storage/emulated/0/Android/data",
            "/storage/emulated/0/Android/obb",
            "/storage/emulated/0/Android/media",
            "/data/media/0/Android/data",
        ).forEach { assertRejected(Rejection.STORAGE_CONTAINER, it) }
    }

    @Test fun `other packages under Android data and obb are rejected`() {
        listOf(
            "/storage/emulated/0/Android/data/other",
            "/storage/emulated/0/Android/data/other/files",
            "/storage/emulated/0/Android/obb/other",
            "/data/media/0/Android/data/other/files",
        ).forEach { assertRejected(Rejection.OTHER_PACKAGE, it) }
    }

    @Test fun `case variants on casefolded shared storage are judged like the canonical name`() {
        assertRejected(Rejection.STORAGE_CONTAINER, "/storage/emulated/0/android")
        assertRejected(Rejection.STORAGE_CONTAINER, "/storage/emulated/0/ANDROID/DATA")
        assertRejected(Rejection.OTHER_PACKAGE, "/storage/emulated/0/android/Data/other/files")
        assertAllowed("/storage/emulated/0/android/data/COM.EXAMPLE/files")
    }

    @Test fun `other packages and the package directories themselves are rejected`() {
        assertRejected(Rejection.OTHER_PACKAGE, "/data/user/0/other")
        assertRejected(Rejection.OTHER_PACKAGE, "/data/user/0/other/files")
        assertRejected(Rejection.OTHER_PACKAGE, "/data/user_de/0/other/files")
        assertRejected(Rejection.OTHER_PACKAGE, "/data/data/other/files")
        assertRejected(Rejection.OTHER_PACKAGE, "/data/user/0/COM.EXAMPLE/files")
        assertRejected(Rejection.PACKAGE_DIR, "/data/user/0/$pkg")
        assertRejected(Rejection.PACKAGE_DIR, "/data/user_de/0/$pkg/")
        assertRejected(Rejection.PACKAGE_DIR, "/data/data/$pkg")
    }

    @Test fun `aliases resolve to the group user only`() {
        assertRejected(Rejection.OTHER_USER, "/storage/emulated/1/Download")
        assertRejected(Rejection.OTHER_USER, "/data/media/10/Download")
        assertRejected(Rejection.OTHER_USER, "/data/user/10/$pkg/files")
        assertAllowed("/storage/emulated/10/Download", userId = 10)
        assertAllowed("/data/media/10/Download", userId = 10)
        assertAllowed("/data/user/10/$pkg/files", userId = 10)
        assertAllowed("/sdcard/Download", userId = 10)
        assertRejected(Rejection.OTHER_USER, "/storage/self/primary/Download", userId = 10)
        assertRejected(Rejection.OTHER_USER, "/data/data/$pkg/files", userId = 10)
        assertRejected(Rejection.OUTSIDE_DOMAIN, "/storage/emulated/00/Download")
        assertRejected(Rejection.OUTSIDE_DOMAIN, "/storage/emulated/-1/Download")
        assertRejected(Rejection.OUTSIDE_DOMAIN, "/storage/emulated/obb/x")
    }

    @Test fun `dot components, relative paths and NUL are malformed`() {
        listOf(
            "/sdcard/../data/system",
            "/storage/emulated/0/Download/../../../data/adb",
            "/storage/emulated/0/Download/../Music",
            "/data/user/0/$pkg/../other/files",
            "/storage/emulated/0/./Download",
            "storage/emulated/0/Download",
            "Download",
            "",
            "/storage/emulated/0/Download\u0000/x",
        ).forEach { assertRejected(Rejection.MALFORMED, it) }
    }

    @Test fun `the archive directory and its ancestors are rejected under any alias`() {
        listOf(
            archive,
            "/storage/emulated/0/Android/snapshot",
            "/storage/emulated/0/Android/snapshot/group",
            "/storage/emulated/0/Android/snapshot/group/$pkg",
            "/sdcard/Android/snapshot/group/$pkg",
            "/data/media/0/Android/snapshot",
            "/storage/emulated/0/android/SNAPSHOT/group",
        ).forEach { assertRejected(Rejection.ARCHIVE_ANCESTOR, it) }
        assertAllowed("$archive/inside")
        assertAllowed("/storage/emulated/0/Android/snapshot/group/other.pkg")
        assertNull(check("/storage/emulated/0/Android/snapshot", archiveDir = null))
    }

    @Test fun `an archive outside the alias table does not block shared storage paths`() {
        assertNull(check("/storage/emulated/0/Download/x", archiveDir = "/storage/ABCD-1234/snapshot/g/$pkg/a"))
    }

    @Test fun `without a package no private directory or package container is allowed`() {
        assertEquals(Rejection.OTHER_PACKAGE, ExtraItemTargets.check("/data/user/0/x/files", 0, ""))
        assertEquals(Rejection.OTHER_PACKAGE, ExtraItemTargets.check("/storage/emulated/0/Android/data/x/f", 0, ""))
        assertNull(ExtraItemTargets.check("/storage/emulated/0/Download/x", 0, ""))
    }

    // ---------- root extraction entry ----------

    @Test fun `extraction scratch beside every restore target is allowed`() {
        listOf(
            "/data/user/0/.com.example.extract-1",
            "/data/user_de/10/.com.example.extract-1",
            "/data/data/.com.example.extract-1",
            "/data/media/0/Android/data/.com.example.extract-1",
            "/data/media/0/Android/obb/.other.extract-1",
            "/storage/emulated/0/Download/..snapshot-restore-1.extract-2",
            "/storage/emulated/0/.Download.extract-1",
            "/data/user/0/tiiehenry.android.app.snapshot/cache/.apk-1.extract-2",
            "/data/user/0/other/files/.a.extract-1",
            "/sdcard/Download/x",
            "/storage/self/primary/Download/x",
        ).forEach { assertNull(it, ExtraItemTargets.checkExtractionTarget(it)) }
    }

    @Test fun `extraction outside the union domain is rejected`() {
        mapOf(
            "/data/system/users/0" to Rejection.OUTSIDE_DOMAIN,
            "/data/adb/modules" to Rejection.OUTSIDE_DOMAIN,
            "/data/local/tmp/as06" to Rejection.OUTSIDE_DOMAIN,
            "/data/user/0" to Rejection.PACKAGE_DIR,
            "/data/data" to Rejection.PACKAGE_DIR,
            "/storage/emulated/0" to Rejection.STORAGE_CONTAINER,
            "/data/media/0/Android" to Rejection.STORAGE_CONTAINER,
            "/storage/emulated/0/Android/data" to Rejection.STORAGE_CONTAINER,
            "/data/user/0/x/../../../system" to Rejection.MALFORMED,
            "relative" to Rejection.MALFORMED,
        ).forEach { (path, expected) -> assertEquals(path, expected, ExtraItemTargets.checkExtractionTarget(path)) }
    }
}
