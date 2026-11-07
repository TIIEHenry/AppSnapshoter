package tiiehenry.android.snapshot.provider.service.handler

import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** 验收：AS-06.6、AS-06.8。Root 解压入口与解压后的 move 独立判断路径，含解析符号链接之后的路径。 */
class RootExtractTargetsTest {
    private val links = mapOf(
        "/data/user/0/.com.example.extract-1" to "/data/data/.com.example.extract-1",
        "/storage/emulated/0/Download/link/.x.extract-1" to "/data/system/.x.extract-1",
        "/storage/emulated/0/Download/up/.x.extract-1" to "/storage/emulated/0/Android/data",
        "/data/user/0/com.example/files/.a.extract-1" to "/data/adb/modules/.a.extract-1",
    )
    private val targets = RootExtractTargets { links[it] ?: it }

    private fun rejected(path: String, targets: RootExtractTargets = this.targets) =
        assertThrows(path, IllegalArgumentException::class.java) { targets.require(path) }

    @Test fun `targets inside the domain pass when they resolve inside it`() {
        targets.require("/data/user/0/.com.example.extract-1")
        targets.require("/data/media/0/Android/data/.com.example.extract-1")
        targets.require("/storage/emulated/0/Download/.x.extract-1")
    }

    @Test fun `a symlink that leads out of the domain is rejected`() {
        rejected("/storage/emulated/0/Download/link/.x.extract-1")
        rejected("/storage/emulated/0/Download/up/.x.extract-1")
        rejected("/data/user/0/com.example/files/.a.extract-1")
    }

    @Test fun `targets outside the domain are rejected before resolving`() {
        var resolved = false
        val counting = RootExtractTargets { resolved = true; it }
        listOf("/data/system/x", "/data/local/tmp/as06", "/data/user/0", "/storage/emulated/0",
            "/storage/emulated/0/Android/obb", "/sdcard/../data/adb", "relative").forEach { rejected(it, counting) }
        assertTrue(!resolved)
    }

    @Test fun `a target that cannot be resolved is rejected`() {
        rejected("/storage/emulated/0/Download/x", RootExtractTargets { throw IOException("loop") })
    }

    // ---------- moveExtracted, AS-06.8 ----------

    private val entryLinks = mapOf(
        "/storage/emulated/0/Download/link" to "/data/system",
        "/data/user/0/com.example/files/out" to "/data/adb/modules",
    )
    private val entries = RootExtractTargets { path ->
        entryLinks.entries.fold(path) { current, (link, target) ->
            if (current == link || current.startsWith("$link/")) target + current.removePrefix(link) else current
        }
    }

    private fun entryRejected(path: String, targets: RootExtractTargets = entries) =
        assertThrows(path, IllegalArgumentException::class.java) { targets.requireEntry(path) }

    @Test fun `every path the decompressors and extra item restore move pass`() {
        listOf(
            "/data/user/0/.com.example.extract-1",
            "/data/user/0/com.example",
            "/data/user/0/.com.example.backup-1",
            "/data/media/0/Android/data/.com.example.extract-1",
            "/data/media/0/Android/data/com.example",
            "/data/user/0/tiiehenry.android.app.snapshot/cache/.apk-1.extract-2",
            "/storage/emulated/0/Download/.snapshot-restore-1/notes.txt",
            "/storage/emulated/0/Download/notes.txt",
            "/storage/emulated/0/Download/.snapshot-original-1",
        ).forEach(entries::requireEntry)
    }

    @Test fun `a move out of or into a place outside the domain is rejected`() {
        listOf("/data/system/packages.xml", "/data/adb/modules/x", "/data/local/tmp/x", "/data/user/0",
            "/storage/emulated/0", "/storage/emulated/0/Android/obb", "/sdcard/../data/system", "relative")
            .forEach { entryRejected(it) }
    }

    @Test fun `a symlinked parent that leads out of the domain is rejected`() {
        entryRejected("/storage/emulated/0/Download/link/packages.xml")
        entryRejected("/data/user/0/com.example/files/out/x")
    }

    @Test fun `a symlink at the last component passes because rename moves the link itself`() {
        entries.requireEntry("/storage/emulated/0/Download/link")
    }

    @Test fun `resolveParent keeps the last component and resolves the rest`() {
        val resolve = { path: String -> if (path == "/a/link") "/b/real" else path }
        assertTrue(resolveParent("/a/link/x", resolve) == "/b/real/x")
        assertTrue(resolveParent("/a/link", resolve) == "/a/link")
        assertTrue(resolveParent("/x", resolve) == "/x")
    }
}
