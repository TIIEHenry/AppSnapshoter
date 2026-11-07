package tiiehenry.android.app.snapshot.utils

import org.junit.Assert.assertEquals
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.restore.ApkInstaller

/** 验收：r03-2。 */
class InstalledApkPathsTest {
    @Test fun `public paths are used when present`() {
        assertEquals(
            listOf("/pub/base.apk", "/pub/split_a.apk"),
            ApksUtil.installedApkPaths("/pub/base.apk", "/src/base.apk", arrayOf("/pub/split_a.apk"), arrayOf("/src/split_a.apk")),
        )
    }

    @Test fun `source paths fill in when public paths are missing`() {
        assertEquals(
            listOf("/src/base.apk", "/src/split_a.apk"),
            ApksUtil.installedApkPaths(null, "/src/base.apk", null, arrayOf("/src/split_a.apk")),
        )
    }

    @Test fun `size, digest and packing see the same list for either field set`() {
        val fromPublic = ApksUtil.installedApkPaths("/a/base.apk", null, arrayOf("/a/s.apk"), null)
        val fromSource = ApksUtil.installedApkPaths(null, "/a/base.apk", null, arrayOf("/a/s.apk"))
        assertEquals(fromPublic, fromSource)
        assertEquals(emptyList<String>(), ApksUtil.installedApkPaths(null, null, null, null))
    }

    @Test fun `extracted APKs install base first then by file name`() {
        val listed = mutableListOf("/t/split_z.apk", "/t/sub/split_b.apk", "/t/base.apk", "/t/split_a.apk")
        listed.sortWith(ApkInstaller.installOrder)
        assertEquals(listOf("/t/base.apk", "/t/split_a.apk", "/t/sub/split_b.apk", "/t/split_z.apk"), listed)
    }
}
