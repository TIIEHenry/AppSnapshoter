package tiiehenry.android.app.snapshot.archive.make
// 验收：AS-52.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import tiiehenry.android.app.snapshot.archive.ExtraItemPathRejectedException
import tiiehenry.android.app.snapshot.archive.MetaInfoHelper
import tiiehenry.android.app.snapshot.archive.SNAPSHOT_RESERVED_TASK_KEYS
import tiiehenry.android.app.snapshot.archive.archiveChildStaysInside
import tiiehenry.android.app.snapshot.archive.extraItemNamesConflict
import tiiehenry.android.app.snapshot.archive.prepareExtraItemCompression
import tiiehenry.android.app.snapshot.archive.requireExtraItemTarget
import tiiehenry.android.app.snapshot.instance.InstancePaths
import java.io.IOException

/** 验收：AS-06.2（越界路径在压缩前失败）。 */
class ExtraItemSnapshotGateTest {
    private val anyPath: (String) -> Unit = {}

    @Test fun `two enabled extra items with the same name conflict`() {
        assertTrue(extraItemNamesConflict(listOf("notes", "notes")))
        assertFalse(extraItemNamesConflict(listOf("notes", "documents")))
    }

    @Test fun `extra name matching a built-in task key conflicts`() {
        listOf(
            "apk", "data", "user", "user_de", "obb", "media", "meta-info", "uninstall-app",
            "permissions", "meta-info.pending", "instance",
        ).forEach { name ->
            assertTrue(name, extraItemNamesConflict(listOf(name)))
        }
    }

    @Test fun `fixed snapshot json stems stay reserved`() {
        val suffix = MetaInfoHelper.DATA_ITEM_FILE_EXTENSION
        val declared = fixedJsonFileNames(MetaInfoHelper::class.java) + fixedJsonFileNames(InstancePaths::class.java)
        assertTrue(declared.isNotEmpty())
        declared.forEach { file ->
            val stem = file.removeSuffix(suffix)
            assertTrue(file, stem in SNAPSHOT_RESERVED_TASK_KEYS)
        }
    }

    @Test fun `conflicting extra names do not compress`() {
        listOf(
            listOf("notes", "notes"),
            listOf("data"),
            listOf("meta-info"),
            listOf("uninstall-app"),
            listOf("permissions"),
            listOf("meta-info.pending"),
            listOf("instance"),
        ).forEach { names ->
            var compressed = false
            assertThrows(IOException::class.java) {
                prepareExtraItemCompression("/archive", names, anyPath) { compressed = true }
            }
            assertFalse(compressed)
        }
    }

    @Test fun `extra names that normalize outside the archive do not compress`() {
        listOf("../evil", "foo/../../x", "../", "/etc/passwd").forEach { name ->
            var compressed = false
            assertThrows(IOException::class.java) {
                prepareExtraItemCompression("/archive", listOf("notes", name), anyPath) { compressed = true }
            }
            assertFalse(compressed)
            assertFalse(archiveChildStaysInside("/archive", name, ".tar.zst"))
        }
    }

    @Test fun `nested extra names that stay inside the archive may compress`() {
        val compressed = mutableListOf<String>()
        prepareExtraItemCompression("/archive", listOf("foo/bar", "..", "foo..bar"), anyPath) { compressed += it }
        assertEquals(listOf("foo/bar", "..", "foo..bar"), compressed)
        assertTrue(archiveChildStaysInside("/archive", "foo/bar", ".tar.zst"))
        assertTrue(archiveChildStaysInside("/archive", "..", ".tar.zst"))
        assertTrue(archiveChildStaysInside("/archive", "foo..bar", ".json"))
    }

    private fun fixedJsonFileNames(type: Class<*>): List<String> {
        val suffix = MetaInfoHelper.DATA_ITEM_FILE_EXTENSION
        return type.declaredFields.mapNotNull { field ->
            if (field.type != String::class.java) return@mapNotNull null
            if (!java.lang.reflect.Modifier.isStatic(field.modifiers)) return@mapNotNull null
            field.isAccessible = true
            val value = field.get(null) as? String ?: return@mapNotNull null
            value.takeIf { it.endsWith(suffix) && it.length > suffix.length }
        }
    }

    private val pkg = "com.example"
    private val archiveDir = "/storage/emulated/0/Android/snapshot/g/$pkg/.snapshot-1.pending"

    private fun gate(paths: Map<String, String>, compressed: MutableList<String>) =
        prepareExtraItemCompression(
            archiveDir,
            paths.keys.toList(),
            requireAllowedPath = { requireExtraItemTarget(it, paths.getValue(it), 0, pkg, archiveDir) },
        ) { compressed += it }

    @Test fun `an out-of-domain path fails the snapshot before any extra item is compressed`() {
        listOf(
            "/data/system/users/0",
            "/data/adb/modules",
            "/data/user/0/other",
            "/storage/emulated/0/Android/data/other/files",
            "/storage/emulated/0/Android",
            "/sdcard/../data/system",
            "/storage/emulated/0/Android/snapshot/g",
        ).forEach { path ->
            val compressed = mutableListOf<String>()
            val e = assertThrows(path, ExtraItemPathRejectedException::class.java) {
                gate(linkedMapOf("ok" to "/sdcard/Download/ok", "bad" to path), compressed)
            }
            assertEquals("bad", e.itemName)
            assertEquals(path, e.path)
            assertTrue(path, compressed.isEmpty())
        }
    }

    @Test fun `in-domain paths compress`() {
        val compressed = mutableListOf<String>()
        gate(linkedMapOf("a" to "/sdcard/tencent/MicroMsg", "b" to "/data/user/0/$pkg/files/a"), compressed)
        assertEquals(listOf("a", "b"), compressed)
    }
}
