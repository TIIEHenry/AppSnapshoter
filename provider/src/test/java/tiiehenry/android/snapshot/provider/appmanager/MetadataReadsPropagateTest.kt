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

    private fun moduleFile(relative: String): File {
        val direct = File(relative)
        return if (direct.exists()) direct else File("provider", relative)
    }
}
