package tiiehenry.android.snapshot.provider.service.handler

import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** 验收：AS-06.6。Root 解压入口独立判断目标，含解析符号链接之后的路径。 */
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
}
