package tiiehenry.android.app.snapshot.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 验收：AS-42.1、AS-42.2、AS-40.2。 */
class PackageDirOwnershipTest {

    @Test fun `a package directory belongs only to the group whose root is its parent`() {
        assertTrue(packageDirInGroup("/sdcard/AppSnapshotVerify/group/com.a", "/sdcard/AppSnapshotVerify/group"))
        assertTrue(packageDirInGroup("/sdcard/AppSnapshotVerify/group/com.a", "/sdcard/AppSnapshotVerify/group/"))
        assertFalse(packageDirInGroup("/sdcard/AppSnapshotVerify/group/com.a", "/sdcard/AsyncStudio/snaptest"))
    }

    @Test fun `a prefix of the root, a deeper path or the root itself do not count`() {
        assertFalse(packageDirInGroup("/g/dvgroup/com.a", "/g/dv"))
        assertFalse(packageDirInGroup("/g/root/sub/com.a", "/g/root"))
        assertFalse(packageDirInGroup("/g/root", "/g/root"))
    }

    @Test fun `blank or relative paths never match`() {
        assertFalse(packageDirInGroup("", "/g/root"))
        assertFalse(packageDirInGroup("/g/root/com.a", " "))
        assertFalse(packageDirInGroup("root/com.a", "root"))
    }

    @Test fun `snapshot creation and retention check the group before touching anything`() {
        val creator = source("main/launch/makearchive/SnapshotCreator.kt")
        assertBefore(creator, "packageDirInGroup(packageDir, groupRoot)", "beginSnapshotPackageOp(")
        val retention = source("archive/manage/RetentionPolicyExecutor.kt")
        assertBefore(retention, "packageDirInGroup(item.packageDir, groupConfig.rootPath)", "analyzeArchivesToDelete(item, config)")
    }

    @Test fun `grid cells take the group from the app they show, not from the reusable card`() {
        val adapter = source("main/launch/GroupItemAdapter.kt")
        assertFalse(Regex("""val group\s+get\(\)\s*=\s*adapter\.group""").containsMatchIn(adapter))
        assertTrue("snapshotViewModel.resolveGroup(item.group.id, item.group)" in adapter)
        assertTrue("holder.adapter = this" in adapter)
        val groups = source("main/launch/GroupsAdapter.kt")
        val companion = groups.substringAfter("companion object {").substringBefore("}")
        assertFalse("RecycledViewPool" in companion)
    }

    private fun assertBefore(text: String, first: String, second: String) {
        val a = text.indexOf(first)
        val b = text.indexOf(second)
        assertTrue("missing: $first", a >= 0)
        assertTrue("missing: $second", b >= 0)
        assertEquals("$first must come before $second", true, a < b)
    }

    private fun source(relative: String): String {
        val path = "src/main/java/tiiehenry/android/app/snapshot/$relative"
        var dir = File(System.getProperty("user.dir")).absoluteFile
        repeat(8) {
            File(dir, path).takeIf { it.isFile }?.let { return it.readText() }
            File(dir, "app/$path").takeIf { it.isFile }?.let { return it.readText() }
            dir = dir.parentFile ?: return@repeat
        }
        error("source not found: $relative")
    }
}
