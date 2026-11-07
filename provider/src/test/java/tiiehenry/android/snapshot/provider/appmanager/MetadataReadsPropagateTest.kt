package tiiehenry.android.snapshot.provider.appmanager

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Snapshot metadata records what these three calls return. A `safeCall` default would turn a
 * root-side failure into an empty permission table, "no uid" or "no SSAID"; the caller must see
 * the exception and record a read failure instead.
 *
 * 验收：AS-03.1、AS-13.4。
 */
class MetadataReadsPropagateTest {

    @Test fun `metadata reads do not fall back to safeCall defaults`() {
        val text = moduleFile("src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt")
            .readText()
        for (name in listOf("getPermissions", "getPackageUid", "getPackageSsaidAsUser")) {
            val start = text.indexOf("override fun $name(")
            assertTrue("missing $name", start >= 0)
            val body = text.substring(start, text.indexOf("\n    }", start))
            assertTrue("$name must call the root service directly:\n$body", "safeCall" !in body && "rootService()" in body)
        }
    }

    /** 验收：AS-34.1。未连接时 false 会被读成「未安装」，单击格子就会用快照覆盖正在用的应用。 */
    @Test fun `isInstalled throws instead of answering false when unreachable`() {
        val text = moduleFile("src/main/java/tiiehenry/android/snapshot/provider/appmanager/AppManagerImpl.kt")
            .readText()
        val start = text.indexOf("override fun isInstalled(")
        assertTrue("missing isInstalled", start >= 0)
        val body = text.substring(start, text.indexOf("\n    }", start))
        assertTrue("isInstalled must call the root service directly:\n$body",
            "safeCall" !in body && "runCatching" !in body && "rootService()" in body)
    }

    private fun moduleFile(relative: String): File {
        val direct = File(relative)
        return if (direct.exists()) direct else File("provider", relative)
    }
}
